import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/** 生成アプリの4軸絶対移動と保持を、ファイル全体を検査してから実行する。 */
final class ScanPlan {
  static final class Point {
    final double[] axes;
    final double feed, hold;

    Point(double[] axes, double feed, double hold) {
      this.axes = axes;
      this.feed = feed;
      this.hold = hold;
    }
  }

  final List<Integer> sourceLines = new ArrayList<>();
  final List<String> init = new ArrayList<>();
  final List<Point> points = new ArrayList<>();
  final double[] low = {-Double.MAX_VALUE, -Double.MAX_VALUE};
  final double[] high = {Double.MAX_VALUE, Double.MAX_VALUE};
  static final Pattern MOVE = Pattern.compile("G0?1 X(\\S+) Y(\\S+) Z(\\S+) A(\\S+) F(\\S+)");
  static final Pattern HOLD = Pattern.compile("G0?4 P(\\S+)");

  static double number(String value) {
    double n = Double.parseDouble(value);
    if (!Double.isFinite(n)) throw new IllegalArgumentException("有限の数値が必要です。");
    return n;
  }

  static ScanPlan read(Path file) throws IOException {
    return readText(Files.readString(file, StandardCharsets.UTF_8));
  }

  static ScanPlan readText(String source) throws IOException {
    ScanPlan p = new ScanPlan();
    List<String> lines = new ArrayList<>();
    boolean limits = false;
    int sourceLine = -1;
    for (String raw : source.split("\\R", -1)) {
      sourceLine++;
      String s = raw.trim();
      if (s.startsWith("; CAM_LIMITS ")) {
        String[] f = s.split("\\s+");
        if (f.length != 6 || limits) throw new IOException("CAM_LIMITS の形式が不正です。");
        for (int j = 0; j < 2; j++) {
          p.low[j] = number(f[2 + 2 * j]);
          p.high[j] = number(f[3 + 2 * j]);
          if (p.low[j] > p.high[j]) throw new IOException("回転軸の上下限が逆です。");
        }
        limits = true;
      }
      s = s.split(";", 2)[0].replaceAll("\\([^()]*\\)", "").trim();
      if (!s.isEmpty()) {
        lines.add(s.replaceAll("\\s+", " ").toUpperCase(Locale.ROOT));
        p.sourceLines.add(sourceLine);
      }
    }
    int start = Collections.lastIndexOfSubList(lines, Arrays.asList("G21", "G90", "G94"));
    if (start < 0 || start + 3 == lines.size() || (lines.size() - start - 3) % 2 != 0)
      throw new IOException("生成アプリの4軸G-Codeを指定してください。");
    for (int i = 0; i < start; i++)
      if (!Arrays.asList("G21", "G90", "G94", "G54", "G17", "G40", "G49", "G80")
          .contains(lines.get(i))) throw new IOException("未対応の初期化命令: " + lines.get(i));
    p.init.add("G54");
    p.init.addAll(lines.subList(0, start + 3));
    for (int i = start + 3; i < lines.size(); i += 2) {
      Matcher m = MOVE.matcher(lines.get(i)), h = HOLD.matcher(lines.get(i + 1));
      if (!m.matches() || !h.matches()) throw new IOException("移動・保持命令を読み取れません: " + lines.get(i));
      double[] a = new double[4];
      for (int j = 0; j < 4; j++) a[j] = number(m.group(j + 1));
      double f = number(m.group(5)), t = number(h.group(1));
      if (f <= 0 || t < 0 || Math.abs(a[2]) >= 90)
        throw new IOException("送り・保持時間またはIMUのピッチ観測範囲外です。");
      for (int j = 0; j < 2; j++)
        if (a[2 + j] < p.low[j] || a[2 + j] > p.high[j]) throw new IOException("回転可動範囲外です。");
      p.points.add(new Point(a, f, t));
    }
    return p;
  }

  /** 歯面を切り替えた量は次の同方向指令でも維持する。 */
  static final class Axis {
    final double play;
    int direction;
    double offset, last;

    Axis(double play) {
      this.play = play;
      last = Double.NaN;
    }

    double move(double logical) {
      int d = logical > last ? 1 : logical < last ? -1 : 0;
      if (d != 0) {
        if (direction != 0 && direction != d) offset += d * play;
        direction = d;
      }
      last = logical;
      return logical + offset;
    }
  }

  static double angleError(double target, double measured) {
    return Math.IEEEremainder(target - measured, 360);
  }
}
