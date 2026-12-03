"""共通の起動バーと、関連アプリを開く処理。"""
from pathlib import Path
import subprocess
import sys
from tkinter import messagebox, ttk

from gcode_generator import handoff

APPS = Path(__file__).resolve().parent


def _start_python(folder, entry):
    script = APPS / folder / entry
    if not script.is_file():
        raise FileNotFoundError(f"起動ファイルが見つかりません: {script}")
    subprocess.Popen([sys.executable, str(script)], cwd=script.parent)


def _launch(root, title, action):
    try:
        action()
    except OSError as exc:
        messagebox.showerror(f"{title}を起動", str(exc), parent=root)


def add_launcher(root, current_app):
    """現在のアプリを除く2つの起動ボタンを、最上段に等幅で配置する。"""
    apps = (
        ("AirDataController", handoff.open_monitor),
        ("G-Code Generator", lambda: _start_python("gcode_generator", "main.py")),
        ("AirData Calibration", lambda: _start_python("AirDataCalibration", "app.py")),
    )
    ribbon = ttk.Frame(root, padding=(5, 6))
    ribbon.pack(fill="x")
    ttk.Style(root).configure("AppLauncher.TButton", padding=(10, 3))
    ribbon.columnconfigure(1, minsize=8)
    column = 0
    for title, action in apps:
        if title == current_app:
            continue
        ribbon.columnconfigure(column, weight=1, uniform="app_launcher")
        ttk.Button(
            ribbon,
            text=f"{title}を起動",
            style="AppLauncher.TButton",
            command=lambda title=title, action=action: _launch(root, title, action),
        ).grid(row=0, column=column, sticky="ew")
        column += 2
