# 較正装置のデータ

| 種類 | リポジトリ内の保存先 |
| --- | --- |
| Gコード | `data/gcode/` |
| 較正用の計測ログ | `data/logs/<シリアル>/<YYYYMMDD>/` |
| 保存先を指定する計測ログ（Controller、AirDataMonitor） | 初期表示は `data/logs/` |
| 較正係数CSVと静定点CSV | `data/coefficients/<シリアル>/` |
| 装置構成CSV | [apps/gcode_generator/device-settings/](../apps/gcode_generator/device-settings/) |
| 較正用Cコード | `apps/AirDataCalibration/output/C/` |

生成・保存したファイルはGitで追加・コミットできます。アプリはファイルの保存までを行います。

旧版で保存したデータを引き継ぐ場合は、Windowsの `%USERPROFILE%\.fivehole-calibration\` 内にある `gcode`、`logs`、`coefficients` の内容を、上の対応するフォルダへコピーしてください。計測ログの `.run.properties` や係数CSVの `_points.csv` がある場合は、元のCSVと一緒にコピーしてください。コピーしたGコードはControllerの「G-Codeを開く」で選べます。
