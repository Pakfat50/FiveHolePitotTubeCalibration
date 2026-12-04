import java.io.*;
import java.util.*;

/** 送信、完了同期、静定、有限回補正、保持を1較正点ずつ直列化する。 */
final class ScanRun {
  interface Link {
    void write(String bytes);

    String readLine();

    void clock();

    void status(String message);

    void checkAxes(double[] axes) throws IOException;

    void progress(int done);

    default void sourceLine(int line, boolean complete) {}

    void target(double pitch, double roll);
  }

  final Link link;
  final Telemetry data;
  final ScanPlan plan;
  final ScanPlan.Axis[] axes;
  final double tolerance;
  final long window;
  final double correctionFeed;
  final boolean recording;
  final double[] trim = new double[2];
  volatile boolean cancelled, paused;
  volatile long resumeTime;
  double enter = .2, leave = .4;

  synchronized void pause(boolean value) {
    if (cancelled) return;
    paused = value;
    resumeTime = System.nanoTime();
    if (point != null)
      data.scan.gate(resumeTime, window, enter, leave, tolerance, point.axes[2], point.axes[3]);
    data.scan.mark(fieldsOrEmpty());
    link.write(value ? "!" : "~");
    notifyAll();
  }

  String fieldsOrEmpty() {
    return point == null ? ScanSamples.EMPTY : fields(false);
  }

  String lastAxes = ",,,";
  int pointId;
  ScanPlan.Point point;

  ScanRun(
      Link link,
      Telemetry data,
      ScanPlan plan,
      double zPlay,
      double aPlay,
      double tol,
      double seconds,
      double correctionFeed,
      boolean recording) {
    this.link = link;
    this.data = data;
    this.plan = plan;
    tolerance = tol;
    this.correctionFeed = correctionFeed;
    this.recording = recording;
    window = (long) (seconds * 1e9);
    axes = new ScanPlan.Axis[] {new ScanPlan.Axis(zPlay), new ScanPlan.Axis(aPlay)};
  }

  synchronized void cancel() {
    cancelled = true;
    data.scan.mark(ScanSamples.EMPTY);
    try {
      link.write("!");
    } catch (RuntimeException ex) {
      link.status("ホールド送信失敗　" + ex.getMessage());
    }
  }

  synchronized void send(String s) throws IOException {
    if (cancelled) throw new IOException("運転を中断しました。");
    link.write(s);
  }

  void check() throws IOException {
    if (cancelled || (recording && !data.recording)) throw new IOException("運転または計測記録が停止しました。");
    data.scan.healthy();
    while (paused && !cancelled) {
      try {
        Thread.sleep(10);
      } catch (InterruptedException ex) {
        throw new IOException(ex);
      }
      data.scan.healthy();
    }
    if (cancelled) throw new IOException("中断");
  }

  void command(String line) throws Exception {
    check();
    send(line + "\n");
    waitReply(false);
  }

  void waitReply(boolean idle) throws Exception {
    check();
    long deadline = System.nanoTime() + 120_000_000_000L;
    long poll = System.nanoTime();
    while (System.nanoTime() < deadline) {
      check();
      String s = link.readLine();
      if (s == null) {
        if (idle && System.nanoTime() - poll > 250_000_000L) {
          send("?");
          poll = System.nanoTime();
        }
        Thread.sleep(3);
        continue;
      }
      s = s.trim();
      if (idle
          && s.startsWith("<Alarm")
          && (plan.init.get(0).equals("$H") || plan.init.get(0).equals("$X"))) return;
      if (s.startsWith("error")
          || s.startsWith("ALARM")
          || s.startsWith("Grbl")
          || s.startsWith("<Alarm")
          || (s.startsWith("<Hold") && resumeTime == 0)
          || s.startsWith("<Door")) throw new IOException("GRBL: " + s);
      if (idle ? s.startsWith("<Idle") : s.equals("ok")) return;
    }
    throw new IOException("GRBL応答タイムアウト");
  }

  void syncClock() throws Exception {
    long start = System.nanoTime();
    data.scan.requestClock(start);
    link.clock();
    while (System.nanoTime() - start < 1_000_000_000L) {
      if (cancelled) throw new IOException("中断");
      synchronized (data.scan) {
        if (data.scan.requested == 0 && data.scan.synced && data.scan.lastSample >= start) return;
      }
      Thread.sleep(3);
    }
    throw new IOException("計測時計を同期できません。AirDataLoggerの更新とCOM接続を確認してください。");
  }

  String fields(boolean settle) {
    return pointId
        + ","
        + (settle ? "1" : "0")
        + ","
        + point.axes[2]
        + ","
        + point.axes[3]
        + ","
        + lastAxes;
  }

