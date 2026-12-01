"""較正計画を単一のG-CodeファイルとしてControllerに渡す。"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time

SHARED = Path.home() / ".fivehole-calibration"
APPS = Path(__file__).resolve().parents[1]


def publish(path, text):
    """同じディレクトリ内で置換し、読込側には完成版だけを公開する。"""
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
        stage = Path(tmp.name)
    try:
        stage.write_text(text, encoding="utf-8")
        os.replace(stage, path)
    finally:
        stage.unlink(missing_ok=True)


def remember_generator():
    """Controllerから同じPython環境と作業コピーを再起動できるようにする。"""
    publish(SHARED / "python.txt", sys.executable)
    publish(SHARED / "generator.txt", str(APPS / "gcode_generator" / "main.py"))


def send_plan(text, limits):
    """G-Code単体に補正時の回転可動限界を持たせる。"""
    limits_line = f"; CAM_LIMITS {limits.z.minimum} {limits.z.maximum} {limits.a.minimum} {limits.a.maximum}\n"
    publish(SHARED / "latest.nc", limits_line + text)


def open_monitor(choose_executable=None, latest=False):
    """Controllerへ表示要求を送り、未起動なら同じPythonから起動する。"""
    remember_generator()
    publish(SHARED / "show-monitor", "latest" if latest else "show")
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
