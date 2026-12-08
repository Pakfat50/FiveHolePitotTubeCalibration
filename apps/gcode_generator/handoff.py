"""較正計画を単一のG-CodeファイルとしてControllerに渡す。"""
import os
from pathlib import Path
import subprocess
import sys
import time

if __package__:
    from .repositories import write_text_atomically
else:
    from repositories import write_text_atomically

SHARED = Path.home() / ".fivehole-calibration"
APPS = Path(__file__).resolve().parents[1]


def publish(path, text):
    """同じディレクトリ内で置換し、読込側には完成版だけを公開する。"""
    path.parent.mkdir(parents=True, exist_ok=True)
    write_text_atomically(path, text)


def remember_generator():
    """Controllerから同じPython環境と作業コピーを再起動できるようにする。"""
    publish(SHARED / "python.txt", sys.executable)
    publish(SHARED / "generator.txt", str(APPS / "gcode_generator" / "main.py"))


def gcode_directory():
    return APPS.parent / "data" / "gcode"


def latest_generated_name():
    """前回までに生成したG-Codeの名前を取得する。"""
    try:
        return (gcode_directory() / ".latest-plan.txt").read_text(encoding="utf-8")
    except FileNotFoundError:
        return ""


def remember_generated(name):
    publish(gcode_directory() / ".latest-plan.txt", name)


def send_plan(name):
    """保存済みのG-Code名を送り、Controllerを必要に応じて起動する。"""
    remember_generator()
    publish(SHARED / "load-plan", f"{gcode_directory()}\n{name}")
    _ensure_monitor_running()


def open_monitor():
    """関連アプリの起動ボタンからControllerを表示する。"""
    remember_generator()
    publish(SHARED / "show-monitor", "show")
    _ensure_monitor_running()


def _ensure_monitor_running():
    heartbeat = SHARED / "monitor.active"
    if heartbeat.exists() and time.time() - heartbeat.stat().st_mtime < 4:
        return
    subprocess.Popen([sys.executable, str(APPS / "AirDataController" / "launch.py")])


def acquire_generator():
    """OSロックで生成画面の重複起動を防ぎ、既存画面に表示要求を送る。"""
    SHARED.mkdir(parents=True, exist_ok=True)
    stream = (SHARED / "generator.lock").open("a+b")
    try:
        if os.name == "nt":
            import msvcrt
            stream.seek(0)
            stream.write(b"0")
            stream.flush()
            stream.seek(0)
            msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        stream.close()
        publish(SHARED / "show-generator", "show")
        return None
    return stream
