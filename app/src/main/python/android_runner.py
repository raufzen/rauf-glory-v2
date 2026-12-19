import asyncio
import base64
import builtins
from concurrent.futures import ThreadPoolExecutor
import hashlib
import hmac
import importlib.abc
import importlib.metadata
import importlib.util
import io
import json
import marshal
import os
import queue
import re
import runpy
import shlex
import shutil
import subprocess
import sys
import threading
import traceback
import types
import urllib.parse
import urllib.request
import zipfile
import zlib
from Crypto.Cipher import AES
from Crypto.Util.Padding import unpad

_input_queue = queue.Queue()
_stop_requested = False
_loop_lock = threading.Lock()
_active_loop = None
_active_main_task = None
_active_sites = []
_shell_cwd = None
_shell_lock = threading.Lock()
_engine_exec_lock = threading.Lock()

# Already pre-bundled in Chaquopy APK (skip PyPI fetch completely)
_BUNDLED_PKGS = {
    "urllib3", "requests", "httpx", "aiohttp", "pycryptodome", "pycryptodomex",
    "protobuf", "protobuf-decoder", "google-play-scraper", "colorama",
    "certifi", "charset-normalizer", "idna", "anyio", "sniffio", "httpcore",
    "h11", "attrs", "multidict", "yarl", "frozenlist", "aiosignal", "propcache",
    "aiohappyeyeballs", "typing-extensions",
}

_PKG_BIN_MAP = {
    "python": "Python 3.11 (Chaquopy embedded)",
    "python3": "Python 3.11 (Chaquopy embedded)",
    "python-pip": "Built-in parallel PyPI wheel installer",
    "pip": "Built-in parallel PyPI wheel installer",
    "git": "Built-in pure-Python git clone (GitHub HTTPS)",
    "curl": "Built-in HTTP client (curl)",
    "wget": "Built-in HTTP downloader (wget)",
    "unzip": "Built-in ZIP extractor (unzip)",
    "zip": "Built-in ZIP support",
    "openssl": "Built-in OpenSSL / Crypto (libssl + pycryptodome)",
    "clang": "Built-in C wheels already precompiled (cryptography/pycryptodome/aiohttp)",
}

_SHARED_ROOT_NAMES = {"0", "sdcard", "download", "downloads", "documents", "dcim", "pictures", "music", "movies"}


class _CallbackStream:
    """Thread-safe stdout/stderr stream that batches partial writes (typing effects / \\r bars)."""

    def __init__(self, callback):
        self.callback = callback
        self._buf = ""
        self._lock = threading.Lock()

    def write(self, data):
        if not data:
            return 0
        text = str(data).replace("\r\n", "\n")
        to_emit = []
        with self._lock:
            if "\n" in text:
                combined = self._buf + text
                parts = combined.split("\n")
                for line in parts[:-1]:
                    if "\r" in line:
                        line = line.split("\r")[-1]
                    to_emit.append(line)
                self._buf = parts[-1]
            elif "\r" in text:
                self._buf = text.split("\r")[-1]
            else:
                self._buf += text

            if len(self._buf) > 4096:
                to_emit.append(self._buf)
                self._buf = ""

        for line in to_emit:
            self.callback.onLog(line)
        return len(data)

    def flush(self):
        return

    def flush_force(self):
        line = None
        with self._lock:
            if self._buf:
                line = self._buf.split("\r")[-1] if "\r" in self._buf else self._buf
                self._buf = ""
        if line:
            self.callback.onLog(line)

    def isatty(self):
        return True


def _rgx_module_code(entry, fake_file: str):
    """Decode a module entry: compiled .pyc bytecode (base64) or legacy source text."""
    if isinstance(entry, dict) and entry.get("pyc"):
        data = base64.b64decode(entry["pyc"])
        if len(data) < 16:
            raise RuntimeError("Compiled engine module is truncated")
        if data[:4] != importlib.util.MAGIC_NUMBER:
            raise RuntimeError("Compiled engine was built for a different Python version")
        return marshal.loads(data[16:])
    if isinstance(entry, str):
        return compile(entry, fake_file, "exec")
    raise RuntimeError("Unsupported engine module format")


class _RaufRamLoader(importlib.abc.Loader):
    def __init__(self, entry, fake_file: str):
        self.entry = entry
        self.fake_file = fake_file

    def create_module(self, spec):
        return None

    def exec_module(self, module):
        module.__file__ = self.fake_file
        code = _rgx_module_code(self.entry, self.fake_file)
        exec(code, module.__dict__)


class _RaufRamFinder(importlib.abc.MetaPathFinder):
    def __init__(self, modules_dict: dict, data_dir: str):
        self.modules = modules_dict
        self.data_dir = data_dir

    def find_spec(self, fullname, path, target=None):
        if fullname in self.modules:
            fake_file = os.path.join(self.data_dir, *fullname.split(".")) + ".py"
            is_pkg = any(k.startswith(fullname + ".") for k in self.modules)
            return importlib.util.spec_from_loader(
                fullname,
                _RaufRamLoader(self.modules[fullname], fake_file),
                origin=fake_file,
                is_package=is_pkg,
            )
        return None


def push_input(text: str):
    _input_queue.put(text)


def request_stop():
    global _stop_requested
    _stop_requested = True
    _input_queue.put("")
    with _loop_lock:
        loop = _active_loop
        task = _active_main_task
    if loop is not None and task is not None and not loop.is_closed():
        try:
            loop.call_soon_threadsafe(task.cancel)
        except Exception:
            pass


