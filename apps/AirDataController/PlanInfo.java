import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;

/** G-Codeに付属する表示用の走査条件。 */
record PlanInfo(String name, String aoaRange, String aosRange,
                String aoaPoints, String aosPoints, String hold) {
  static PlanInfo read(Stream<String> lines) {
    String[] fields = lines.map(String::trim)
        .filter(line -> line.startsWith("; AIRDATA_PLAN_V1 ")
            || line.startsWith("; AIRDATA_PLAN_V2 "))
        .findFirst().map(line -> line.split("\\s+")).orElse(null);
    if (fields == null) return null;

    boolean versionTwo = fields[1].equals("AIRDATA_PLAN_V2");
    if (fields.length != (versionTwo ? 10 : 9))
      throw new IllegalArgumentException("計画情報の形式が不正です。");
    String name = versionTwo ? URLDecoder.decode(fields[2], StandardCharsets.UTF_8) : fields[2];
    return new PlanInfo(name, fields[3] + " ～ " + fields[4] + "°",
        fields[6] + " ～ " + fields[7] + "°", fields[5] + "点", fields[8] + "点",
        versionTwo ? fields[9] + " s" : "");
  }

  String preview() {
    return "装置形態: " + name + "\nAoA: " + aoaRange + " / " + aoaPoints
        + "\nAoS: " + aosRange + " / " + aosPoints
        + (hold.isEmpty() ? "" : "\n保持時間: " + hold);
  }
}
