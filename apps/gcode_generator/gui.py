"""較正アプリケーションのTkinter Presentation層。"""

from dataclasses import replace
from pathlib import Path
import tkinter as tk
from tkinter import filedialog, messagebox, ttk

from matplotlib.backends.backend_tkagg import FigureCanvasTkAgg

import handoff
from gcode import configuration_name, plan_filename
from models import CalibrationPlan, CalibrationSettings, ValidationResult
from repositories import SettingsLoadError, SettingsRepository
from validation import InputValidator


class MainWindow:
    """日本語GUIとユーザー操作を統括するメインウィンドウ。

    本クラスは入力UI、較正点マップ、非モーダル状態表示、ファイル操作を提供し、
    数値計算はCore/Application層へ委譲する。

    対応要求:
        REQ-INPUT-001, REQ-INPUT-002, REQ-INPUT-003, REQ-INPUT-004,
        REQ-INPUT-005, REQ-INPUT-006, REQ-INPUT-007, REQ-VALID-001,
        REQ-GUI-001, REQ-GUI-002, REQ-GUI-003, REQ-GUI-004, REQ-GUI-005
    """

    DEVICE_SETTINGS_DIR = Path(__file__).resolve().parent / "device-settings"
    DEFAULT_VALUES = {
        "aoa_min": "-10.0", "aoa_max": "10.0", "aos_min": "-10.0", "aos_max": "10.0",
        "aoa_points": "5", "aos_points": "5", "hold_time_s": "1.0",
    }
    ENTRY_NORMAL_STYLE = "TEntry"
    ENTRY_ERROR_STYLE = "ValidationError.TEntry"
    ENTRY_ERROR_BACKGROUND = "#FFECEC"
    INTEGER_FIELDS = frozenset(("aoa_points", "aos_points"))
    VALIDATION_FIELD_ENTRIES = {
        "aoa_range": ("aoa_min", "aoa_max"),
        "aos_range": ("aos_min", "aos_max"),
        "x_range": ("x_min", "x_max"),
        "y_range": ("y_min", "y_max"),
        "z_range": ("z_min", "z_max"),
        "a_range": ("a_min", "a_max"),
    }

    def __init__(self, root, controller, settings_repository, initialization_repository,
                 gcode_generator, gcode_repository, map_view, simulation_controller,
                 build_ui: bool = True) -> None:
        self.root = root
        self.controller = controller
        self.settings_repository = settings_repository
        self.initialization_repository = initialization_repository
        self.gcode_generator = gcode_generator
        self.gcode_repository = gcode_repository
        self.map_view = map_view
        self.simulation_controller = simulation_controller
        self.initialization_text = ""
        self.device_settings = None
        self.field_errors: dict[str, str] = {}
        self.status_message = "入力値を設定してください。"
        self.modal_dialog_requested = False
        self.simulation_enabled = False
        self.gcode_enabled = False
        self._input_provider = None
        self._widget_vars: dict[str, tk.StringVar] = {}
        self._entry_widgets: dict[str, ttk.Entry] = {}
        self._updating_widgets = False
        self.map_canvas = None
        self.last_generated_name = ""
        if build_ui:
            try:
                self.last_generated_name = handoff.latest_generated_name()
            except (OSError, UnicodeError):
                self.last_generated_name = ""
            self._build_widgets()
            self._on_gui_input_changed()

    def run(self) -> None:
        """Tkイベントループを開始する。"""
        self.root.mainloop()

    # 対応要求: REQ-INPUT-001, REQ-INPUT-002, REQ-INPUT-003, REQ-INPUT-004, REQ-INPUT-005, REQ-INPUT-006, REQ-INPUT-007, REQ-GUI-001, REQ-GUI-002, REQ-GUI-004
    def _build_widgets(self) -> None:
        """日本語入力欄、較正点マップ、状態表示領域、操作ボタンを構築する。"""
        self.root.title("5孔ピトー管 較正Gコード生成")
        self._configure_validation_styles()
        self.main_frame = ttk.Frame(self.root, padding=10)
        self.main_frame.pack(fill="both", expand=True)
        self.main_frame.columnconfigure(1, weight=1)
        self.main_frame.rowconfigure(1, weight=1)
        title = ttk.Label(self.main_frame, text="5孔ピトー管 較正Gコード生成", font=("TkDefaultFont", 16, "bold"))
        title.grid(row=0, column=0, columnspan=2, sticky="w", pady=(0, 8))
        self._build_input_panel(self.main_frame)
        self._build_map_panel(self.main_frame)
        self._build_status_and_actions(self.main_frame)
        self._update_action_state()

    # 対応要求: REQ-VALID-001, REQ-GUI-005
    def _configure_validation_styles(self) -> None:
        """入力エラー用Entry styleへ承認済みの背景色だけを設定する。

        TEntryの枠やレイアウト設定は上書きせず、エラー時も通常Entryと同じ枠表現を
        維持する。これにより既存GUIの配置・サイズ・枠表示を変更せず背景色だけを
        切り替える。

        対応要求:
            REQ-VALID-001, REQ-GUI-005
        """
        style = ttk.Style(self.root)
        style.configure(self.ENTRY_ERROR_STYLE, fieldbackground=self.ENTRY_ERROR_BACKGROUND)

    def _build_input_panel(self, parent) -> None:
        """左側の較正条件、装置条件、可動範囲、オプションを構築する。"""
        outer = ttk.Frame(parent)
        outer.grid(row=1, column=0, sticky="nsw", padx=(0, 10))
        calibration = ttk.LabelFrame(outer, text="較正条件", padding=8)
        calibration.pack(fill="x", pady=(0, 8))
        self._add_range_row(calibration, 0, "AoA [deg]", "aoa_min", "aoa_max")
        self._add_value_row(calibration, 1, "AoA 点数", "aoa_points")
        self._add_range_row(calibration, 2, "AoS [deg]", "aos_min", "aos_max")
        self._add_value_row(calibration, 3, "AoS 点数", "aos_points")
        self._add_value_row(calibration, 4, "較正点保持時間 [s]", "hold_time_s")
        files = ttk.Frame(outer)
        files.pack(fill="x", pady=(0, 8))
        ttk.Button(files, text="装置設定CSVを読み込む", command=self._choose_load_settings).pack(side="left")
        self.device_path_label = ttk.Label(files, text="未読込", width=26)
        self.device_path_label.pack(side="left", padx=(8, 0))
        geometry = ttk.LabelFrame(outer, text="装置寸法", padding=8)
        geometry.pack(fill="x", pady=(0, 8))
        self._add_value_row(geometry, 0, "Lx [mm]", "tip_offset_x")
        self._add_value_row(geometry, 1, "Ly [mm]", "tip_offset_y")
        self._add_value_row(geometry, 2, "装置形態名", "configuration_name")
        motion = ttk.LabelFrame(outer, text="移動条件", padding=8)
        motion.pack(fill="x", pady=(0, 8))
        self._add_value_row(motion, 0, "Feed rate F [unit/min]", "feed_rate")
        limits = ttk.LabelFrame(outer, text="実軸可動範囲", padding=8)
        limits.pack(fill="x", pady=(0, 8))
        for row, axis in enumerate(("x", "y", "z", "a")):
            unit = "mm" if axis in ("x", "y") else "deg"
            self._add_range_row(limits, row, f"{axis.upper()} [{unit}]", f"{axis}_min", f"{axis}_max")
        options = ttk.LabelFrame(outer, text="走査と初期化", padding=8)
        options.pack(fill="x")
        self.scan_options_label = ttk.Label(options, text="蛇行走査: —　コメント出力: —")
        self.scan_options_label.pack(anchor="w")
        self.initialization_path_label = ttk.Label(options, text="初期化Gコード: —", width=31)
        self.initialization_path_label.pack(anchor="w")

    def _build_map_panel(self, parent) -> None:
        """右側にAoA/AoS較正点マップを埋め込む。"""
        map_frame = ttk.LabelFrame(parent, text="較正点マップ", padding=8)
        map_frame.grid(row=1, column=1, sticky="nsew")
        map_frame.rowconfigure(0, weight=1)
        map_frame.columnconfigure(0, weight=1)
        self.map_view.axes.set_xlabel("AoS [deg]")
        self.map_view.axes.set_ylabel("AoA [deg]")
        self.map_view.axes.grid(True, alpha=0.3)
        self.map_canvas = FigureCanvasTkAgg(self.map_view.figure, master=map_frame)
        self.map_canvas.get_tk_widget().grid(row=0, column=0, sticky="nsew")
        self.map_canvas.draw_idle()

    def _build_status_and_actions(self, parent) -> None:
        """画面下部の非モーダル状態表示と操作ボタンを構築する。"""
        bottom = ttk.Frame(parent)
        bottom.grid(row=2, column=0, columnspan=2, sticky="ew", pady=(10, 0))
        bottom.columnconfigure(0, weight=1)
        self.status_label = ttk.Label(bottom, text=self.status_message, anchor="w", relief="sunken", padding=6)
        self.status_label.grid(row=0, column=0, columnspan=2, sticky="ew", pady=(0, 8))
        actions = ttk.Frame(bottom)
        actions.grid(row=1, column=1, sticky="e")
        self.simulation_button = ttk.Button(actions, text="シミュレーション", command=self._on_simulate)
        self.simulation_button.pack(side="left", padx=(0, 8))
        self.gcode_button = ttk.Button(actions, text="Gコード生成", command=self._generate_gcode)
        self.gcode_button.pack(side="left")
        self.send_button = ttk.Button(actions, text="AirDataControllerへ送る", command=self._send_plan)
        self.send_button.pack(side="left")

    def _add_range_row(self, parent, row: int, label: str, minimum_key: str, maximum_key: str) -> None:
        """最小値・最大値を横並びにした入力行を追加する。"""
        ttk.Label(parent, text=label, width=20).grid(row=row, column=0, sticky="w", pady=2)
        self._add_field(parent, row, 1, minimum_key)
        ttk.Label(parent, text="～").grid(row=row, column=2, padx=4)
        self._add_field(parent, row, 3, maximum_key)

    def _add_value_row(self, parent, row: int, label: str, key: str) -> None:
        """単一値の入力行を追加する。"""
        ttk.Label(parent, text=label, width=20).grid(row=row, column=0, sticky="w", pady=2)
        self._add_field(parent, row, 1, key, columnspan=3)

    def _add_field(self, parent, row: int, column: int, key: str, columnspan: int = 1) -> None:
        """走査条件は入力欄に、装置設定CSVの値はラベルに表示する。"""
        editable = key in SettingsRepository.SCAN_KEYS
        variable = tk.StringVar(value=self.DEFAULT_VALUES[key] if editable else "—")
        if editable:
            field = ttk.Entry(parent, textvariable=variable, width=11)
            variable.trace_add("write", lambda *_args: self._on_gui_input_changed())
            self._entry_widgets[key] = field
        else:
            field = ttk.Label(parent, textvariable=variable, width=11)
        field.grid(row=row, column=column, columnspan=columnspan, sticky="ew", pady=2)
        self._widget_vars[key] = variable

    def required_labels(self) -> tuple[str, ...]:
        """GUIで必須となる操作ラベルを返す。"""
        return ("シミュレーション", "Gコード生成", "装置設定CSVを読み込む")

    def _collect_raw_input(self):
        """コントローラで検証するため、現在のGUI入力内容を収集する。"""
        if self._input_provider is not None:
            return self._input_provider()
        if not self._widget_vars:
            return self.controller.get_current_settings()
        return self._settings_from_widgets()

    def _settings_from_widgets(self) -> CalibrationSettings:
        """現在の入力欄をCalibrationSettingsへ変換する。"""
        def f(key: str) -> float: return float(self._widget_vars[key].get())
        def i(key: str) -> int: return int(self._widget_vars[key].get())
        return replace(
            self.device_settings,
            aoa_min=f("aoa_min"), aoa_max=f("aoa_max"), aos_min=f("aos_min"), aos_max=f("aos_max"),
            aoa_points=i("aoa_points"), aos_points=i("aos_points"), hold_time_s=f("hold_time_s"),
        )

    # 対応要求: REQ-VALID-001, REQ-VALID-002
    def _find_numeric_parse_errors(self) -> set[str]:
        """数値へ変換できないEntryをフィールド単位で特定する。

        Returns:
            数値変換に失敗したEntryキーの集合。

        対応要求:
            REQ-VALID-001, REQ-VALID-002
        """
        invalid_fields: set[str] = set()
        for key, variable in self._widget_vars.items():
            if key not in SettingsRepository.SCAN_KEYS:
                continue
            converter = int if key in self.INTEGER_FIELDS else float
            try:
                converter(variable.get())
            except (TypeError, ValueError):
                invalid_fields.add(key)
        return invalid_fields

    # 対応要求: REQ-VALID-001, REQ-GUI-005
    def _entry_keys_for_validation_field(self, field: str) -> tuple[str, ...]:
        """ValidationIssueのfield名を実際に強調するEntryキーへ変換する。

        範囲エラーはmin/maxの関係で成立するため両Entryを対象とし、単一値エラーは
        同名Entryだけを対象とする。

        Args:
            field: ValidationIssueが示すフィールド名。

        Returns:
            背景色をエラー表示へ切り替えるEntryキー。

        対応要求:
            REQ-VALID-001, REQ-GUI-005
        """
        if field in self.VALIDATION_FIELD_ENTRIES:
            return self.VALIDATION_FIELD_ENTRIES[field]
        if field in self._entry_widgets:
            return (field,)
        return ()

    # 対応要求: REQ-VALID-001, REQ-GUI-005
    def _apply_validation_highlights(self, invalid_entry_keys: set[str]) -> None:
        """該当Entryだけの背景styleをエラー状態へ切り替える。

        枠色、配置、サイズ、新規の文字表示やアイコンは変更しない。

        Args:
            invalid_entry_keys: 背景色をエラー表示へ切り替えるEntryキー集合。

        対応要求:
            REQ-VALID-001, REQ-GUI-005
        """
        for key, entry in self._entry_widgets.items():
            style = self.ENTRY_ERROR_STYLE if key in invalid_entry_keys else self.ENTRY_NORMAL_STYLE
            entry.configure(style=style)

    # 対応要求: REQ-VALID-001, REQ-VALID-002
    def _on_gui_input_changed(self) -> None:
        """GUI入力を解析し、一時的な不正入力を非モーダルに処理する。"""
        if self._updating_widgets:
            return

        if self.device_settings is None:
            self.status_message = "装置設定CSVを読み込んでください。"
            self._refresh_status_widget()
            return

        parse_errors = self._find_numeric_parse_errors()
        if parse_errors:
            message = "数値として解釈できない入力があります。"
            self.field_errors = {key: message for key in parse_errors}
            self._apply_validation_highlights(parse_errors)
            self.status_message = message
            self.modal_dialog_requested = False
            self.simulation_enabled = False
            self.gcode_enabled = False
            self._refresh_status_widget()
            self._update_button_widgets()
            return

        settings = self._settings_from_widgets()
        self._on_input_changed(settings)

    # 対応要求: REQ-VALID-001
    def _on_input_changed(self, raw_input=None) -> None:
        """入力変更を伝搬し、検証表示、較正計画、操作可否を更新する。"""
        if raw_input is None: raw_input = self._collect_raw_input()
        validation = self.controller.on_settings_changed(raw_input)
        self._update_validation_display(validation)
        plan = self.controller.get_current_plan()
        if isinstance(plan, CalibrationPlan):
            self.map_view.render(plan); self.map_view.axes.grid(True, alpha=0.3); self._update_plan_status(plan)
            if self.map_canvas is not None: self.map_canvas.draw_idle()
        self._update_action_state()

    # 対応要求: REQ-VALID-001, REQ-GUI-005
    def _update_validation_display(self, validation_result) -> None:
        """検証結果に対応するEntry背景色と既存メッセージ領域を更新する。

        入力欄近傍へ新規の文字表示やアイコンを追加せず、既存の固定メッセージ領域へ
        入力エラー理由を表示する。

        Args:
            validation_result: フィールド単位の検証結果。

        対応要求:
            REQ-VALID-001, REQ-GUI-005
        """
        self.field_errors = {issue.field: issue.message for issue in validation_result.issues}
        invalid_entry_keys: set[str] = set()
        for issue in validation_result.issues:
            invalid_entry_keys.update(self._entry_keys_for_validation_field(issue.field))
        self._apply_validation_highlights(invalid_entry_keys)
        if self.field_errors:
            self.status_message = " / ".join(self.field_errors.values())
        elif not self.status_message.startswith("X逸脱"):
            self.status_message = "入力値は有効です。"
        self.modal_dialog_requested = False
        self._refresh_status_widget()

    # 対応要求: REQ-LIMIT-002, REQ-LIMIT-003, REQ-GUI-005
    def _update_plan_status(self, plan) -> None:
        """X/Y逸脱警告またはZ/A生成禁止状態を表示する。"""
        messages = []
        if plan.max_x_deviation > 0 or plan.max_y_deviation > 0:
            messages.append(f"X逸脱: {plan.max_x_deviation}, Y逸脱: {plan.max_y_deviation}")
        if plan.has_generation_error: messages.append("Z/A可動範囲外のため生成できません。")
        if messages: self.status_message = " / ".join(messages)
        elif not self.field_errors: self.status_message = f"入力値は有効です。較正点数: {len(plan.points)}"
        self.modal_dialog_requested = False; self._refresh_status_widget()

    # 対応要求: REQ-VALID-003, REQ-GUI-005
    def _update_action_state(self) -> None:
        """シミュレーションおよびGコード生成操作の有効／無効を更新する。"""
        allowed = bool(self.controller.can_generate()); self.simulation_enabled = allowed; self.gcode_enabled = allowed
        self._update_button_widgets()

    def _update_button_widgets(self) -> None:
        """保持中の操作可否を実際のTkボタンへ反映する。"""
        if hasattr(self, "simulation_button"): self.simulation_button.configure(state="normal" if self.simulation_enabled else "disabled")
        if hasattr(self, "send_button"):
            self.send_button.configure(state="normal" if self.last_generated_name else "disabled")
        if hasattr(self, "gcode_button"): self.gcode_button.configure(state="normal" if self.gcode_enabled else "disabled")

    def _on_load_settings(self, path: str | None = None) -> None:
        """装置設定と初期化コードを検証してから読み込む。"""
        if path is None:
            return
        try:
            settings = self.settings_repository.load(path, scan_defaults=self.DEFAULT_VALUES)
            settings = replace(settings, configuration_name=configuration_name(Path(path).stem))
            validation = InputValidator().validate(settings)
            if not validation.is_valid:
                raise ValueError(" / ".join(issue.message for issue in validation.issues))
            initialization = ""
            initialization_source = "なし"
            if settings.initialization_gcode.strip():
                initialization = settings.initialization_gcode
                initialization_source = "装置設定CSV"
            elif settings.initialization_file:
                initial_path = Path(path).parent / settings.initialization_file
                initialization = self.initialization_repository.load(str(initial_path))
                initialization_source = initial_path.name
        except (ValueError, OSError, SettingsLoadError) as exc:
            self.status_message = f"装置設定を読み込めません: {exc}"
            self.modal_dialog_requested = False
            self._refresh_status_widget()
            return
        self.device_settings = settings
        self.initialization_text = initialization
        self.device_path_label.configure(text=Path(path).name)
        self.initialization_path_label.configure(
            text=f"初期化Gコード: {initialization_source}"
        )
        serpentine = "あり" if settings.serpentine else "なし"
        comments = "あり" if settings.output_comments else "なし"
        self.scan_options_label.configure(text=f"蛇行走査: {serpentine}　コメント出力: {comments}")
        self._apply_settings_to_widgets(settings)
        self._on_gui_input_changed()

    def _choose_load_settings(self) -> None:
        """設定CSV読込元を選択する。"""
        path = filedialog.askopenfilename(
            parent=self.root, title="装置設定CSVを読み込む",
            initialdir=str(self.DEVICE_SETTINGS_DIR), filetypes=[("CSV", "*.csv")],
        )
        if path: self._on_load_settings(path)

    def _apply_settings_to_widgets(self, settings: CalibrationSettings) -> None:
        """読み込んだ設定を入力欄へ一括反映する。"""
        if not self._widget_vars: return
        values = {"configuration_name": settings.configuration_name,
                  "tip_offset_x": settings.tip_offset_x, "tip_offset_y": settings.tip_offset_y,
                  "feed_rate": settings.feed_rate,
                  "x_min": settings.axis_limits.x.minimum, "x_max": settings.axis_limits.x.maximum,
                  "y_min": settings.axis_limits.y.minimum, "y_max": settings.axis_limits.y.maximum,
                  "z_min": settings.axis_limits.z.minimum, "z_max": settings.axis_limits.z.maximum,
                  "a_min": settings.axis_limits.a.minimum, "a_max": settings.axis_limits.a.maximum}
        self._updating_widgets = True
        try:
            for key, value in values.items():
                self._widget_vars[key].set(str(value))
        finally: self._updating_widgets = False

    # 対応要求: REQ-SIM-001, REQ-GUI-004
    def _on_simulate(self) -> None:
        """現在の較正計画を使用して約10秒のシミュレーションを開始する。"""
        plan = self.controller.get_current_plan()
        if plan is None or not self.controller.can_generate(): return
        self.simulation_controller.start(plan, duration_s=10.0)
        view = getattr(self.simulation_controller, "view", None); figure = getattr(view, "figure", None)
        if figure is not None: figure.show()

    # 対応要求: REQ-GCODE-001, REQ-GUI-004
    def _on_generate_gcode(self, path: str | None = None) -> None:
        """現在の共有較正計画から`.nc`文字列を生成し保存する。"""
        if path is None: return
        plan = self.controller.get_current_plan(); settings = self.controller.get_current_settings()
        if plan is None or settings is None or not self.controller.can_generate(): return
        try:
            text = self.gcode_generator.generate(plan, settings, self.initialization_text)
            limits = settings.axis_limits
            header = f"; CAM_LIMITS {limits.z.minimum} {limits.z.maximum} {limits.a.minimum} {limits.a.maximum}\n"
            self.gcode_repository.save(path, header + text)
            name = Path(path).name
            handoff.remember_generated(name)
        except (OSError, ValueError) as exc:
            self.status_message = f"Gコードを保存できません: {exc}"; self.modal_dialog_requested = False; self._refresh_status_widget(); return
        self.last_generated_name = name
        self.status_message = f"Gコードを保存しました: {name}"
        self._update_button_widgets()
        self._refresh_status_widget()

    def _send_plan(self):
        """最後に保存したG-Codeの名前をControllerへ送る。"""
        name = self.last_generated_name
        if not name:
            return
        try:
            if not (handoff.gcode_directory() / name).is_file():
                raise FileNotFoundError(f"保存済みのGコードが見つかりません: {name}")
            handoff.send_plan(name)
            self.status_message = f"AirDataControllerに読込を要求しました: {name}"
        except (OSError, ValueError) as exc:
            self.status_message = f"計画を渡せません: {exc}"
        self._refresh_status_widget()

    def _generate_gcode(self) -> None:
        """較正計画を既定のフォルダに自動命名して保存する。"""
        if not self.controller.can_generate():
            return
        settings = self.controller.get_current_settings()
        try:
            directory = handoff.gcode_directory()
            path = directory / plan_filename(settings)
            directory.mkdir(parents=True, exist_ok=True)
        except (OSError, ValueError) as exc:
            self.status_message = f"Gコードを保存できません: {exc}"
            self._refresh_status_widget()
            return
        if path.exists() and not messagebox.askyesno(
            "Gコードを上書き", f"同じ名前のGコードを上書きしますか？\n{path.name}", parent=self.root,
        ):
            return
        self._on_generate_gcode(str(path))

    def _refresh_status_widget(self) -> None:
        """ヘッドレステストでは何もせず、実GUIがある場合だけ状態ラベルを更新する。"""
        if hasattr(self, "status_label"): self.status_label.configure(text=self.status_message)