def get_runtime_modules() -> str:
    pkgs = [
        ("pycryptodome", "Crypto"),
        ("requests", "requests"),
        ("httpx", "httpx"),
        ("urllib3", "urllib3"),
        ("protobuf", "google.protobuf"),
        ("protobuf-decoder", "protobuf_decoder"),
        ("google-play-scraper", "google_play_scraper"),
        ("aiohttp", "aiohttp"),
    ]
    out = {}
    for pkg_name, mod_name in pkgs:
        ver = None
        try:
            ver = "v" + importlib.metadata.version(pkg_name)
        except Exception:
            try:
                if importlib.util.find_spec(mod_name) is not None:
                    ver = "Installed"
            except Exception:
                ver = None
        out[pkg_name] = ver or "Missing"
    return json.dumps(out)


def _is_installed(pkg_norm: str, site_dir: str) -> bool:
    if pkg_norm in _BUNDLED_PKGS:
        return True
    mod_name = pkg_norm.replace("-", "_")
    if importlib.util.find_spec(mod_name) is not None:
        return True
    if os.path.isdir(site_dir):
        prefix = mod_name + "-"
        for entry in os.listdir(site_dir):
            low = entry.lower()
            if low.endswith(".dist-info") and (low.startswith(prefix) or low.startswith(pkg_norm + "-")):
                return True
    return False


def _download_wheel(pkg_spec: str, site_dir: str, lock: threading.Lock, visited: set, log_fn):
    name = re.split(r"[=<>!~;\[]", pkg_spec.strip())[0].strip()
    if not name:
        return []
    norm = name.lower().replace("_", "-")
    with lock:
        if norm in visited:
            return []
        visited.add(norm)

    if _is_installed(norm, site_dir):
        log_fn(f"\033[92m[✓] {name} already installed\033[0m")
        return []

    url = f"https://pypi.org/pypi/{name}/json"
    req = urllib.request.Request(url, headers={"User-Agent": "RaufGloryPro/5.0"})
    with urllib.request.urlopen(req, timeout=12) as resp:
        meta = json.loads(resp.read().decode("utf-8"))

    wheel_url = None
    for f in meta.get("urls", []):
        if f.get("filename", "").endswith("-none-any.whl"):
            wheel_url = f.get("url")
            break

    if not wheel_url:
        log_fn(f"\033[93m[!] {name}: no pure-Python wheel (skipped)\033[0m")
        return []

    wreq = urllib.request.Request(wheel_url, headers={"User-Agent": "RaufGloryPro/5.0"})
    with urllib.request.urlopen(wreq, timeout=25) as wresp:
        whl_bytes = wresp.read()

    with lock:
        with zipfile.ZipFile(io.BytesIO(whl_bytes)) as zf:
            zf.extractall(site_dir)

    log_fn(f"\033[92m[✓] Installed {name}\033[0m")

    next_deps = []
    for dep in (meta.get("info", {}).get("requires_dist") or []):
        if "extra ==" in dep:
            continue
        dep_name = re.split(r"[=<>!~;\[\s]", dep.strip())[0].strip()
        if dep_name:
            next_deps.append(dep_name)
    return next_deps


def install_packages(specs_text: str, data_dir: str, callback):
    site_dir = os.path.join(data_dir, "site-packages")
    os.makedirs(site_dir, exist_ok=True)
    if site_dir not in sys.path:
        sys.path.insert(0, site_dir)

    visited = set()
    lock = threading.Lock()
    pending = [
        l.strip()
        for l in re.split(r"[\n,\s]+", specs_text.strip())
        if l.strip() and not l.strip().startswith("#")
    ]
    if not pending:
        return

    with ThreadPoolExecutor(max_workers=6) as pool:
        while pending:
            futures = {
                pool.submit(_download_wheel, spec, site_dir, lock, visited, callback.onLog): spec
                for spec in pending
            }
            next_batch = []
            for fut, spec in futures.items():
                try:
                    next_batch.extend(fut.result())
                except Exception as e:
                    callback.onLog(f"\033[91m[!] Failed {spec}: {e}\033[0m")
            pending = next_batch


_orig_os_system = os.system


def _android_safe_system(cmd: str) -> int:
    c = str(cmd or "").strip().lower()
    if c in ("clear", "cls"):
        return 0
    return _orig_os_system(cmd)


def _install_asyncio_hook():
    if not getattr(asyncio, "_rauf_hooked", False):
        orig_run = asyncio.run

        def _rauf_asyncio_run(coro, *args, **kwargs):
            async def _runner_wrapper():
                global _active_loop, _active_main_task
                loop = asyncio.get_running_loop()
                task = asyncio.current_task()
                with _loop_lock:
                    _active_loop = loop
                    _active_main_task = task
                try:
                    return await coro
                finally:
                    for site in list(_active_sites):
                        try:
                            await site.stop()
                        except Exception:
                            pass
                    _active_sites.clear()
                    with _loop_lock:
                        if _active_loop is loop:
                            _active_loop = None
                            _active_main_task = None

            return orig_run(_runner_wrapper(), *args, **kwargs)

        asyncio.run = _rauf_asyncio_run
        asyncio._rauf_hooked = True

    try:
        import aiohttp.web as _aw
        if not getattr(_aw.TCPSite, "_rauf_tracked", False):
            orig_start = _aw.TCPSite.start

            async def _tracked_site_start(self, *a, **kw):
                _active_sites.append(self)
                return await orig_start(self, *a, **kw)

            _aw.TCPSite.start = _tracked_site_start
            _aw.TCPSite._rauf_tracked = True
    except Exception:
        pass


