import java.nio.file.*;

/** 静定ゲートと反転補償、未解釈命令の拒否を決定的な入力で検証する。 */
public class CoreTest {
  static void require(boolean value, String reason) {
    if (!value) throw new AssertionError(reason);
  }

  private static void checkPlanTimeline() {
    ScanPlan plan = new ScanPlan();
    var first = new double[] {0, 0, 0, 7};
    var second = new double[] {3, 4, 0, 7};
    plan.points.add(new ScanPlan.Point(first, 60, 2));
    plan.points.add(new ScanPlan.Point(second, 60, 1));
    var timeline = PlanPreview.samples(plan);
    require(timeline.get(0).time() == 0 && timeline.get(0).axes() == first, "第1点到達から表示");
    require(timeline.get(1).time() == 2 && timeline.get(1).point() == 1, "第1点の保持完了");
    require(timeline.get(2).time() == 3 && timeline.get(2).axes() == second, "点間移動は一律1秒");
    require(timeline.get(3).time() == 4 && timeline.get(3).point() == 2, "第2点の保持完了");
  }

  private static void checkEarlyCorrection() {
    ScanSamples samples = new ScanSamples();
    long base = 1_000_000_000L;
    samples.requestClock(base);
    samples.clock(0, base);
    samples.gate(base, 20_000_000L, .2, .4, .2, 0, -179.9);
    for (int i = 1; i <= 11; i++)
      samples.add(i * 10, .25, 179.95, base + i * 10_000_000L);
    require(samples.earlyCorrection() == null, "静止した範囲外9回では補正しない");
    samples.add(120, .25, 179.95, base + 120_000_000L);
    double[] correction = samples.earlyCorrection();
    require(correction != null && correction[0] == -.25 && correction[1] == 0,
        "同方向10回で該当軸だけを補正し、ロールの折り返しを扱う");
    samples.add(200, .25, 179.95, base + 200_000_000L);
    require(samples.earlyCorrection() == null, "欠測で連続回数を破棄");
  }

  public static void main(String[] args) throws Exception {
    require(Device.supportsAxes(4, ""), "従来の4軸");
    require(Device.supportsAxes(5, "[AXS:5:XYZAB]"), "先頭4軸XYZA");
    require(!Device.supportsAxes(5, ""), "追加軸は軸順の宣言が必須");
    require(!Device.supportsAxes(4, "[AXS:5:XYZAB]"), "報告軸数不一致");
    require(!Device.supportsAxes(5, "[AXS:5:XYZBA]"), "A座標の取り違えを拒否");
    Telemetry imu = new Telemetry();
    String format = "1\t1\t1\t0\t0\t0\t0\t0\t%d\t0\t0\t0\t0\t0\t0\t0\t0\t%d\n";
    byte[] rowA = String.format(java.util.Locale.ROOT, format, 179, 10).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    imu.accept(rowA, rowA.length);
    require(imu.limitPose(540)[1] == 539, "IMU巻き位置の初期化");
    rowA = String.format(java.util.Locale.ROOT, format, -179, 20).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    imu.accept(rowA, rowA.length);
    require(imu.limitPose(950)[1] == 541, "補正指令の累積と独立した実測角");
    String plan90 = "; CAM_LIMITS -45 45 -90 90\nG21\nG90\nG94\nG01 X0 Y0 Z0 A90 F1000\nG04 P3\n";
    ScanPlan.readText(plan90);
    try {
      ScanPlan.readText(plan90.replace("A90 F", "A90.01 F"));
      throw new AssertionError("読込時に計画範囲外を検出");
    } catch (java.io.IOException expected) {
      require(expected.getMessage().contains("回転可動範囲外"), "計画の上限で拒否");
    }
    for (double roll : new double[]{-185, -90.01, 90.010002, 185})
      AirDataController.checkDeviceAxis(3, roll, -185, 185);
    for (double roll : new double[]{-185.01, 185.01}) {
      try {
        AirDataController.checkDeviceAxis(3, roll, -185, 185);
        throw new AssertionError("装置範囲外を検出");
      } catch (ScanRun.SoftLimit expected) {
        require(expected.getMessage().contains("A軸"), "超過した軸を表示");
      }
    }
    checkPlanTimeline();
    checkEarlyCorrection();
    String[] feeds = {"120", "80", "30", "未入力"};
    require(AirDataController.workZeroFeed(new double[]{-3, 4, 0, 0}, feeds) == 80,
        "同時復帰では移動軸の最小の手動送りを使用");
    require(AirDataController.workZeroFeed(new double[]{0, 0, -5, 0}, feeds) == 30,
        "単軸復帰はその軸の手動送りを使用");
    require(AirDataController.workZeroFeed(new double[4], feeds) == 0, "全軸原点では移動不要");
    try {
      AirDataController.workZeroFeed(new double[]{0, 0, 0, 1}, feeds);
      throw new AssertionError("移動軸の無効な送りを拒否");
    } catch (java.io.IOException expected) {
      require(expected.getMessage().startsWith("A軸"), "入力を修正する軸を通知");
    }
    ScanPlan.Axis axis = new ScanPlan.Axis(.5);
    require(axis.move(10) == 10, "初回");
    axis.direction = 1;
    require(axis.move(11) == 11, "同方向");
    require(axis.move(10) == 9.5, "反転補償");
    require(axis.move(9) == 8.5, "歯面オフセット維持");
    ScanSamples samples = new ScanSamples();
    long start = System.nanoTime();
    samples.requestClock(start);
    samples.clock(0, start + 2_000_000);
    samples.gate(start, 20_000_000, .2, .4, .3, 0, 0);
    // 窓成立は3回目。以後9回成立しても保持を開始しない。
    for (int i = 1; i <= 11; i++) samples.add(i * 10, 0, 0, start + i * 10_000_000L + 2_000_000);
    require(samples.qualified() == 0, "9回ではOFF");
    samples.add(120, 0, 0, start + 122_000_000);
    require(samples.qualified() != 0, "10回でON");
    samples.add(130, .3, 0, start + 132_000_000);
    require(samples.qualified() != 0, "ヒステリシス中間帯を維持");
    samples.add(140, .4, 0, start + 142_000_000);
    require(samples.qualified() == 0, "解除閾値でOFF");
    samples.mark("1,1,0,0,0,0,0,0");
    String row = samples.add(200, 0, 0, start + 202_000_000);
    require(row.equals(ScanSamples.EMPTY), "欠測時は保持ログをOFF");
    Path path = Files.createTempFile("unsafe-", ".nc");
    Files.writeString(path, "G91\nG21\nG90\nG94\nG01 X0 Y0 Z0 A0 F60\nG04 P1\n");
    try {
      ScanPlan.read(path);
      throw new AssertionError("未知の座標効果を拒否");
    } catch (java.io.IOException expected) {
    }
    Files.delete(path);
    System.out.println("PASS 反転補償、連続10回、ヒステリシス、欠測保持解除、計画拒否、指令軌跡");
  }
}
