import builtins
import io
import json
import os
import queue
import re
import runpy
import sys
import traceback
import urllib.request
import zipfile

_input_queue = queue.Queue()
_stop_requested = False


class _CallbackStream:
    def __init__(self, callback):
        self.callback = callback
        self._buf = ""

    def write(self, data):
        if not data:
            return 0
        text = str(data).replace("\r\n", "\n")
        if "\r" in text:
            text = text.split("\r")[-1]
        self._buf += text
        while "\n" in self._buf:
            line, self._buf = self._buf.split("\n", 1)
            self.callback.onLog(line)
        return len(data)

    def flush(self):
        if self._buf:
            self.callback.onLog(self._buf)
            self._buf = ""

    def isatty(self):
        return True


def push_input(text: str):
    _input_queue.put(text)


def request_stop():
    global _stop_requested
    _stop_requested = True
    _input_queue.put("")


def _install_single_wheel(pkg_spec: str, site_dir: str, visited: set, log_fn):
    name = re.split(r"[=<>!~;\[]", pkg_spec.strip())[0].strip()
    if not name:
        return
    norm = name.lower().replace("_", "-")
    if norm in visited:
        return
    visited.add(norm)

    url = f"https://pypi.org/pypi/{name}/json"
    req = urllib.request.Request(url, headers={"User-Agent": "RaufGloryV2/2.3"})
    with urllib.request.urlopen(req, timeout=15) as resp:
        meta = json.loads(resp.read().decode("utf-8"))

    wheel_url = None
    for f in meta.get("urls", []):
        fn = f.get("filename", "")
        if fn.endswith("-none-any.whl"):
            wheel_url = f.get("url")
            break

    if not wheel_url:
        log_fn(f"\033[93m[!] {name}: no pure-Python wheel found (skipping)\033[0m")
        return

    log_fn(f"\033[96m[*] Installing {name}...\033[0m")
    wreq = urllib.request.Request(wheel_url, headers={"User-Agent": "RaufGloryV2/2.3"})
    with urllib.request.urlopen(wreq, timeout=30) as wresp:
        whl_bytes = wresp.read()

    with zipfile.ZipFile(io.BytesIO(whl_bytes)) as zf:
        zf.extractall(site_dir)

    log_fn(f"\033[92m[✓] Installed {name}\033[0m")

    requires = meta.get("info", {}).get("requires_dist") or []
    for dep in requires:
        if "; extra ==" in dep or "extra ==" in dep:
            continue
        dep_name = re.split(r"[=<>!~;\[\s]", dep.strip())[0].strip()
        if dep_name:
            try:
                __import__(dep_name.replace("-", "_"))
            except Exception:
                _install_single_wheel(dep_name, site_dir, visited, log_fn)


def install_packages(specs_text: str, data_dir: str, callback):
    site_dir = os.path.join(data_dir, "site-packages")
    os.makedirs(site_dir, exist_ok=True)
    if site_dir not in sys.path:
        sys.path.insert(0, site_dir)

    visited = set()
    lines = [
        l.strip()
        for l in re.split(r"[\n,\s]+", specs_text.strip())
        if l.strip() and not l.strip().startswith("#")
    ]
    for spec in lines:
        try:
            _install_single_wheel(spec, site_dir, visited, callback.onLog)
        except Exception as e:
            callback.onLog(f"\033[91m[!] Failed {spec}: {e}\033[0m")


def start_bot(data_dir: str, entry_script: str, callback):
    global _stop_requested
    _stop_requested = False

    stream = _CallbackStream(callback)
    sys.stdout = stream
    sys.stderr = stream

    def custom_input(prompt=""):
        if prompt:
            callback.onLog(str(prompt))
        val = _input_queue.get()
        if _stop_requested:
            raise KeyboardInterrupt("Bot stopped by user")
        callback.onLog(f"\033[92m> {val}\033[0m")
        return val

    builtins.input = custom_input

    try:
        os.chdir(data_dir)
        site_dir = os.path.join(data_dir, "site-packages")
        os.makedirs(site_dir, exist_ok=True)
        for p in (site_dir, data_dir):
            if p not in sys.path:
                sys.path.insert(0, p)

        # Prevent auto_deps from running pip/pkg subprocesses inside Android
        sys.modules["auto_deps"] = type(sys)("auto_deps")

        script_path = os.path.join(data_dir, entry_script or "app.py")
        callback.onLog(f"\033[38;5;45m[*] Running {os.path.basename(script_path)}...\033[0m")
        runpy.run_path(script_path, run_name="__main__")
    except KeyboardInterrupt:
        callback.onLog("\033[93m[!] Bot stopped.\033[0m")
    except Exception:
        callback.onLog("\033[91m[!] Error:\n" + traceback.format_exc() + "\033[0m")
    finally:
        stream.flush()
        callback.onStopped()