def _setup_runtime_env(data_dir: str, callback):
    global _stop_requested
    _stop_requested = False
    _install_asyncio_hook()

    while not _input_queue.empty():
        try:
            _input_queue.get_nowait()
        except queue.Empty:
            break

    stream = _CallbackStream(callback)
    sys.stdout = stream
    sys.stderr = stream
    os.system = _android_safe_system

    def custom_input(prompt=""):
        stream.flush_force()
        if prompt:
            callback.onLog(str(prompt))
        val = _input_queue.get()
        if _stop_requested:
            raise KeyboardInterrupt("Bot stopped by user")
        callback.onLog(f"\033[92m> {val}\033[0m")
        return val

    builtins.input = custom_input
    os.chdir(data_dir)
    site_dir = os.path.join(data_dir, "site-packages")
    os.makedirs(site_dir, exist_ok=True)
    for p in (site_dir, data_dir):
        if p not in sys.path:
            sys.path.insert(0, p)

    # Prevent auto_deps from running pip/pkg subprocesses inside Android
    sys.modules["auto_deps"] = types.ModuleType("auto_deps")
    return stream


# ==================== TERMUX-COMPATIBLE SHELL & AUTO-IMPORT ENGINE ====================

def _split_shell_chain(cmd_text: str):
    """Split multi-line and && / ; chained commands outside quotes."""
    steps = []
    for raw_line in str(cmd_text or "").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        cur = []
        in_sq = False
        in_dq = False
        i = 0
        n = len(line)
        while i < n:
            ch = line[i]
            if ch == "'" and not in_dq:
                in_sq = not in_sq
                cur.append(ch)
            elif ch == '"' and not in_sq:
                in_dq = not in_dq
                cur.append(ch)
            elif not in_sq and not in_dq:
                if line[i:i + 2] == "&&":
                    seg = "".join(cur).strip()
                    if seg:
                        steps.append((seg, "&&"))
                    cur = []
                    i += 2
                    continue
                if ch == ";":
                    seg = "".join(cur).strip()
                    if seg:
                        steps.append((seg, ";"))
                    cur = []
                    i += 1
                    continue
                cur.append(ch)
            else:
                cur.append(ch)
            i += 1
        tail = "".join(cur).strip()
        if tail:
            steps.append((tail, ";"))
    return steps


def _resolve_path(raw: str, cwd: str, data_dir: str) -> str:
    p = str(raw or "").strip()
    if p == "~" or p.startswith("~/"):
        rest = p[2:] if len(p) > 2 else ""
        if rest == "storage" or rest.startswith("storage/"):
            sub = rest[8:] if len(rest) > 8 else ""
            if sub.startswith("downloads"):
                return os.path.normpath(os.path.join("/sdcard/Download", sub[10:] if len(sub) > 10 else ""))
            if sub.startswith("shared"):
                return os.path.normpath(os.path.join("/sdcard", sub[7:] if len(sub) > 7 else ""))
            if sub.startswith("dcim"):
                return os.path.normpath(os.path.join("/sdcard/DCIM", sub[5:] if len(sub) > 5 else ""))
            return os.path.normpath(os.path.join("/sdcard", sub))
        p = os.path.join(data_dir, rest) if rest else data_dir
    p = p.replace("$HOME", data_dir).replace("$SDCARD", "/sdcard")
    if not os.path.isabs(p):
        p = os.path.join(cwd, p)
    return os.path.normpath(p)


def _human_size(n: int) -> str:
    if n < 1024:
        return f"{n}B"
    if n < 1024 * 1024:
        return f"{n / 1024:.1f}K"
    return f"{n / (1024 * 1024):.1f}M"


def _find_entry_in_dir(root_dir: str):
    for candidate in ("app.py", "main.py", "bot.py", "run.py"):
        for r, _, files in os.walk(root_dir):
            if candidate in files:
                return os.path.relpath(os.path.join(r, candidate), root_dir).replace("\\", "/")
    py_list = []
    for r, _, files in os.walk(root_dir):
        for fn in sorted(files):
            if fn.endswith(".py") and not fn.endswith("_pb2.py"):
                py_list.append(os.path.relpath(os.path.join(r, fn), root_dir).replace("\\", "/"))
    return py_list[0] if py_list else None


def _auto_install_reqs_in_dir(folder: str, data_dir: str, callback):
    req_path = os.path.join(folder, "requirements.txt")
    if os.path.isfile(req_path):
        try:
            txt = open(req_path, "r", encoding="utf-8", errors="ignore").read().strip()
            if txt:
                callback.onLog("\033[96m[*] Installing dependencies from requirements.txt...\033[0m")
                install_packages(txt, data_dir, callback)
        except Exception as e:
            callback.onLog(f"\033[93m[!] requirements.txt warning: {e}\033[0m")


def _extract_zip_safe(zip_path: str, dest_dir: str, strip_top: bool = False) -> int:
    os.makedirs(dest_dir, exist_ok=True)
    count = 0
    dest_real = os.path.realpath(dest_dir)
    with zipfile.ZipFile(zip_path, "r") as zf:
        members = zf.infolist()
        top_prefix = ""
        if strip_top and members:
            first_parts = {m.filename.split("/")[0] for m in members if "/" in m.filename}
            if len(first_parts) == 1:
                top_prefix = next(iter(first_parts)) + "/"
        for m in members:
            rel = m.filename.replace("\\", "/")
            if top_prefix and rel.startswith(top_prefix):
                rel = rel[len(top_prefix):]
            if not rel or rel.endswith("/"):
                continue
            target = os.path.realpath(os.path.join(dest_real, rel))
            if not target.startswith(dest_real + os.sep):
                continue
            os.makedirs(os.path.dirname(target), exist_ok=True)
            with zf.open(m, "r") as src, open(target, "wb") as dst:
                shutil.copyfileobj(src, dst, 65536)
            count += 1
    return count


