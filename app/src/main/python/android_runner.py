import builtins
import os
import queue
import re
import runpy
import shutil
import sys
import traceback

_ANSI_RE = re.compile(r"\x1b\[[0-9;]*[mGKHF]")
_input_queue = queue.Queue()
_stop_requested = False


class _CallbackStream:
    def __init__(self, callback):
        self.callback = callback
        self._buf = ""

    def write(self, data):
        if not data:
            return 0
        self._buf += str(data)
        while "\n" in self._buf:
            line, self._buf = self._buf.split("\n", 1)
            clean = _ANSI_RE.sub("", line)
            self.callback.onLog(clean)
        return len(data)

    def flush(self):
        if self._buf:
            clean = _ANSI_RE.sub("", self._buf)
            self.callback.onLog(clean)
            self._buf = ""

    def isatty(self):
        return False


def push_input(text: str):
    _input_queue.put(text)


def request_stop():
    global _stop_requested
    _stop_requested = True
    _input_queue.put("")


def _prepare_workspace(data_dir: str):
    src_dir = os.path.join(os.path.dirname(os.path.abspath(__file__)), "bot_src")
    os.makedirs(data_dir, exist_ok=True)
    preserve_files = {
        "accounts.json",
        "clan_history.json",
        "clan_state.json",
        "glory.json",
        "token_cache.json",
    }
    for root, dirs, files in os.walk(src_dir):
        rel = os.path.relpath(root, src_dir)
        dst_root = data_dir if rel == "." else os.path.join(data_dir, rel)
        os.makedirs(dst_root, exist_ok=True)
        for fname in files:
            src_f = os.path.join(root, fname)
            dst_f = os.path.join(dst_root, fname)
            if rel == "." and fname in preserve_files and os.path.exists(dst_f):
                continue
            shutil.copyfile(src_f, dst_f)


def start_bot(data_dir: str, callback):
    global _stop_requested
    _stop_requested = False

    stream = _CallbackStream(callback)
    sys.stdout = stream
    sys.stderr = stream

    def custom_input(prompt=""):
        if prompt:
            clean = _ANSI_RE.sub("", str(prompt))
            callback.onLog(clean)
        val = _input_queue.get()
        if _stop_requested:
            raise KeyboardInterrupt("Bot stopped by user")
        callback.onLog(f"> {val}")
        return val

    builtins.input = custom_input

    try:
        callback.onLog("[*] Preparing Rauf Glory V2 workspace...")
        _prepare_workspace(data_dir)
        os.chdir(data_dir)
        if data_dir not in sys.path:
            sys.path.insert(0, data_dir)

        # Prevent auto_deps from running pip/pkg subprocesses inside Android
        sys.modules["auto_deps"] = type(sys)("auto_deps")

        callback.onLog("[*] Starting Rauf Glory V2 engine (app.py)...")
        runpy.run_path(os.path.join(data_dir, "app.py"), run_name="__main__")
    except KeyboardInterrupt:
        callback.onLog("[!] Bot stopped.")
    except Exception:
        callback.onLog("[!] Error:\n" + traceback.format_exc())
    finally:
        stream.flush()
        callback.onStopped()
