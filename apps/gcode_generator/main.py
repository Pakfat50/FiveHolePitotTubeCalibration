"""5孔ピトー管較正GUIアプリケーションのエントリポイント。"""

from pathlib import Path
import sys

import handoff
import tkinter as tk
from tkinter import font as tkfont, ttk

from calibration_service import CalibrationService
from controller import CalibrationController
from gcode import GCodeGenerator
from gui import MainWindow
from map_view import CalibrationMapView
from repositories import GCodeRepository, InitializationGCodeRepository, SettingsRepository
from simulation import SimulationController, SimulationView
from validation import InputValidator


sys.path.append(str(Path(__file__).resolve().parents[1]))
from app_launcher import add_launcher


def configure_ui_theme(root: tk.Tk) -> None:
    """読みやすい日本語フォントと主要操作部品の外観を設定する。

    対応要求:
        REQ-GUI-001, REQ-GUI-004
    """
    available = set(tkfont.families(root))
    family = next(
        (name for name in ("Meiryo UI", "Meiryo", "Yu Gothic UI", "Noto Sans CJK JP") if name in available),
        tkfont.nametofont("TkDefaultFont").actual("family"),
    )
    for name in ("TkDefaultFont", "TkTextFont", "TkMenuFont", "TkCaptionFont", "TkSmallCaptionFont"):
        try:
            tkfont.nametofont(name).configure(family=family, size=10)
        except tk.TclError:
            pass

    style = ttk.Style(root)
    if "clam" in style.theme_names():
        style.theme_use("clam")
    style.configure(".", font=(family, 10))
    style.configure("TButton", padding=(10, 6), font=(family, 10))
    style.configure("TLabelframe.Label", font=(family, 10, "bold"), padding=(8, 2))

    style.configure(
        "Simulation.TButton", padding=(16, 8), font=(family, 10, "bold"),
        foreground="#ffffff", background="#3578c4",
    )
    style.map("Simulation.TButton", background=[("active", "#2865a8"), ("disabled", "#a8b6c6")])
    style.configure(
        "Generate.TButton", padding=(18, 8), font=(family, 10, "bold"),
        foreground="#ffffff", background="#27864a",
    )
    style.map("Generate.TButton", background=[("active", "#1f703d"), ("disabled", "#a8b6ad")])


def tune_vertical_layout(application: MainWindow) -> None:
    """フルHD環境で各設定グループをゆったり表示する。

    2行構成の装置寸法・移動条件は上下paddingを大きくし、入力欄と枠線の
    距離を確保する。他の設定グループも入力行間隔を維持しつつ、全体を
    1360x1000内へ収める。

    対応要求:
        REQ-GUI-001, REQ-GUI-004
    """
    def walk(widget):
        for child in widget.winfo_children():
            yield child
            yield from walk(child)

    for widget in walk(application.main_frame):
        if isinstance(widget, ttk.LabelFrame) and str(widget.cget("text")) != "較正点マップ":
            title = str(widget.cget("text"))
            # 対応要求: REQ-GUI-001
            # 2行しかないグループは上下方向に余白を追加し、枠線から入力欄を離す。
            if title in ("装置寸法", "移動条件"):
                widget.configure(padding=(9, 14), labelanchor="nw")
            else:
                widget.configure(padding=(9, 10), labelanchor="nw")
            if widget.winfo_manager() == "pack" and widget.pack_info().get("pady", 0):
                widget.pack_configure(pady=(0, 9))
        elif isinstance(widget, ttk.Entry) and widget.winfo_manager() == "grid":
            widget.grid_configure(pady=3)
        elif isinstance(widget, ttk.Label) and widget.winfo_manager() == "grid":
            info = widget.grid_info()
            if int(info.get("column", 0)) <= 3:
                widget.grid_configure(pady=3)


def build_application(root: tk.Tk) -> MainWindow:
    """依存関係を構築してMainWindowを返す。

    対応要求:
        REQ-GUI-001, REQ-GUI-002, REQ-GUI-003, REQ-GUI-004,
        REQ-SIM-001, REQ-GCODE-001
    """
    configure_ui_theme(root)
    add_launcher(root, "G-Code Generator")
    controller = CalibrationController(InputValidator(), CalibrationService())
    simulation_controller = SimulationController(SimulationView())
    application = MainWindow(
        root=root,
        controller=controller,
        settings_repository=SettingsRepository(),
        initialization_repository=InitializationGCodeRepository(),
        gcode_generator=GCodeGenerator(),
        gcode_repository=GCodeRepository(),
        map_view=CalibrationMapView(),
        simulation_controller=simulation_controller,
        build_ui=True,
    )
    root.geometry("1360x1000")
    root.minsize(1180, 900)
    tune_vertical_layout(application)
    application.simulation_button.configure(style="Simulation.TButton")
    application.gcode_button.configure(style="Generate.TButton")
    return application


def main() -> None:
    """GUIアプリケーションを起動する。"""
    instance = handoff.acquire_generator()
    if instance is None:
        return
    root = tk.Tk()
    handoff.remember_generator()

    def check_activation():
        """モニターからの切替要求をTkのイベントループ上で処理する。"""
        active = handoff.SHARED / "generator.active"
        active.touch()
        request = handoff.SHARED / "show-generator"
        if request.exists():
            request.unlink(missing_ok=True)
            root.deiconify()
            root.lift()
            root.focus_force()
        root.after(1000, check_activation)
    check_activation()
    try:
        build_application(root).run()
    finally:
        (handoff.SHARED / "generator.active").unlink(missing_ok=True)
        instance.close()


if __name__ == "__main__":
    main()