def _import_and_launch(target_path: str, script_args: list, data_dir: str, callback) -> int:
    if not os.path.exists(target_path):
        callback.onLog(f"\033[91m[!] File not found: {target_path}\033[0m")
        return 1

    data_real = os.path.realpath(data_dir)
    target_real = os.path.realpath(target_path)

    if target_real.lower().endswith(".zip"):
        stem = re.sub(r"[^A-Za-z0-9_.-]+", "_", os.path.splitext(os.path.basename(target_real))[0]) or "imported_zip"
        dest = os.path.join(data_real, stem)
        callback.onLog(f"\033[96m[*] Extracting {os.path.basename(target_real)} -> bot_data/{stem}...\033[0m")
        cnt = _extract_zip_safe(target_real, dest, strip_top=True)
        callback.onLog(f"\033[92m[✓] Imported {cnt} file(s)\033[0m")
        _auto_install_reqs_in_dir(dest, data_dir, callback)
        entry = _find_entry_in_dir(dest)
        if not entry:
            callback.onLog("\033[93m[!] No .py entry script found inside ZIP.\033[0m")
            return 1
        rel_entry = f"{stem}/{entry}".replace("\\", "/")
        callback.onLog(f"\033[92m[✓] Auto-launching: {rel_entry}\033[0m")
        callback.onLaunchScript(rel_entry, json.dumps(script_args))
        return 0

    if not target_real.lower().endswith(".py"):
        callback.onLog(f"\033[91m[!] Not a .py or .zip file: {target_path}\033[0m")
        return 1

    if target_real.startswith(data_real + os.sep):
        rel_entry = os.path.relpath(target_real, data_real).replace("\\", "/")
        _auto_install_reqs_in_dir(os.path.dirname(target_real), data_dir, callback)
        callback.onLog(f"\033[92m[✓] Launching: {rel_entry}\033[0m")
        callback.onLaunchScript(rel_entry, json.dumps(script_args))
        return 0

    parent_dir = os.path.dirname(target_real)
    parent_base = os.path.basename(parent_dir).lower()
    script_name = os.path.basename(target_real)

    # Dedicated folder on /sdcard -> copy whole project folder cleanly (<25 MB, skip media)
    if parent_base not in _SHARED_ROOT_NAMES:
        proj_name = re.sub(r"[^A-Za-z0-9_.-]+", "_", os.path.basename(parent_dir)) or "imported_bot"
        dest_dir = os.path.join(data_real, proj_name)
        os.makedirs(dest_dir, exist_ok=True)
        copied = 0
        for r, _, files in os.walk(parent_dir):
            rel_sub = os.path.relpath(r, parent_dir)
            for fn in files:
                src_f = os.path.join(r, fn)
                try:
                    if os.path.getsize(src_f) > 25 * 1024 * 1024:
                        continue
                except OSError:
                    continue
                dst_f = os.path.join(dest_dir, rel_sub, fn) if rel_sub != "." else os.path.join(dest_dir, fn)
                os.makedirs(os.path.dirname(dst_f), exist_ok=True)
                shutil.copyfile(src_f, dst_f)
                copied += 1
        callback.onLog(f"\033[92m[✓] Auto-imported project '{proj_name}' ({copied} files)\033[0m")
        _auto_install_reqs_in_dir(dest_dir, data_dir, callback)
        rel_entry = f"{proj_name}/{script_name}".replace("\\", "/")
    else:
        dest_file = os.path.join(data_real, script_name)
        shutil.copyfile(target_real, dest_file)
        callback.onLog(f"\033[92m[✓] Auto-imported {script_name} -> bot_data/\033[0m")
        req_sibling = os.path.join(parent_dir, "requirements.txt")
        if os.path.isfile(req_sibling):
            txt = open(req_sibling, "r", encoding="utf-8", errors="ignore").read().strip()
            if txt:
                install_packages(txt, data_dir, callback)
        rel_entry = script_name

    callback.onLog(f"\033[92m[✓] Running: {rel_entry}\033[0m")
    callback.onLaunchScript(rel_entry, json.dumps(script_args))
    return 0


def _git_clone(url: str, dest_path: str, callback) -> int:
    clean_url = url.strip().rstrip("/")
    if clean_url.endswith(".git"):
        clean_url = clean_url[:-4]

    repo_name = clean_url.split("/")[-1] or "repo"
    archive_urls = []
    if "github.com/" in clean_url:
        parts = clean_url.split("github.com/", 1)[1].strip("/").split("/")
        if len(parts) >= 2:
            owner, repo = parts[0], parts[1]
            archive_urls = [
                f"https://codeload.github.com/{owner}/{repo}/zip/HEAD",
                f"https://github.com/{owner}/{repo}/archive/refs/heads/main.zip",
                f"https://github.com/{owner}/{repo}/archive/refs/heads/master.zip",
            ]
    if not archive_urls:
        archive_urls = [clean_url + "/archive/HEAD.zip"]

    callback.onLog(f"\033[96m[*] Cloning {clean_url} -> {os.path.basename(dest_path)}...\033[0m")
    zip_data = None
    last_err = None
    for aurl in archive_urls:
        try:
            req = urllib.request.Request(aurl, headers={"User-Agent": "RaufGloryPro/5.0"})
            with urllib.request.urlopen(req, timeout=25) as resp:
                zip_data = resp.read()
                if zip_data:
                    break
        except Exception as e:
            last_err = e

    if not zip_data:
        callback.onLog(f"\033[91m[!] git clone failed: {last_err}\033[0m")
        return 1

    tmp_zip = dest_path + ".clone_tmp.zip"
    try:
        os.makedirs(os.path.dirname(dest_path), exist_ok=True)
        with open(tmp_zip, "wb") as f:
            f.write(zip_data)
        cnt = _extract_zip_safe(tmp_zip, dest_path, strip_top=True)
        callback.onLog(f"\033[92m[✓] Cloned {repo_name} ({cnt} files into {dest_path})\033[0m")
        return 0
    finally:
        if os.path.exists(tmp_zip):
            try:
                os.remove(tmp_zip)
            except OSError:
                pass


