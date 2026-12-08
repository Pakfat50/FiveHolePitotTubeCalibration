# 5孔ピトー管較正Gコード生成

5孔ピトー管の較正条件から、GRBL対応の4軸（X/Y/Z/A）Gコードを生成するGUIアプリケーションです。AoA/AoSの較正点を作成し、装置の実軸可動範囲、軸変換、蛇行走査、保持時間、Feed rateを考慮した較正計画を生成します。

## 主な機能

- AoA/AoSの範囲・点数を指定した較正点生成
- Pitch/RollおよびX/Y補正を含む実軸指令への変換
- 実軸可動範囲の検証と逸脱・生成禁止状態の表示
- 較正点マップによる走査順序の確認
- シミュレーションによる姿勢・較正点の再生確認
- 初期化Gコードの読込とGRBL向けGコードの生成
- 装置設定CSVの読込と参照表示
- 日本語GUIと要求・設計・テスト・APIのトレーサビリティ

## 起動方法

以下のコマンドはこのフォルダ（`apps/gcode_generator`）で実行します。

```bash
python main.py
```

起動時に使用中のPythonでNumPyとMatplotlibを確認し、不足分をpipで導入します。オフラインではPython・OSに適合する依存先を含むwheel一式を `apps/wheelhouse/` に配置してください。このフォルダがある場合、pipはそこからのみ取得します。

## 起動からGコード生成まで

1. `python main.py` でGUIを起動します。
2. AoAとAoSの最小値・最大値、各点数（2点以上）と保持時間（秒）を入力します。
3. 入力欄の直下にある「装置設定CSVを読み込む」で、実機用に準備したCSVを選びます。ボタンの右に読み込んだファイル名が表示されます。較正点マップを確認します。
4. 「シミュレーション」で走査を確認し、「Gコード生成」でNCファイルを保存します。

![装置設定CSVを読み込んだGUI](docs/media/device-settings.png)

### 装置設定CSV

[記入例](device-settings/device-settings.example.csv)を同じフォルダ内に `V001.csv` などの名前でコピーし、装置に合わせて値を設定します。「装置設定CSVを読み込む」を押すと、アプリ内の `apps/gcode_generator/device-settings/` がファイル選択ダイアログに最初に表示されます。

列は `key,value` です。装置形態名（CSVの拡張子を除いたファイル名）、Lx・Ly、Feed rate、X/Y/Z/Aの軸可動範囲、蛇行走査、Gコードコメントの設定は、読み込み後にテキストで参照表示されます。CSV未読込の状態では生成・送信・シミュレーションは有効になりません。

初期化Gコードは `initialization_gcode` の値に直接書きます。複数行の場合は、改行を含む値全体を半角の二重引用符で囲みます。

```csv
initialization_gcode,"G21
G90"
```

初期化が不要な場合は `initialization_gcode,` と空欄にできます。旧形式の `initialization_file,init.nc` が残っている場合は、直書きの値が空欄のときに既存ファイルを読み込みます。相対パスの基準はCSVのフォルダです。AoA・AoS・保持時間は画面入力を優先します。

### シミュレーションする

![シミュレーション画面](docs/media/03-simulation-start.png)

「シミュレーション」を押すと、較正計画を変更せずに表示を再生します。シミュレーション画面では横面図、正面図、較正点マップ、シークバー、再生／一時停止を確認できます。

![シミュレーション途中](docs/media/04-simulation-progress.png)

- シミュレーションは実機を動かしません。
- 表示で問題がある場合は、Gコードを生成しないでください。
- 完了後は最終較正点を保持し、自動ループしません。
- 条件を変更した場合は、再度シミュレーションしてください。

### Gコードを生成する

![Gコード生成完了](docs/media/05-gcode-generated.png)

1. 入力値が有効であることを確認します。
2. X/Y逸脱量、Z/A可動範囲外警告がないことを確認します。
3. シミュレーションで走査順を確認します。
4. 「Gコード生成」を押します。
5. リポジトリ内の [data/gcode/](../../data/gcode/) に自動命名して保存されます。同名のファイルがある場合は上書きを確認します。
6. 保存完了メッセージに表示されたファイル名を確認します。

生成器はホーミング命令（`$H`）を追加しません。読み込んだ初期化コードに明記した命令はそのまま出力します。

生成後は、ファイル内容を確認してからCNC.js／GRBLへ読み込んでください。

### 代表的な注意点

- AoA/AoSの単位はdeg、寸法の単位はmmです。
- ±30degを超えるAoA/AoSは警告対象です。
- 実軸のZ/A範囲外を無視して生成しないでください。
- 実機運転前に、CNC.js、GRBL、原点、工具・治具、非常停止を確認してください。
- シミュレーションは機械の安全確認や干渉確認を完全には代替しません。

## ドキュメント

- [要求仕様書](https://pakfat50.github.io/FiveHolePitotTubeCalibration/pitot_calibration_gui_spec/)
- [アーキテクチャ設計書](https://pakfat50.github.io/FiveHolePitotTubeCalibration/architecture_design/)
- [テスト仕様書](https://pakfat50.github.io/FiveHolePitotTubeCalibration/test_specification/)
- [製品コードAPI](https://pakfat50.github.io/FiveHolePitotTubeCalibration/api/)
- [テストコードAPI](https://pakfat50.github.io/FiveHolePitotTubeCalibration/test-api/)
- [開発プロセスルール](https://pakfat50.github.io/FiveHolePitotTubeCalibration/development_process_guideline/)
- [トレーサビリティ運用ルール](https://pakfat50.github.io/FiveHolePitotTubeCalibration/traceability_rules/)
- [製品コード開発ルール](https://pakfat50.github.io/FiveHolePitotTubeCalibration/product_code_guideline/)
- [テストコード開発ルール](https://pakfat50.github.io/FiveHolePitotTubeCalibration/test_doxygen_guideline/)

## 開発者向け

```bash
python tools/check_artifacts.py
python -m unittest discover -s tests -v
```

ドキュメントサイトをローカルで確認する場合は、apps/gcode_generator 内で以下を実行します。

```bash
python -m pip install mkdocs-material "mkdocstrings[python]"
mkdocs serve
```

ブラウザで `http://127.0.0.1:8000/` を開きます。

## ライセンス

[MIT License](LICENSE)

## 関連アプリの起動

画面最上段のボタンからAirDataControllerとAirData Calibrationを起動できます。「AirDataControllerへ送る」は、最後に保存したG-Codeのファイル名を渡し、Controllerでそのファイルを読み込みます。条件を変更した場合は「Gコード生成」で保存してから送ってください。

![関連アプリの起動ボタン](docs/app-launcher.png)

## G-Codeのファイル名

装置設定CSVのファイル名（拡張子を除く）、AoA・AoSの範囲・点数、保持時間から、保存するファイル名を自動で決定します。

`V001_AoA-10to10_5pt_AoS-5to5_3pt_hold1s.nc`

AoA・AoSの条件、保持時間、装置形態名はファイル内にも記録され、AirDataControllerのファイル選択画面で確認できます。