  void move(double feed) throws Exception {
    double[] a = point.axes.clone();
    for (int j = 0; j < 2; j++) {
      a[2 + j] = axes[j].move(a[2 + j] + trim[j]);
      if (a[2 + j] < plan.low[j] || a[2 + j] > plan.high[j])
        throw new IOException("補正後の回転指令が可動範囲を超えます。");
    }
    link.checkAxes(a);
    String words = String.format(Locale.ROOT, "X%.6f Y%.6f Z%.6f A%.6f", a[0], a[1], a[2], a[3]);
    check();
    synchronized (this) {
      send("G01 " + words + String.format(Locale.ROOT, " F%.6f\n", feed));
      link.target(a[2], a[3]);
      lastAxes = words.replaceAll("[XYZA]", "").replace(' ', ',');
      data.scan.mark(fields(false));
    }
    waitReply(false);
    command("G4 P0.01");
  }

  double[] settled() throws Exception {
    long since = System.nanoTime() + 100_000_000L;
    while (System.nanoTime() - since < 10_000_000_000L) {
      check();
      double[] pose = data.scan.stable(Math.max(since, resumeTime), window, enter);
      if (pose != null) return pose;
      Thread.sleep(10);
    }
    throw new IOException("姿勢が静定しません。");
  }

  void run() throws Exception {
    syncClock();
    send("?");
    waitReply(true);
    for (int i = 0; i < plan.init.size(); i++) {
      int line = i == 0 ? -1 : plan.sourceLines.get(i - 1);
      if (line >= 0) link.sourceLine(line, false);
      command(plan.init.get(i));
      if (line >= 0) link.sourceLine(line, true);
    }
    command("G4 P0.01");
    for (ScanPlan.Point p : plan.points) {
      Arrays.fill(trim, 0);
      point = p;
      pointId++;
      syncClock();
      data.scan.mark(fields(false));
      double[] before = null;
      synchronized (data.scan) {
        ScanSamples.Sample sample = data.scan.recent.peekLast();
        if (sample != null) before = new double[] {sample.pitch, sample.roll};
      }
      int moveLine = plan.sourceLines.get(plan.init.size() - 1 + (pointId - 1) * 2);
      link.sourceLine(moveLine, false);
      for (int attempt = 0; ; attempt++) {
        link.status(
            "較正点 "
                + pointId
                + "/"
                + plan.points.size()
                + "　"
                + (attempt == 0 ? "移動" : "補正 " + attempt));
        move(attempt == 0 ? point.feed : correctionFeed);
        double[] pose = settled();
        if (pointId == 1 && attempt == 0 && before != null) {
          for (int j = 0; j < 2; j++) {
            double delta = ScanPlan.angleError(pose[j], before[j]);
            // ロールの多回転変位はBNOだけでは識別できないため方向未確定とする。
            if (Math.abs(delta) > tolerance
                && (j == 0 || Math.abs(point.axes[3] - before[j]) < 180))
              axes[j].direction = delta > 0 ? 1 : -1;
          }
        }
        double[] e = {point.axes[2] - pose[0], ScanPlan.angleError(point.axes[3], pose[1])};
        if (Math.abs(e[0]) <= tolerance && Math.abs(e[1]) <= tolerance) break;
        if (attempt == 2) throw new IOException("較正点 " + pointId + " は補正2回で未達です。");
        for (int j = 0; j < 2; j++) if (Math.abs(e[j]) > tolerance) trim[j] += e[j];
      }
      link.sourceLine(moveLine, true);
      int holdLine = plan.sourceLines.get(plan.init.size() + (pointId - 1) * 2);
      link.sourceLine(holdLine, false);
      long since = System.nanoTime();
      data.scan.gate(since, window, enter, leave, tolerance, p.axes[2], p.axes[3]);
      while (data.scan.qualified() == 0) {
        check();
        if (System.nanoTime() - Math.max(since, resumeTime) > 10_000_000_000L)
          throw new IOException("保持条件未成立");
        Thread.sleep(3);
      }
      synchronized (this) {
        check();
        data.scan.mark(fields(true));
      }
      link.status("較正点 " + pointId + "/" + plan.points.size() + "　静定保持");
      long start = System.nanoTime();
      while (true) {
        check();
        synchronized (data.scan) {
          if (resumeTime >= start) {
            if (data.scan.qualified() <= resumeTime) continue;
            start = System.nanoTime();
            data.scan.mark(fields(true));
          }
          if (data.scan.qualified() == 0) throw new IOException("保持条件逸脱");
          if ((data.scan.lastSample - start) * 1e-9 >= point.hold) break;
        }
        Thread.sleep(10);
      }
      data.scan.mark(fields(false));
      link.sourceLine(holdLine, true);
      link.progress(pointId);
    }
    // 最終保持窓の末尾まで、RP時計上で計測が追いついてからログを閉じる。
    long end = System.nanoTime();
    while (true) {
      check();
      synchronized (data.scan) {
        if (data.scan.lastSample >= end) break;
      }
      Thread.sleep(5);
    }
  }
}