def _run_pip_cmd(args: list, cwd: str, data_dir: str, callback) -> int:
    if not args or args[0] == "help":
        callback.onLog("Usage: pip install <pkg> | pip install -r requirements.txt | pip list | pip show <pkg>")
        return 0
    sub = args[0].lower()
    if sub == "list" or sub == "freeze":
        items = []
        try:
            for d in importlib.metadata.distributions():
                items.append((d.metadata.get("Name") or "?", d.version or "?"))
        except Exception:
            pass
        seen = set()
        for nm, ver in sorted(items, key=lambda x: x[0].lower()):
            if nm.lower() in seen:
                continue
            seen.add(nm.lower())
            callback.onLog(f"  \033[97m{nm:<24}\033[0m \033[92m{ver}\033[0m")
        callback.onLog(f"\033[96m[*] Total packages: {len(seen)}\033[0m")
        return 0
    if sub == "show" and len(args) > 1:
        try:
            meta = importlib.metadata.metadata(args[1])
            callback.onLog(f"Name: {meta.get('Name')} | Version: {meta.get('Version')}")
            callback.onLog(f"Summary: {meta.get('Summary', '')}")
            return 0
        except Exception:
            callback.onLog(f"\033[93m[!] Package not found: {args[1]}\033[0m")
            return 1
    if sub == "install":
        specs = []
        i = 1
        while i < len(args):
            a = args[i]
            if a in ("-r", "--requirement") and i + 1 < len(args):
                req_file = _resolve_path(args[i + 1], cwd, data_dir)
                if not os.path.isfile(req_file):
                    callback.onLog(f"\033[91m[!] requirements file not found: {req_file}\033[0m")
                    return 1
                specs.append(open(req_file, "r", encoding="utf-8", errors="ignore").read())
                i += 2
                continue
            if a.startswith("-"):
                if a in ("-i", "--index-url", "--extra-index-url", "-t", "--target") and i + 1 < len(args):
                    i += 2
                else:
                    i += 1
                continue
            specs.append(a)
            i += 1
        if not specs:
            callback.onLog("\033[93m[!] Specify package name(s) or -r requirements.txt\033[0m")
            return 1
        install_packages("\n".join(specs), data_dir, callback)
        return 0
    callback.onLog(f"\033[93m[!] Unsupported pip subcommand: {sub}\033[0m")
    return 1


