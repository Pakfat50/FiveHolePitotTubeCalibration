# AirDataController

4軸の手動調整・IMUによる位置確認付き自動走査と、AirDataMonitorの計測・記録をまとめたデスクトップアプリ。運転仕様は[仕様書](specification.md)、受入項目は[試験仕様](test_specification.md)を参照。

## 起動

Windows 11ではPython 3.10以上とJDK 17以上を使用する。Java Swingで構成し、計測画面の描画・較正換算は既存MonitorのJavaコードを取り込んだ。Pythonは生成アプリとの相互起動とJavaのビルド起動に用いる。

1. オンラインのWindows 11では、利用可能なJDKがなければ起動時にWinGetでEclipse Temurin JDK 21を導入する。インストーラーの権限確認が出たら内容を確認する。オフラインPCではWindows用JDK 17以上のZIPをこのフォルダの `jdk/` に展開する。`jdk/bin/java.exe` と `jdk/jdk-21…/bin/java.exe` のどちらも検出できる。
2. [jSerialComm 2.11.0](https://repo.maven.apache.org/maven2/com/fazecast/jSerialComm/2.11.0/jSerialComm-2.11.0.jar)は初回起動時に自動取得し、SHA-256を確認して `lib/jSerialComm-2.11.0.jar` に保存する。次回以降は検証済みのファイルを再利用する。オフラインPCでは事前に同じ場所へコピーする。SHA-256は`c61e6b567c395d5e35d942806998e45b296658cc14d24c1abb410ed0785ba6cd`。`AIRDATA_SERIAL_JAR`で別の配置先も指定できる。
3. `start.bat` を実行する。初回から `JAVA_HOME`、同梱の `jdk/`、ユーザーフォルダの `.jdks/`、`PATH`、Windowsの標準インストール先の順に候補を調べ、コンパイラが動作するJDK 17以上を使って起動する。Windowsの環境変数を手動で編集する必要はない。関連アプリからの起動や `python launch.py` でも同じ自動検出を使用する。
4. 画面のみ確認する場合は`python launch.py --demo`で起動する。模擬接続と表示し、実ポートを列挙しない。

jarとJDKは事前に取得してオフラインPCへ転送できる。利用できるJDKを検出した場合、WinGetの実行は省略する。アプリ間の通知はユーザー別の `.fivehole-calibration` を使い、未保存ログはその中の `unsaved` に保持する。保存したデータの既定フォルダはリポジトリ内の [data/](../../data/) とする。装置設定はJava Preferencesに保存する。

## 関連アプリ

ウィンドウ最上段の「G-Code Generatorを起動」と「AirData Calibrationを起動」で、計画作成と較正解析のアプリを起動できる。起動にはControllerと同じPython環境を使う。Tkinterとpipを含むPythonを使用する。関連アプリの起動時に、そのアプリに不足しているPythonパッケージを自動導入する。オフラインPCでは依存先を含むwheel一式を `apps/wheelhouse/` に配置する。

- [G-Code Generator](../gcode_generator/README.md)
- [AirData Calibration](../AirDataCalibration/README.txt)

## 実機での初回操作

- RP2040には本ブランチのAirDataLoggerを書き込む。要求`I`への識別応答は`#AIRDATA 1`、要求`?`への同期応答は`#CLOCK <millis>`。通常の18列TSVは維持する。
- 装置設定で各軸の原点からの可動範囲を入力する。CNCjsで使用したDTR/RTSに合わせる。初期候補はDTR ON / RTS OFF、115200 baud。GRBLは起動応答・版・4軸座標・`$13=0`を確認する。grbl-Mega-5Xが5軸以上を報告する場合は、`$I` の `[AXS:…]` で先頭4軸がXYZAと確認でき、座標の個数も一致する場合に接続する。接続失敗時には起動応答、版、報告単位、座標数、最終受信行を表示する。USB識別情報から明らかな機器逆指定を拒否し、通信応答でも機種を確認する。
- GRBL起動ブロックに自動移動が含まれないことを確認する。接続後に必要に応じてアンロックする。各軸を有限量で寸動し、個別にゼロ登録する。原点未確定時は1以下・送り60以下で制限する。
- 生成アプリの「AirDataControllerへ送る」で、最後に生成したG-Codeを保存時のファイル名で読み込む。「最新G-Codeを読み込む」でも同じファイルを開ける。「G-Codeを開く」はリポジトリ内の `data/gcode/` を初期表示する。読み込みだけでは移動せず、全軸原点と両接続を確認して共通バーの▶で開始する。ログが必要な場合は先に「計測開始」を押す。未記録の場合は確認ダイアログで記録なしの実行を選べる。
- 通常は各点へ1回移動し、静定後の偏差が許容外ならゲイン1で最大2回補正する。初回移動の送りはG-Code、微調整の送りは装置設定のFeedrate（初期値60単位/min）を使う。Z/A推定バックラッシュは任意設定。保持時間は静止条件・到達条件が新しいサンプルで10回連続成立した後に数える。
- Ⅱはホールド、▶は再開。■で走査を中断した場合はリセットで残留指令を破棄してから原点を再確認する。リセットとアンロックは別操作。終了時も保存案内の前にソフトリセットを送信する。

GRBLのみで手動調整、RP2040のみで単独計測ができる。生・較正モニター、係数読込、表示LPF、表示範囲、18列生CSV保存を備える。走査CSVは指令8列を末尾に追加する。同期境界が不確かな行は点・目標を空欄、保持0で記録し、後処理から除外する。走査設定と計画・版・終了結果はCSVと同名の`.run.properties`へ保存する。

共通バーから各タブで実行・一時停止・停止と計測操作を行える。画面下には最新メッセージと、GRBLに送ったRoll・Pitchおよびそこから換算したα・βを含むステータスを表示する。

## 検証

2026-12-01にLinux上のJDK 21でビルドし、実ウィンドウを起動して模擬GRBL・RP2040を通した操作を確認した。[検証結果](verification.md)に実施項目と実機での残確認を記載する。

共通操作バーは2行構成。左上にGRBLとRP2040のポート選択・開閉・再検索、左下に読込中のG-Codeファイル名と、右揃えの読込ボタンを配置。中央には同じ幅の3列で、上段に計測・ログ保存、下段に自動試験を配置。右端は上段にリセット、下段にアンロックを同じ幅で配置し、各グループの間隔を揃えている。進捗バーは操作ボタンの直下に表示する。画面下部では最新通知の直下に、接続状態・IMU姿勢・受信／記録行数・指示値を1行にまとめて表示する。以下は通常起動時の画面（機器未接続）。
装置操作の画像では、既存の画面キャプチャに現在のSwingプレビューを合成して表示している。

![装置操作画面](figures/actual_scan.png)

![生データ画面](figures/actual_monitor_raw.png)

![較正データ画面・係数未選択](figures/actual_monitor_calibrated.png)

### 模擬データでの表示例

`--demo` で起動し、サンプルの `V001_AoA1to2_2pt_AoS0to0.2_2pt_hold1.5s.nc` を読み込んで撮影した画面。4点中1点の試験が完了し、進捗25%で一時停止している。

![サンプルG-Codeを読み込んだ装置操作画面](figures/demo_current_operation.png)

![模擬の差圧・姿勢を表示した計測モニター画面](figures/demo_current_monitor.png)

較正データタブでは、模擬差圧にサンプル係数 `cal_2f67.csv` を適用した推定動圧・迎角・横滑り角を表示する。

![模擬差圧を換算した較正データ画面](figures/demo_current_calibrated.png)

## 較正ログの登録

「計測開始」で記録を始める。計測停止後に「ログ保存」を押し、ピトー管のシリアルと基準動圧（Pa）を入力して「較正用に保存」を選ぶと、リポジトリ内へ次の規則で保存する。日付は計測開始時のローカル日付。

```text
data/logs/<シリアル>/<YYYYMMDD>/<シリアル>_<動圧>_<YYYYMMDD>.csv
data/logs/PT_004/20261204/PT_004_25.5_20261204.csv
```

基準動圧の末尾のゼロは省く。別日のログは別フォルダに残り、同じシリアル・日付・動圧のログは上書きしない。「保存先を指定」は `data/logs/` を初期表示する。

AirData Calibrationの「登録ログを読み込む」でシリアルと較正日を選ぶと、その日のCSVと基準動圧が一括で入力される。


## 較正係数の読み込み

計測モニターの「較正データ」で「較正係数CSV読込」を押し、ピトー管シリアルと較正データを選ぶ。較正データは新しい日付を先頭に表示する。

AirData Calibrationで保存した係数は、リポジトリ内の `data/coefficients/<シリアル>/<シリアル>_<YYYYMMDD>.csv` から取得する。「CSVファイルを指定」で従来の係数ファイルも読み込める。

![シリアルと較正データの選択](figures/coefficient-selector.png)

### 較正ログの保存と読み込みの画面例

以下は模擬接続で、同じ計測CSVを保存して読み込んだときの画面。

1. AirDataControllerの「計測開始」で記録し、停止後に「ログ保存」を押す。ピトー管シリアルと基準動圧を入力し、「較正用に保存」を選ぶ。

   ![AirDataControllerの計測ログ保存画面](figures/log-registration.png)

2. 指定形式のフォルダに保存され、画面下部の通知に保存先が出る。

   ![AirDataControllerのログ保存完了画面](figures/log-saved.png)

3. AirData Calibrationの「登録ログを読み込む」でシリアルと較正日を選ぶ。

   ![AirData Calibrationの登録ログ選択画面](../AirDataCalibration/log-selection.png)

4. 「この日のログを読み込む」を押すと、その日付のCSVと基準動圧が入力一覧に入る。

   ![AirData Calibrationの登録ログ読込後](../AirDataCalibration/log-loaded.png)

## Gコード生成GUI

装置設定CSVを読み込み、AoA・AoSの最小値・最大値・点数と、各較正点の保持時間を設定する。Feedrate、Lx、Lyなどの装置設定はテキストで参照表示される。

![装置設定CSVを読み込んだGコード生成GUI](../gcode_generator/docs/media/device-settings.png)

[生成アプリの使い方と装置設定CSVの記入例](../gcode_generator/README.md#装置設定csv)

## G-Code読込時の計画情報

「G-Codeを開く」の選択画面で、生成ファイル内の装置形態名、AoA・AoSの角度範囲と点数、各較正点の保持時間を確認できる。旧形式のG-Codeも読み込める。

![G-Code選択時の計画情報](figures/gcode-preview.png)


G-Codeを読み込むと、進捗バーの左にAoA・AoSそれぞれの範囲と点数、各点の保持時間が表示される。進捗バーは「計測開始」の左端から「リセット」の右端までを使い、値の文字数で伸縮しない。

![進捗バーと較正計画の5項目](figures/progress-summary.png)

### 指令軌跡

「装置操作」の自動較正欄では、G-Codeの本文と並べて、ロール（A軸）、ピッチ（Z軸）、X・Yの予定指令を4段で表示する。横軸は第1点到達からの指令順を示す。点間移動は一律1秒分の幅、保持区間はG-Codeの指定秒数に比例する幅で描き、時間の数値や単位は表示しない。

進捗バーと連動し、保持まで完了した点に対応する部分だけが緑になる。残りは灰色で、一時停止や停止中も完了分を確認できる。G-Code欄では実行中の行を黄色、その行より前をコメントも含めて灰色の文字で表示する。長い行は折り返し、縦に長い計画は実行中の行が中央付近に来るようスクロールする。静定待ち、微調整、加減速、実測値はグラフに含めない。

![指令軌跡の表示例。完了済みの区間を緑で表示](figures/plan-timeline.png)
