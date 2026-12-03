import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** シリアル・動圧・計測日から較正ログの保存先を組み立てる。 */
record CalibrationLog(String serial, String pressure, String date) {
  static CalibrationLog create(String serial, String pressure, LocalDate date) {
    serial = serial.trim();
    if (!serial.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
        || serial.toUpperCase(Locale.ROOT).matches("CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]"))
      throw new IllegalArgumentException("シリアルは半角英数字・ハイフン・アンダースコアで入力してください。");
    pressure = pressure.trim();
    if (!pressure.matches("[0-9]{1,12}(\\.[0-9]{1,12})?"))
      throw new IllegalArgumentException("基準動圧は正の数値（Pa）で入力してください。");
    BigDecimal q = new BigDecimal(pressure);
    if (q.signum() <= 0)
      throw new IllegalArgumentException("基準動圧は0 Paより大きい値を入力してください。");
    return new CalibrationLog(
        serial, q.stripTrailingZeros().toPlainString(), date.format(DateTimeFormatter.BASIC_ISO_DATE));
  }

  Path path(Path projectData) {
    return projectData.resolve("logs").resolve(serial).resolve(date)
        .resolve(serial + "_" + pressure + "_" + date + ".csv");
  }
}