def _exec_single_step(step: str, data_dir: str, callback) -> int:
    global _shell_cwd
    with _shell_lock:
        if _shell_cwd is None or not os.path.isdir(_shell_cwd):
            _shell_cwd = data_dir
        cwd = _shell_cwd

    try:
        tokens = shlex.split(step)
    except ValueError as e:
        callback.onLog(f"\033[91m[!] Syntax error: {e}\033[0m")
        return 1
    if not tokens:
        return 0

    cmd = tokens[0]
    args = tokens[1:]
    cmd_low = cmd.lower()

    if cmd_low in ("help", "?"):
        callback.onLog("\033[97m── Built-in Shell Commands ──\033[0m")
        callback.onLog("  \033[96mcd /sdcard/Download\033[0m   · Change folder (~ = bot_data)")
        callback.onLog("  \033[96mls / pwd / cat / mkdir / rm / cp / mv\033[0m · File tools")
        callback.onLog("  \033[96mtermux-setup-storage / storage\033[0m · Grant All Files Access")
        callback.onLog("  \033[96mpip install <pkg> / pip list\033[0m   · Python packages")
        callback.onLog("  \033[96mgit clone <github_url>\033[0m         · Clone GitHub repo")
        callback.onLog("  \033[96munzip file.zip [-d dir]\033[0m        · Extract ZIP")
        callback.onLog("  \033[96mcurl / wget <url> [-o file]\033[0m    · Download files")
        callback.onLog("  \033[96mpython /sdcard/bot.py [args]\033[0m   · Auto-import & run bot!")
        callback.onLog("  \033[96mclear\033[0m                          · Clear terminal")
        return 0

    if cmd_low in ("clear", "cls"):
        callback.onClear()
        return 0

    if cmd_low == "pwd":
        callback.onLog(cwd)
        return 0

    if cmd_low in ("termux-setup-storage", "storage"):
        try:
            can_read = os.path.isdir("/sdcard") and os.access("/sdcard", os.R_OK)
            if can_read:
                os.listdir("/sdcard")
                callback.onLog("\033[92m[✓] Storage access active: /sdcard & /sdcard/Download ready\033[0m")
                return 0
        except PermissionError:
            pass
        except OSError:
            pass
        callback.onLog("\033[93m[*] Requesting Android All Files Access permission...\033[0m")
        callback.onRequestStorage()
        return 0

    if cmd_low == "cd":
        target = _resolve_path(args[0] if args else "~", cwd, data_dir)
        try:
            if os.path.isdir(target):
                os.listdir(target)
                with _shell_lock:
                    _shell_cwd = target
                callback.onLog(f"\033[92m[*] cwd: {target}\033[0m")
                return 0
            callback.onLog(f"\033[91m[!] cd: no such directory: {target}\033[0m")
            return 1
        except PermissionError:
            callback.onLog(f"\033[93m[!] Permission denied: {target}. Run 'storage' to grant file access.\033[0m")
            callback.onRequestStorage()
            return 1

    if cmd_low in ("ls", "ll", "dir"):
        flags = [a for a in args if a.startswith("-")]
        paths = [a for a in args if not a.startswith("-")]
        show_all = any("a" in f for f in flags)
        target = _resolve_path(paths[0] if paths else ".", cwd, data_dir)
        try:
            if os.path.isfile(target):
                callback.onLog(f"  {os.path.basename(target)}  ({_human_size(os.path.getsize(target))})")
                return 0
            entries = sorted(os.listdir(target), key=lambda x: (not os.path.isdir(os.path.join(target, x)), x.lower()))
            if not show_all:
                entries = [e for e in entries if not e.startswith(".")]
            if not entries:
                callback.onLog("  (empty directory)")
                return 0
            for e in entries[:200]:
                full = os.path.join(target, e)
                if os.path.isdir(full):
                    callback.onLog(f"  \033[96m📁 {e}/\033[0m")
                else:
                    try:
                        sz = _human_size(os.path.getsize(full))
                    except OSError:
                        sz = "?"
                    col = "\033[92m" if e.endswith((".py", ".zip")) else "\033[97m"
                    callback.onLog(f"  {col}{e:<28}\033[0m \033[90m{sz}\033[0m")
            if len(entries) > 200:
                callback.onLog(f"  ... ({len(entries) - 200} more)")
            return 0
        except PermissionError:
            callback.onLog("\033[93m[!] Permission denied. Run 'storage' to grant access.\033[0m")
            callback.onRequestStorage()
            return 1
        except Exception as e:
            callback.onLog(f"\033[91m[!] ls: {e}\033[0m")
            return 1

    if cmd_low in ("cat", "head", "tail"):
        paths = [a for a in args if not a.startswith("-")]
        if not paths:
            callback.onLog(f"\033[91m[!] Usage: {cmd_low} <file>\033[0m")
            return 1
        fp = _resolve_path(paths[0], cwd, data_dir)
        try:
            with open(fp, "r", encoding="utf-8", errors="replace") as f:
                lines = f.readlines()
            if cmd_low == "head":
                lines = lines[:30]
            elif cmd_low == "tail":
                lines = lines[-30:]
            else:
                lines = lines[:300]
            for ln in lines:
                callback.onLog(ln.rstrip("\r\n"))
            return 0
        except Exception as e:
            callback.onLog(f"\033[91m[!] {cmd_low}: {e}\033[0m")
            return 1

    if cmd_low == "mkdir":
        paths = [a for a in args if not a.startswith("-")]
        for p in paths:
            os.makedirs(_resolve_path(p, cwd, data_dir), exist_ok=True)
        return 0

    if cmd_low == "touch":
        for p in args:
            fp = _resolve_path(p, cwd, data_dir)
            os.makedirs(os.path.dirname(fp), exist_ok=True)
            open(fp, "a").close()
        return 0

    if cmd_low == "echo":
        callback.onLog(" ".join(args))
        return 0

    if cmd_low == "rm":
        paths = [a for a in args if not a.startswith("-")]
        rec = any("r" in a.lower() for a in args if a.startswith("-"))
        data_real = os.path.realpath(data_dir)
        for p in paths:
            tp = os.path.realpath(_resolve_path(p, cwd, data_dir))
            if tp in (data_real, "/sdcard", "/"):
                callback.onLog(f"\033[91m[!] Refusing to delete protected root: {tp}\033[0m")
                return 1
            if os.path.isdir(tp):
                if rec:
                    shutil.rmtree(tp)
                else:
                    os.rmdir(tp)
            elif os.path.exists(tp):
                os.remove(tp)
            else:
                callback.onLog(f"\033[91m[!] rm: not found: {p}\033[0m")
                return 1
        return 0

    if cmd_low in ("cp", "mv"):
        paths = [a for a in args if not a.startswith("-")]
        if len(paths) < 2:
            callback.onLog(f"\033[91m[!] Usage: {cmd_low} <src> <dst>\033[0m")
            return 1
        src = _resolve_path(paths[0], cwd, data_dir)
        dst = _resolve_path(paths[1], cwd, data_dir)
        if os.path.isdir(dst) and cmd_low == "cp":
            dst = os.path.join(dst, os.path.basename(src))
        if cmd_low == "mv":
            shutil.move(src, dst)
        elif os.path.isdir(src):
            shutil.copytree(src, dst, dirs_exist_ok=True)
        else:
            os.makedirs(os.path.dirname(dst), exist_ok=True)
            shutil.copyfile(src, dst)
        callback.onLog(f"\033[92m[✓] {cmd_low}: {src} -> {dst}\033[0m")
        return 0

    if cmd_low == "chmod":
        return 0

    if cmd_low in ("pip", "pip3"):
        return _run_pip_cmd(args, cwd, data_dir, callback)

    if cmd_low in ("pkg", "apt", "apt-get"):
        sub = args[0].lower() if args else ""
        if sub in ("update", "upgrade", "autoclean", "clean"):
            callback.onLog("\033[92m[✓] Android Chaquopy runtime & tools up to date.\033[0m")
            return 0
        if sub == "install":
            pkgs = [a for a in args[1:] if not a.startswith("-")]
            py_fallbacks = []
            for pk in pkgs:
                pl = pk.lower()
                if pl in _PKG_BIN_MAP:
                    callback.onLog(f"\033[92m[✓] {pk}: {_PKG_BIN_MAP[pl]}\033[0m")
                elif pl.startswith("python-"):
                    py_fallbacks.append(pl[7:])
                else:
                    callback.onLog(f"\033[93m[i] {pk}: Termux native pkg skipped; checking Python PyPI if needed\033[0m")
            if py_fallbacks:
                install_packages("\n".join(py_fallbacks), data_dir, callback)
            return 0
        callback.onLog(f"\033[92m[✓] pkg {sub} handled.\033[0m")
        return 0

    if cmd_low == "git":
        if args and args[0].lower() == "clone":
            urls = [a for a in args[1:] if not a.startswith("-")]
            if not urls:
                callback.onLog("\033[91m[!] Usage: git clone <url> [dir]\033[0m")
                return 1
            url = urls[0]
            default_name = os.path.splitext(url.rstrip("/").split("/")[-1])[0] or "repo"
            dest = _resolve_path(urls[1] if len(urls) > 1 else default_name, cwd, data_dir)
            return _git_clone(url, dest, callback)
        callback.onLog("\033[93m[!] Supported git subcommand: git clone <url> [dir]\033[0m")
        return 1

    if cmd_low in ("curl", "wget"):
        out_file = None
        url = None
        i = 0
        while i < len(args):
            a = args[i]
            if a in ("-o", "-O", "--output-document") and i + 1 < len(args):
                out_file = args[i + 1]
                i += 2
                continue
            if a == "-O" and cmd_low == "curl":
                out_file = "__auto__"
            elif not a.startswith("-") and "://" in a:
                url = a
            i += 1
        if not url:
            callback.onLog(f"\033[91m[!] Usage: {cmd_low} <url> [-o file]\033[0m")
            return 1
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "RaufGloryPro/5.0"})
            with urllib.request.urlopen(req, timeout=25) as resp:
                raw = resp.read()
            if out_file == "__auto__" or (cmd_low == "wget" and out_file is None):
                fname = os.path.basename(urllib.parse.urlparse(url).path) or "downloaded_file"
                dst = _resolve_path(fname, cwd, data_dir)
                with open(dst, "wb") as f:
                    f.write(raw)
                callback.onLog(f"\033[92m[✓] Saved {dst} ({_human_size(len(raw))})\033[0m")
            elif out_file:
                dst = _resolve_path(out_file, cwd, data_dir)
                os.makedirs(os.path.dirname(dst), exist_ok=True)
                with open(dst, "wb") as f:
                    f.write(raw)
                callback.onLog(f"\033[92m[✓] Saved {dst} ({_human_size(len(raw))})\033[0m")
            else:
                callback.onLog(raw.decode("utf-8", errors="replace")[:4000])
            return 0
        except Exception as e:
            callback.onLog(f"\033[91m[!] {cmd_low}: {e}\033[0m")
            return 1

    if cmd_low == "unzip":
        dest = cwd
        zfile = None
        i = 0
        while i < len(args):
            if args[i] == "-d" and i + 1 < len(args):
                dest = _resolve_path(args[i + 1], cwd, data_dir)
                i += 2
                continue
            if not args[i].startswith("-") and zfile is None:
                zfile = _resolve_path(args[i], cwd, data_dir)
            i += 1
        if not zfile or not os.path.isfile(zfile):
            callback.onLog(f"\033[91m[!] unzip: file not found: {zfile}\033[0m")
            return 1
        cnt = _extract_zip_safe(zfile, dest, strip_top=False)
        callback.onLog(f"\033[92m[✓] Extracted {cnt} file(s) -> {dest}\033[0m")
        return 0

    if cmd_low in ("python", "python3", "py", "run"):
        if not args or args[0] in ("-V", "--version"):
            callback.onLog(f"Python {sys.version.split()[0]} (Embedded)")
            return 0
        if args[0] == "-m" and len(args) > 1:
            mod_name = args[1]
            if mod_name == "pip":
                return _run_pip_cmd(args[2:], cwd, data_dir, callback)
            buf_out = io.StringIO()
            old_out, old_err, old_argv = sys.stdout, sys.stderr, sys.argv
            sys.stdout = sys.stderr = buf_out
            sys.argv = [mod_name] + args[2:]
            try:
                runpy.run_module(mod_name, run_name="__main__")
                return 0
            except SystemExit:
                return 0
            except Exception as e:
                callback.onLog(f"\033[91m[!] {e}\033[0m")
                return 1
            finally:
                sys.stdout, sys.stderr, sys.argv = old_out, old_err, old_argv
                for ln in buf_out.getvalue().splitlines():
                    callback.onLog(ln)
        if args[0] == "-c" and len(args) > 1:
            code_str = args[1]
            buf_out = io.StringIO()
            old_out, old_err = sys.stdout, sys.stderr
            sys.stdout = sys.stderr = buf_out
            try:
                exec(compile(code_str, "<shell>", "exec"), {"__name__": "__main__"})
                return 0
            except Exception:
                callback.onLog(f"\033[91m{traceback.format_exc()}\033[0m")
                return 1
            finally:
                sys.stdout, sys.stderr = old_out, old_err
                for ln in buf_out.getvalue().splitlines():
                    callback.onLog(ln)
        target = _resolve_path(args[0], cwd, data_dir)
        return _import_and_launch(target, args[1:], data_dir, callback)

    # Direct .py or .zip path pasted without 'python'
    if cmd_low.endswith((".py", ".zip")):
        target = _resolve_path(cmd, cwd, data_dir)
        return _import_and_launch(target, args, data_dir, callback)

    # Safe fallback to Android /system/bin/sh for standard commands
    try:
        proc = subprocess.run(
            ["/system/bin/sh", "-c", step],
            cwd=cwd,
            capture_output=True,
            text=True,
            timeout=15,
        )
        for ln in (proc.stdout or "").splitlines():
            callback.onLog(ln)
        for ln in (proc.stderr or "").splitlines():
            callback.onLog(f"\033[91m{ln}\033[0m")
        return proc.returncode
    except subprocess.TimeoutExpired:
        callback.onLog("\033[91m[!] Shell command timed out (15s)\033[0m")
        return 124
    except Exception as e:
        callback.onLog(f"\033[91m[!] Unknown command: {cmd} ({e})\033[0m")
        return 127


