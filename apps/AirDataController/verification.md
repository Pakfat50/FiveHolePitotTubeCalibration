# 実装確認結果

2026-12-01、Linux・OpenJDK 21で実施。スクリーンショットはXvfb上で実際のSwingアプリを起動し、`java.awt.Robot`で表示領域を撮影したもの。接続先は模擬GRBL・模擬RP2040で、タイトルと接続状態に模擬接続を表示している。

| 確認 | 結果 |
|---|---|
| Java本体・テストのコンパイル | 成功 |
| CoreTest | 反転時の補償、同方向オフセット維持、連続9回OFF・10回ON、ヒステリシス、欠測時の保持解除、未解釈初期化命令の拒否を確認 |
| Smoke | 実ウィンドウ上で両接続の識別、4軸原点登録、2点走査、一時停止・再開、保持指令付きCSV、完了点数、CSV保存、両モニター、リセット時の原点失効を確認 |
| G-Code作成アプリ既存テスト | 190件成功。既存のmatplotlibレイアウト警告あり |
| AirDataCalibrationテスト | 9件中8件成功、既存の1件スキップ。新規3件で偏差閾値の直下・等値・超過、保持解除・点切替境界、周期差、旧6列解析入力を確認 |
| 走査記録 | 先頭18列の生値と指令8列を保存。保持ONを含むこと、保存後に再記録可能になることを確認 |

テストの再実行例（Linuxのクラスパス区切りは`:`、Windowsは`;`）

```sh
java -m jdk.compiler/com.sun.tools.javac.Main -encoding UTF-8 -cp lib/jSerialComm-2.11.0.jar -d build *.java tests/*.java
java -cp build:lib/jSerialComm-2.11.0.jar CoreTest
java -cp build:lib/jSerialComm-2.11.0.jar Smoke /absolute/output/directory
```

Smokeは表示可能なデスクトップで実行する。ユーザー設定との混在を避ける場合はJavaの`-Duser.home`で試験用ディレクトリを指定する。

## 実機で残る確認

Windows 11での起動・COM占有とUSB抜去、現用MegaのDTR/RTSによる起動リセットとCNCjsとの応答比較、4軸GRBLの状態・送り・停止動作、RP2040スケッチのビルドと実機時計同期、物理ソフトリミット、推定バックラッシュの適正値、長時間100 Hz記録と欠落検出は実機未確認。[試験仕様](test_specification.md)の受入完了とは区別する。

![一時停止中の実画面](figures/actual_scan.png)

![生データの実画面](figures/actual_monitor_raw.png)

![較正表示の実画面・係数未選択](figures/actual_monitor_calibrated.png)

![リセット後の実画面](figures/actual_reset.png)
