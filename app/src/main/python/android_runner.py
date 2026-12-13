import asyncio
import builtins
from concurrent.futures import ThreadPoolExecutor
import hashlib
import hmac
import importlib.abc
import importlib.metadata
import importlib.util
import io
import json
import os
import queue
import re
import runpy
import sys
import threading
import traceback
import types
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

# Already pre-bundled in Chaquopy APK (skip PyPI fetch completely)
_BUNDLED_PKGS = {
    "urllib3", "requests", "httpx", "aiohttp", "pycryptodome", "pycryptodomex",
    "protobuf", "protobuf-decoder", "google-play-scraper", "colorama",
    "certifi", "charset-normalizer", "idna", "anyio", "sniffio", "httpcore",
    "h11", "attrs", "multidict", "yarl", "frozenlist", "aiosignal", "propcache",
    "aiohappyeyeballs", "typing-extensions",
}


class _CallbackStream:
    """Thread-safe stdout/stderr stream that batches partial writes (e.g. typing animations / \\r bars)."""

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
        # Keep incomplete lines (like typing effects or \r progress bars) buffered until \n or flush_force()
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


class _RaufRamLoader(importlib.abc.Loader):
    def __init__(self, source: str, fake_file: str):
        self.source = source
        self.fake_file = fake_file

    def create_module(self, spec):
        return None

    def exec_module(self, module):
        module.__file__ = self.fake_file
        code = compile(self.source, self.fake_file, "exec")
        exec(code, module.__dict__)


class _RaufRamFinder(importlib.abc.MetaPathFinder):
    def __init__(self, modules_dict: dict, data_dir: str):
        self.modules = modules_dict
        self.data_dir = data_dir

    def find_spec(self, fullname, path, target=None):
        if fullname in self.modules:
            fake_file = os.path.join(self.data_dir, *fullname.split(".")) + ".py"
            return importlib.util.spec_from_loader(
                fullname,
                _RaufRamLoader(self.modules[fullname], fake_file),
                origin=fake_file,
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
    req = urllib.request.Request(url, headers={"User-Agent": "RaufGloryPro/4.1"})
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

    wreq = urllib.request.Request(wheel_url, headers={"User-Agent": "RaufGloryPro/4.1"})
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

    # Drain stale inputs from any previous session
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
    stream = _setup_runtime_env(data_dir, callback)
    finder = None
    try:
        callback.onLog("\033[38;5;45m[*] Decrypting Rauf Glory Pro (100% RAM)...\033[0m")
        modules = _decrypt_rgx(rgx_bytes, seed_bytes)
        if "app" not in modules:
            raise RuntimeError("Encrypted bundle missing entry module")

        # Remove any stale RAM finders or cached modules before injecting fresh RAM modules
        sys.meta_path[:] = [f for f in sys.meta_path if not isinstance(f, _RaufRamFinder)]
        for name in list(modules.keys()):
            sys.modules.pop(name, None)

        finder = _RaufRamFinder(modules, data_dir)
        sys.meta_path.insert(0, finder)

        callback.onLog("\033[92m[✓] 100% RAM Engine Ready (AES-256 Protected)\033[0m")
        fake_app = os.path.join(data_dir, "app.py")
        ns = {
            "__name__": "__main__",
            "__file__": fake_app,
            "__package__": None,
        }
        exec(compile(modules["app"], fake_app, "exec"), ns)
    except KeyboardInterrupt:
        callback.onLog("\033[93m[!] Bot stopped.\033[0m")
    except Exception:
        callback.onLog("\033[91m[!] Error:\n" + traceback.format_exc() + "\033[0m")
    finally:
        if finder is not None and finder in sys.meta_path:
            sys.meta_path.remove(finder)
        stream.flush_force()
        callback.onStopped()


def start_bot(data_dir: str, entry_script: str, callback):
    stream = _setup_runtime_env(data_dir, callback)
    try:
        script_path = os.path.join(data_dir, entry_script)
        callback.onLog(f"\033[38;5;45m[*] Launching {os.path.basename(script_path)}...\033[0m")
        runpy.run_path(script_path, run_name="__main__")
    except KeyboardInterrupt:
        callback.onLog("\033[93m[!] Bot stopped.\033[0m")
    except Exception:
        callback.onLog("\033[91m[!] Error:\n" + traceback.format_exc() + "\033[0m")
    finally:
        stream.flush_force()
        callback.onStopped()
