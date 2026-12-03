from dataclasses import replace
from pathlib import Path
from tempfile import TemporaryDirectory
"""MainWindow のGUI制御単体テスト。

File: test_gui.py
日本語表示要素、非モーダル検証表示、警告/エラー状態、各操作イベントの依存呼出しを検証する。
docs/test_specification.md の TEST-UNIT-100..110,121 に対応する。
"""

import unittest
from unittest.mock import Mock, patch

from gui import MainWindow
import handoff
from repositories import SettingsLoadError
from tests.test_support import make_settings


class TestMainWindow(unittest.TestCase):
    """build_ui=FalseでMainWindowのイベント制御と表示状態をGUI実体から分離して確認する。"""

    def setUp(self):
        """MainWindowの全外部依存をMock化して制御ロジックだけを観測可能にする。"""
        self.controller = Mock()
        self.settings_repo = Mock()
        self.init_repo = Mock()
        self.gcode_generator = Mock()
        self.gcode_repo = Mock()
        self.map_view = Mock()
        self.sim_controller = Mock()
        self.window = MainWindow(
            root=Mock(),
            controller=self.controller,
            settings_repository=self.settings_repo,
            initialization_repository=self.init_repo,
            gcode_generator=self.gcode_generator,
            gcode_repository=self.gcode_repo,
            map_view=self.map_view,
            simulation_controller=self.sim_controller,
            build_ui=False,
        )

    def test_required_japanese_labels_and_buttons_are_defined(self):
        """TEST-UNIT-100

        テスト目的:
            必須操作ボタンの日本語ラベル定義を確認する。

        テスト手順:
            1. テスト対象の処理を実行し、結果を確認する。
            2. テスト対象のメソッドを呼び出して結果を取得する。
            3. 取得した結果を期待値と比較する。

        パスクライテリア:
            シミュレーション、Gコード生成、装置設定CSV読込のラベルを持つこと。

        検証根拠:
            MainWindowが公開するrequired_labels()を直接照合するため、UI構築前でも必須日本語操作名称の欠落を検出できる。
        """
        labels = self.window.required_labels()
        for text in ("シミュレーション", "Gコード生成", "装置設定CSVを読み込む"):
            self.assertIn(text, labels)

    def test_validation_error_changes_target_background_and_shows_existing_message(self):
        """TEST-UNIT-101

        テスト目的:
            入力エラー時に該当Entryの背景だけを変え、既存メッセージ領域へ理由を表示することを確認する。

        テスト手順:
            1. エラー用背景色はレビュー承認済みの薄い赤 #FFECEC とする。エラーstyleはfieldbackgroundだけを設定し、枠設定や新規GUI要素を追加しない。
            2. テスト対象のメソッドを呼び出して結果を取得する。
            3. 取得した結果を期待値と比較する。

        パスクライテリア:
            feed_rateエラー時、feed_rateだけをエラーstyleとし、status_messageへ理由を表示し、モーダル表示しないこと。

        検証根拠:
            実Entry相当Mockへのstyle適用とstatus_messageを同時観測するため、対象欄の視覚強調と既存メッセージ領域への理由表示を確認できる。さらにStyle.configureの引数を確認することで、枠色等を上書きせず背景色だけを変更することを確認できる。
        """
        feed_entry = Mock()
        hold_entry = Mock()
        self.window._entry_widgets = {
            "feed_rate": feed_entry,
            "hold_time_s": hold_entry,
        }

        issue = Mock(field="feed_rate", message="Feed rateが不正", severity=Mock(name="ERROR"))
        self.window._update_validation_display(Mock(issues=[issue]))

        self.assertEqual("#FFECEC", self.window.ENTRY_ERROR_BACKGROUND)
        feed_entry.configure.assert_called_with(style=self.window.ENTRY_ERROR_STYLE)
        hold_entry.configure.assert_called_with(style=self.window.ENTRY_NORMAL_STYLE)
        self.assertIn("feed_rate", self.window.field_errors)
        self.assertEqual("Feed rateが不正", self.window.status_message)
        self.assertFalse(self.window.modal_dialog_requested)

        style = Mock()
        with patch("gui.ttk.Style", return_value=style):
            self.window._configure_validation_styles()
        style.configure.assert_called_once_with(
            self.window.ENTRY_ERROR_STYLE,
            fieldbackground=self.window.ENTRY_ERROR_BACKGROUND,
        )

        # 数値へ変換できない入力も、汎用inputエラーではなく該当Entryを特定する。
        self.window._widget_vars = {
            "aoa_min": Mock(get=Mock(return_value="abc")),
            "hold_time_s": Mock(get=Mock(return_value="1.0")),
        }
        self.assertEqual({"aoa_min"}, self.window._find_numeric_parse_errors())
        self.window.device_settings = make_settings()
        self.window._on_gui_input_changed()
        self.assertIn("数値として解釈できない", self.window.status_message)
        self.assertFalse(self.window.modal_dialog_requested)

    def test_validation_error_background_and_message_clear_after_recovery(self):
        """TEST-UNIT-102

        テスト目的:
            入力不正解消後にEntry背景と既存メッセージ領域のエラー理由が自動解除されることを確認する。

        テスト手順:
            1. テスト対象の処理を実行し、結果を確認する。
            2. テスト対象のメソッドを呼び出して結果を取得する。
            3. 取得した結果を期待値と比較する。

        パスクライテリア:
            issue有り→issue無しの連続更新後、feed_rateへ通常styleが再適用され、入力エラー理由が消えること。

        検証根拠:
            同一Entryへのstyle呼出し順とstatus_messageの遷移を観測するため、内部field_errorsだけ消えて背景色またはエラーメッセージが残留する不具合を検出できる。
        """
        feed_entry = Mock()
        self.window._entry_widgets = {"feed_rate": feed_entry}
        issue = Mock(field="feed_rate", message="error", severity=Mock(name="ERROR"))

        self.window._update_validation_display(Mock(issues=[issue]))
        self.assertEqual("error", self.window.status_message)
        self.window._update_validation_display(Mock(issues=[]))

        self.assertEqual(
            [
                unittest.mock.call(style=self.window.ENTRY_ERROR_STYLE),
                unittest.mock.call(style=self.window.ENTRY_NORMAL_STYLE),
            ],
            feed_entry.configure.call_args_list,
        )
        self.assertNotIn("feed_rate", self.window.field_errors)
        self.assertEqual("入力値は有効です。", self.window.status_message)

    def test_xy_warning_shows_separate_deviations_without_resultant(self):
        """TEST-UNIT-103

        テスト目的:
            X/Y飽和警告が各軸偏差を別々に表示し合成距離を表示しないことを確認する。

        テスト手順:
            1. テスト対象の処理を実行し、結果を確認する。
            2. テスト対象のメソッドを呼び出して結果を取得する。
            3. 取得した結果を期待値と比較する。

        パスクライテリア:
            status_messageにX=1.25,Y=2.5を含み「合成」を含まないこと。

        検証根拠:
            異なるX/Y偏差値を与えて双方の数値と禁止語を同時確認するため、軸別表示と合成距離非表示を直接検証できる。
        """
        plan = Mock(max_x_deviation=1.25, max_y_deviation=2.5, has_generation_error=False)
        self.window._update_plan_status(plan)
        text = self.window.status_message
        self.assertIn("X", text); self.assertIn("1.25", text); self.assertIn("Y", text); self.assertIn("2.5", text)
        self.assertNotIn("合成", text)

    def test_rotational_error_disables_actions(self):
        """TEST-UNIT-104

        テスト目的:
            Controllerが生成不可を返す場合にSim/G-code操作が両方無効になることを確認する。

        テスト手順:
            1. テスト対象の処理を実行し、結果を確認する。
            2. テスト対象のメソッドを呼び出して結果を取得する。
            3. 取得した結果を期待値と比較する。

        パスクライテリア:
            can_generate=Falseでsimulation_enabled=Falseかつgcode_enabled=Falseとなること。

        検証根拠:
            UI状態更新の唯一の入力条件をMockで固定し2操作の状態を直接観測するため、生成禁止エラー時の操作抑止を確認できる。
        """
        self.controller.can_generate.return_value = False
        self.window._update_action_state()
        self.assertFalse(self.window.simulation_enabled)
        self.assertFalse(self.window.gcode_enabled)

    def test_valid_plan_enables_actions(self):
        """TEST-UNIT-105

        テスト目的:
            生成可能状態ではSim/G-code操作が両方有効になることを確認する。

        テスト手順:
            1. テスト対象の処理を実行し、結果を確認する。
            2. テスト対象のメソッドを呼び出して結果を取得する。
            3. 取得した結果を期待値と比較する。

        パスクライテリア:
            can_generate=Trueでsimulation_enabled/gcode_enabled=Trueとなること。

        検証根拠:
            TEST-UNIT-104の反対条件を同じ公開状態で観測するため、有効化・無効化双方の状態更新を境界なく確認できる。
        """
        self.controller.can_generate.return_value = True
        self.window._update_action_state()
        self.assertTrue(self.window.simulation_enabled)
        self.assertTrue(self.window.gcode_enabled)

    def test_device_csv_applies_and_loads_relative_initialization(self):
        settings = replace(make_settings(), initialization_file="init.nc")
        self.settings_repo.load.return_value = settings
        self.init_repo.load.return_value = "G54\n"
        self.window.device_path_label = Mock()
        self.window.initialization_path_label = Mock()
        self.window.scan_options_label = Mock()
        with patch.object(self.window, "_on_gui_input_changed") as refresh:
            self.window._on_load_settings("rig/settings.csv")
        self.assertEqual(replace(settings, configuration_name="settings"), self.window.device_settings)
        self.assertEqual("G54\n", self.window.initialization_text)
        self.init_repo.load.assert_called_once_with(str(Path("rig") / "init.nc"))
        refresh.assert_called_once_with()

    def test_device_csv_picker_and_embedded_initialization(self):
        code = "G21\nG90"
        self.settings_repo.load.return_value = replace(
            make_settings(), initialization_gcode=code, initialization_file="legacy.nc",
        )
        self.window.device_path_label = Mock()
        self.window.initialization_path_label = Mock()
        self.window.scan_options_label = Mock()
        with (
            patch("gui.filedialog.askopenfilename", return_value="rig/V001.csv") as dialog,
            patch.object(self.window, "_on_gui_input_changed"),
        ):
            self.window._choose_load_settings()
        self.assertEqual(str(MainWindow.DEVICE_SETTINGS_DIR), dialog.call_args.kwargs["initialdir"])
        self.assertTrue(MainWindow.DEVICE_SETTINGS_DIR.is_dir())
        self.assertEqual(code, self.window.initialization_text)
        self.window.initialization_path_label.configure.assert_called_once_with(text="初期化Gコード: 装置設定CSV")
        self.init_repo.load.assert_not_called()

    def test_simulation_uses_current_plan(self):
        """TEST-UNIT-109

        テスト目的:
            シミュレーションイベントがControllerのcurrent planを10秒指定で使用することを確認する。

        テスト手順:
            1. テスト対象の処理を実行し、結果を確認する。
            2. テスト対象のメソッドを呼び出して結果を取得する。
            3. 取得した結果を期待値と比較する。

        パスクライテリア:
            SimulationController.start(plan,duration_s=10.0)を1回呼ぶこと。

        検証根拠:
            Controllerから得たplanとSimControllerへの引数同一性を確認するため、別計算結果を使用せず同一planを渡す設計を確認できる。
        """
        plan = Mock(); self.controller.get_current_plan.return_value = plan
        self._prepare_generation_state(True)
        self.window._on_simulate()
        self.sim_controller.start.assert_called_once_with(plan, duration_s=10.0)

    def test_generate_gcode_sequence(self):
        """TEST-UNIT-110

        テスト目的:
            Gコード生成イベントがcurrent plan/settingsから生成しRepositoryへ保存することを確認する。

        テスト手順:
            1. テスト対象の処理を実行し、結果を確認する。
            2. テスト対象のメソッドを呼び出して結果を取得する。
            3. 取得した結果を期待値と比較する。

        パスクライテリア:
            Generatorへplan/settings/initを渡し、生成文字列を指定pathへsaveすること。

        検証根拠:
            GeneratorとRepositoryの両Mock呼出しを確認するため、GUIイベントのデータフローと保存先受渡しを直接検証できる。
        """
        plan = Mock(); settings = make_settings()
        self.controller.get_current_plan.return_value = plan
        self.controller.get_current_settings.return_value = settings
        self._prepare_generation_state(True)
        self.gcode_generator.generate.return_value = "G21\n"
        self.window.initialization_text = ""
        with (
            TemporaryDirectory() as tmp,
            patch.object(handoff, "SHARED", Path(tmp) / "shared"),
            patch.object(handoff, "APPS", Path(tmp) / "apps"),
        ):
            def save(path, text):
                Path(path).write_text(text, encoding="utf-8")

            self.gcode_repo.save.side_effect = save
            self.window._generate_gcode()
            name = self.window.last_generated_name
            self.assertEqual("V001_AoA-10to10_3pt_AoS-10to10_3pt_hold1s.nc", name)
            directory = Path(tmp) / "data" / "gcode"
            path = directory / name
            self.assertEqual(name, handoff.latest_generated_name())
            self.assertTrue(path.read_text().startswith("; CAM_LIMITS "))

            # 生成後に入力が無効になっても、保存済みファイルを指定して送る。
            self._prepare_generation_state(False)
            with patch.object(handoff.subprocess, "Popen"):
                self.window._send_plan()
            self.assertEqual([str(directory), name], (handoff.SHARED / "load-plan").read_text().splitlines())
            self.assertFalse((handoff.SHARED / "latest.nc").exists())
            self.gcode_generator.generate.assert_called_once_with(plan, settings, "")

    def test_failed_csv_load_keeps_existing_state_and_notifies_user(self):
        """TEST-UNIT-121

        テスト目的:
            設定CSV読込失敗時に既存状態を変更せず非モーダル通知することを確認する。

        テスト手順:
            1. 既存settings/planを保持した状態でRepositoryだけを失敗させる。
            2. テスト対象のメソッドを呼び出して結果を取得する。
            3. 取得した結果を期待値と比較する。

        パスクライテリア:
            SettingsLoadError時にapply_settingsを呼ばず、理由をstatus_messageへ表示し、モーダル要求しないこと。

        検証根拠:
            適用API未呼出し、エラー理由表示、非モーダル状態を同時確認するため、部分適用禁止とユーザー通知を一連の失敗経路として検証できる。
        """
        old_settings = make_settings(feed_rate=55.0); old_plan = Mock()
        self.controller.get_current_settings.return_value = old_settings
        self.controller.get_current_plan.return_value = old_plan
        self.settings_repo.load.side_effect = SettingsLoadError("feed_rateがありません")
        self.window._on_load_settings("bad.csv")
        self.controller.apply_settings.assert_not_called()
        self.assertIn("feed_rate", self.window.status_message)
        self.assertFalse(self.window.modal_dialog_requested)

    def _prepare_generation_state(self, can_generate: bool) -> None:
        """操作イベントテスト用にControllerの生成可否を固定する。"""
        self.controller.can_generate.return_value = can_generate


if __name__ == "__main__":
    unittest.main()
