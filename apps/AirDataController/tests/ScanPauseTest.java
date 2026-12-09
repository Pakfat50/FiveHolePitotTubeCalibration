import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

/** リミット前の未送信行と受理済みの行の両方で中止を確認する。 */
public class ScanPauseTest implements ScanRun.Link {
  final List<String> sent = new CopyOnWriteArrayList<>();
  final Queue<String> replies = new ConcurrentLinkedQueue<>();
  volatile boolean outside, blockedMove, tripAfterSend;

  public void write(String s) {
    sent.add(s);
    if (s.startsWith("G01") && tripAfterSend) outside = true;
    if (s.endsWith("\n")) replies.add("ok");
  }
  public void checkMeasuredLimits() throws IOException {
    if (outside) throw new ScanRun.SoftLimit("Z軸実測");
  }
  public void checkAxes(double[] a) throws IOException {
    if (blockedMove) throw new ScanRun.SoftLimit("X軸指令");
  }
  public String externalHold(long t) { return null; }
  public void checkResume(long t) {}
  public String readLine() { return replies.poll(); }
  public void clock() {}
  public void status(String s) {}
  public void progress(int n) {}
  public void target(double p, double r) {}

  void exercise(boolean afterSend) throws Exception {
    var data = new Telemetry();
    var run = new ScanRun(this, data, new ScanPlan(), 0, 0, .3, .1, 60, true);
    data.recording = true;
    data.scan.synced = true;
    data.scan.lastSample = System.nanoTime();
    run.pointId = 3;
    run.point = new ScanPlan.Point(new double[4], 60, 1);
    blockedMove = !afterSend;
    tripAfterSend = afterSend;
    try {
      run.move(60);
      throw new AssertionError("範囲外で走査が続行");
    } catch (ScanRun.SoftLimit expected) {
      if (!run.cancelled || run.faultMessage == null || !sent.contains("!"))
        throw new AssertionError("停止要求なし");
    }
    run.pause(false);
    if (sent.contains("~") || sent.stream().filter(s -> s.startsWith("G01")).count()
        != (afterSend ? 1 : 0)) throw new AssertionError(sent);

  }

  void checkSettledMoves() throws Exception {
    ScanPlan plan = new ScanPlan();
    plan.init.add("G54");
    plan.sourceLines.addAll(List.of(0, 1, 2, 3, 4, 5));
    for (int i = 0; i < 3; i++)
      plan.points.add(new ScanPlan.Point(new double[]{i, -i, 10+i, 20-i}, 60, 1));
    Telemetry data = new Telemetry();
    ScanRun run = new ScanRun(this, data, plan, 0, 0, .1, .1, 30, false) {
      boolean first = true;
      @Override void syncClock() { data.scan.lastSample = Long.MAX_VALUE; }
      @Override synchronized void check() {}
      @Override void waitReply(boolean idle) {}
      @Override double[] settled() {
        if (first) {
          first = false;
          return new double[]{9.4, 20.4};
        }
        // 第2点で未達を繰り返し、スキップ後に第1点の補正へ戻る。
        return new double[]{point.axes[2] - (pointId == 2 ? 1 : 0), point.axes[3]};
      }
      @Override HoldRetry hold() { return null; }
    };
    run.run();
    if (!sent.contains("G01 X1.000000 Y-1.000000 Z11.600000 A18.600000 F60.000000\n")
        || !sent.contains("G01 X2.000000 Y-2.000000 Z12.600000 A17.600000 F60.000000\n")
        || !run.skipped.keySet().equals(Set.of(2))) throw new AssertionError(sent);
  }

  public static void main(String[] args) throws Exception {
    new ScanPauseTest().checkSettledMoves();
    new ScanPauseTest().exercise(false);
    new ScanPauseTest().exercise(true);
    System.out.println("PASS XY指令超過・ZA実測超過で中止、旧走査の再開禁止");
  }
}