def run_shell_command(cmd_text: str, data_dir: str, callback):
    os.makedirs(data_dir, exist_ok=True)
    steps = _split_shell_chain(cmd_text)
    if not steps:
        return
    for step, op in steps:
        callback.onLog(f"\033[97m$ {step}\033[0m")
        rc = _exec_single_step(step, data_dir, callback)
        if op == "&&" and rc != 0:
            callback.onLog(f"\033[91m[!] Command stopped (exit {rc})\033[0m")
            break


def _decrypt_rgx(rgx_bytes: bytes, seed_bytes: bytes) -> dict:
    raw = bytes(rgx_bytes)
    seed = bytes(seed_bytes)
    if len(raw) < 52 or raw[:4] != b"RGX1":
        raise ValueError("Invalid encrypted engine bundle")
    body, tag = raw[:-32], raw[-32:]
    mac_key = hashlib.sha256(seed + b"::RGX_MAC").digest()
    expected = hmac.new(mac_key, body, hashlib.sha256).digest()
    if not hmac.compare_digest(tag, expected):
        raise ValueError("Engine integrity check failed")
    iv = body[4:20]
    ct = body[20:]
    aes_key = hashlib.sha256(seed + b"::RGX_AES").digest()
    pt = unpad(AES.new(aes_key, AES.MODE_CBC, iv).decrypt(ct), 16)
    return json.loads(zlib.decompress(pt).decode("utf-8"))


