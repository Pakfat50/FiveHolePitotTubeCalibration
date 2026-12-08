"""関連GUIが使用するPythonに、不足しているパッケージを用意する。"""
import hashlib
import importlib
from importlib.util import find_spec
from pathlib import Path
import site
import subprocess
import sys
import tempfile
from contextlib import contextmanager
from tkinter import messagebox


@contextmanager
def _install_lock():
    """同一環境で2つのGUIが同時にpipを実行するのを防ぐ。"""
    key = hashlib.sha256(sys.prefix.encode()).hexdigest()[:16]
    path = Path(tempfile.gettempdir()) / f"fivehole-pip-{key}.lock"
    with path.open("a+b") as lock:
        if sys.platform == "win32":
            import msvcrt
            import time
            import errno

            lock.seek(0)
            while True:
                try:
                    msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
                    break
                except OSError as exc:
                    if exc.errno != errno.EACCES:
                        raise
                    time.sleep(0.25)
        else:
            import fcntl
            fcntl.flock(lock, fcntl.LOCK_EX)
        yield  # ファイルを閉じるとロックは解除される。


def _missing(packages):
    user_site = site.getusersitepackages()
    if site.ENABLE_USER_SITE and user_site not in sys.path and Path(user_site).is_dir():
        site.addsitedir(user_site)
    importlib.invalidate_caches()
    return [name for name in packages if find_spec(name) is None]


def ensure_packages(*packages):
    """初回だけpipを実行する。配置済みのwheelでも導入できる。"""
    if all(find_spec(name) is not None for name in packages):
        return
    try:
        with _install_lock():
            missing = _missing(packages)
            if missing:
                command = [sys.executable, "-m", "pip", "install", "--disable-pip-version-check"]
                wheels = Path(__file__).resolve().parent / "wheelhouse"
                if wheels.is_dir():
                    command.extend(["--no-index", "--find-links", str(wheels)])
                print("起動に必要なライブラリを導入します：" + ", ".join(missing), flush=True)
                subprocess.run([*command, *missing], check=True)
                if _missing(packages):
                    raise RuntimeError("導入したパッケージをこのPythonから読み込めません。")
    except (OSError, subprocess.CalledProcessError, RuntimeError) as exc:
        message = (f"依存ライブラリの準備に失敗しました。\nPython: {sys.executable}\n{exc}\n"
                   "オフラインの場合は依存先を含むwheel一式をapps/wheelhouseに配置してください。")
        print(message, file=sys.stderr)
        messagebox.showerror("アプリ起動エラー", message)
        raise SystemExit(1)
