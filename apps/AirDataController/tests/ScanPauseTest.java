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

  public static void main(String[] args) throws Exception {
    new ScanPauseTest().exercise(false);
    new ScanPauseTest().exercise(true);
    System.out.println("PASS XY指令超過・ZA実測超過で中止、旧走査の再開禁止");
  }
}
