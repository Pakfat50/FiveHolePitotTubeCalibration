import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

/** リミット前の未送信行と受理済みの行の両方で停止・再開を確認する。 */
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
    var executor = Executors.newSingleThreadExecutor();
    try {
      var work = executor.submit(() -> { run.move(60); return null; });
      long end = System.nanoTime() + 2_000_000_000L;
      while (!run.paused && System.nanoTime() < end) Thread.sleep(1);
      if (!run.paused || !sent.contains("!")) throw new AssertionError(sent);
      run.pause(false);
      if (!run.paused || sent.contains("~")) throw new AssertionError("逸脱中に再開");
      blockedMove = outside = false;
      Thread.sleep(20);
      if (!run.paused || work.isDone()) throw new AssertionError("自動再開");
      run.pause(false);
      work.get(2, TimeUnit.SECONDS);
      if (sent.stream().filter(s -> s.startsWith("G01")).count() != 1
          || !sent.contains("~") || run.pointId != 3 || !data.recording) throw new AssertionError(sent);
    } finally { run.cancel(); executor.shutdownNow(); }
  }

  public static void main(String[] args) throws Exception {
    new ScanPauseTest().exercise(false);
    new ScanPauseTest().exercise(true);
    System.out.println("PASS 未送信行・送信済み行のリミット一時停止、再生時の再検査、重複送信防止");
  }
}