def start_ram_bot(rgx_bytes, seed_bytes, data_dir: str, callback):
    with _engine_exec_lock:
        stream = _setup_runtime_env(data_dir, callback)
        finder = None
        try:
            callback.onLog("\033[38;5;45m[*] Decrypting RAUF BR RANK GLORY (compiled .pyc, 100% RAM)...\033[0m")
            bundle = _decrypt_rgx(rgx_bytes, seed_bytes)
            if isinstance(bundle, dict) and "modules" in bundle and isinstance(bundle["modules"], dict):
                modules = bundle["modules"]
                fmt = str(bundle.get("format") or "")
                if fmt and fmt != "RGX-PYC-1":
                    raise RuntimeError(f"Unsupported engine bundle format: {fmt}")
            elif isinstance(bundle, dict):
                modules = bundle
            else:
                raise RuntimeError("Invalid decrypted engine payload")
            if "app" not in modules:
                raise RuntimeError("Encrypted bundle missing entry module")

            sys.meta_path[:] = [f for f in sys.meta_path if not isinstance(f, _RaufRamFinder)]
            for name in list(modules.keys()):
                sys.modules.pop(name, None)

            finder = _RaufRamFinder(modules, data_dir)
            sys.meta_path.insert(0, finder)

            callback.onLog("\033[92m[✓] 100% RAM Engine Ready (pyc bytecode + AES-256 + HMAC)\033[0m")
            fake_app = os.path.join(data_dir, "app.py")
            sys.argv = [fake_app]
            ns = {
                "__name__": "__main__",
                "__file__": fake_app,
                "__package__": None,
            }
            exec(_rgx_module_code(modules["app"], fake_app), ns)
        except (KeyboardInterrupt, asyncio.CancelledError):
            callback.onLog("\033[93m[!] Bot stopped.\033[0m")
        except Exception:
            callback.onLog("\033[91m[!] Error:\n" + traceback.format_exc() + "\033[0m")
        finally:
            if finder is not None and finder in sys.meta_path:
                sys.meta_path.remove(finder)
            stream.flush_force()
            callback.onStopped()


def start_bot(data_dir: str, entry_script: str, args_json: str, callback):
    with _engine_exec_lock:
        stream = _setup_runtime_env(data_dir, callback)
        try:
            script_path = os.path.join(data_dir, entry_script)
            script_dir = os.path.dirname(script_path)
            if script_dir and script_dir not in sys.path:
                sys.path.insert(0, script_dir)
            os.chdir(script_dir or data_dir)
            extra_args = []
            try:
                extra_args = json.loads(args_json or "[]")
            except Exception:
                extra_args = []
            sys.argv = [script_path] + [str(a) for a in extra_args]
            callback.onLog(f"\033[38;5;45m[*] Launching {entry_script}...\033[0m")
            runpy.run_path(script_path, run_name="__main__")
        except (KeyboardInterrupt, asyncio.CancelledError):
            callback.onLog("\033[93m[!] Bot stopped.\033[0m")
        except Exception:
            callback.onLog("\033[91m[!] Error:\n" + traceback.format_exc() + "\033[0m")
        finally:
            stream.flush_force()
            callback.onStopped()
