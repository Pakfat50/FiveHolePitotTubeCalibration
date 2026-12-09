import java.io.*;
import java.util.*;

/** 送信、完了同期、静定、有限回補正、保持を1較正点ずつ直列化する。 */
class ScanRun {
  interface Link {
    void write(String bytes);

    String readLine();

    void clock();

    void status(String message);

    void checkAxes(double[] axes) throws IOException;
    void checkMeasuredLimits() throws IOException;

    String externalHold(long resumeTime);
    void checkResume(long pausedAt) throws IOException;

    void progress(int done);

    default void sourceLine(int line, boolean complete) {}

    void target(double pitch, double roll);
  }

  static final class SoftLimit extends IOException {
    SoftLimit(String message) { super(message); }
  }

  static final int MAX_RETRIES = 10;
  final Map<Integer, String> skipped = new LinkedHashMap<>();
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
  volatile String faultMessage;
  volatile boolean limitStopped;
  volatile long resumeTime;
  private long pausedAt;
  private volatile long pausedDuration;
  private double[] pendingMove;
  double enter = .2, leave = .4;

  synchronized void pause(boolean value) {
    if (cancelled || paused == value) return;
    if (!value) {
      try {
        data.scan.healthy();
        link.checkMeasuredLimits();
        if (pendingMove != null) link.checkAxes(pendingMove);
        link.checkResume(pausedAt);
      } catch (SoftLimit limit) {
        stopAtLimit(limit);
        return;
      } catch (IOException ex) {
        link.status("一時停止中　" + ex.getMessage());
        return;
      }
    }
    link.write(value ? "!" : "~");
    setPaused(value);
  }

  private void setPaused(boolean value) {
    paused = value;
    resumeTime = System.nanoTime();
    if (value) pausedAt = resumeTime;
    else pausedDuration += resumeTime - pausedAt;
    if (point != null)
      data.scan.gate(resumeTime, window, enter, leave, tolerance, point.axes[2], point.axes[3]);
    data.scan.mark(fieldsOrEmpty());
    if (!value) link.status("自動走査を再開しました。");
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

  private void stopAtLimit(SoftLimit limit) {
    limitStopped = true;
    faultMessage = limit.getMessage();
    cancel();
  }

  synchronized void cancel() {
    if (cancelled) return;
    cancelled = true;
    notifyAll();
    data.scan.mark(ScanSamples.EMPTY);
    try {
      link.write("!");
    } catch (RuntimeException ex) {
      link.status("ホールド送信失敗　" + ex.getMessage());
    }
  }

  synchronized void send(String s) throws IOException {
    check();
    link.write(s);
  }

  synchronized void check() throws IOException {
    while (true) {
      if (cancelled || (recording && !data.recording))
        throw new IOException("運転または計測記録が停止しました。");
      data.scan.healthy();
      try {
        link.checkMeasuredLimits();
        if (pendingMove != null) link.checkAxes(pendingMove);
      } catch (SoftLimit limit) {
        stopAtLimit(limit);
        throw limit;
      }
      if (!paused) {
        String external = link.externalHold(resumeTime);
        if (external == null) return;
        setPaused(true);
        link.status("GRBL一時停止　" + external + "　状態を確認して▶で再開");
      }
      try {
        wait(50);
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        throw new IOException(ex);
      }
    }
  }

  void command(String line) throws Exception {
    check();
    send(line + "\n");
    waitReply(false);
  }

  void waitReply(boolean idle) throws Exception {
    check();
    long deadline = System.nanoTime() - pausedDuration + 120_000_000_000L;
    long poll = System.nanoTime();
    while (System.nanoTime() - pausedDuration < deadline) {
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
          || s.startsWith("<Alarm")) throw new IOException("GRBL: " + s);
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
    }
    String words = String.format(Locale.ROOT, "X%.6f Y%.6f Z%.6f A%.6f", a[0], a[1], a[2], a[3]);
    synchronized (this) {
      pendingMove = a;
      send("G01 " + words + String.format(Locale.ROOT, " F%.6f\n", feed));
      pendingMove = null;
      link.target(a[2], a[3]);
      lastAxes = words.replaceAll("[XYZA]", "").replace(' ', ',');
      data.scan.mark(fields(false));
    }
    waitReply(false);
    command("G4 P0.01");
  }

  double[] settled() throws Exception {
    long since = System.nanoTime() + 100_000_000L;
    while (System.nanoTime() - Math.max(since, resumeTime) < 10_000_000_000L) {
      check();
      double[] pose = data.scan.stable(Math.max(since, resumeTime), window, enter);
      if (pose != null) return pose;
      Thread.sleep(10);
    }
    return null;
  }

  record HoldRetry(String reason, double[] correction) {}

  /** 一時停止からの再開時は、連続10サンプルと保持時間を最初から確認する。 */
  HoldRetry hold() throws Exception {
    long since = System.nanoTime();
    data.scan.gate(since, window, enter, leave, tolerance, point.axes[2], point.axes[3]);
    long start = 0, qualification = 0;
    while (true) {
      check();
      synchronized (this) {
        if (cancelled) throw new IOException("中断");
        if (!paused) {
          synchronized (data.scan) {
            if (resumeTime > since) {
              since = resumeTime;
              start = 0;
            }
            long current = data.scan.qualified();
            if (start == 0 && current > since) {
              start = System.nanoTime();
              qualification = current;
              data.scan.mark(fields(true));
              link.status("較正点 " + pointId + "/" + plan.points.size() + "　静定保持");
            } else if (start != 0 && current != qualification) {
              data.scan.mark(fields(false));
              return new HoldRetry("保持中に静止・到達条件を逸脱", null);
            } else if (start == 0) {
              double[] correction = data.scan.earlyCorrection();
              if (correction != null) return new HoldRetry("静止位置が到達範囲外", correction);
              if (System.nanoTime() - since > 10_000_000_000L)
                return new HoldRetry("保持条件未成立", null);
            }
            if (start != 0 && (data.scan.lastSample - start) * 1e-9 >= point.hold) {
              data.scan.mark(fields(false));
              return null;
            }
          }
        }
      }
      Thread.sleep(10);
    }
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
    // 保持を完了した直近の点だけを次の点の補正基準にする。
    double[] settledTrim = new double[2];
    for (ScanPlan.Point p : plan.points) {
      System.arraycopy(settledTrim, 0, trim, 0, trim.length);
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
      int holdLine = plan.sourceLines.get(plan.init.size() + (pointId - 1) * 2);
      boolean moveNeeded = true;
      for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
        link.status("較正点 " + pointId + "/" + plan.points.size() + "　"
            + (attempt == 0 ? "移動" : "再試行 " + attempt + "/" + MAX_RETRIES));
        if (moveNeeded) {
          link.sourceLine(moveLine, false);
          move(attempt == 0 ? point.feed : correctionFeed);
        }
        moveNeeded = false;
        double[] pose = settled();
        String reason = "姿勢未静定";
        if (pose != null) {
          if (pointId == 1 && attempt == 0 && before != null) {
            for (int j = 0; j < 2; j++) {
              double delta = ScanPlan.angleError(pose[j], before[j]);
              if (Math.abs(delta) > tolerance
                  && (j == 0 || Math.abs(point.axes[3] - before[j]) < 180))
                axes[j].direction = delta > 0 ? 1 : -1;
            }
          }
          double[] e = {point.axes[2] - pose[0], ScanPlan.angleError(point.axes[3], pose[1])};
          for (int j = 0; j < 2; j++) {
            if (Math.abs(e[j]) > tolerance) {
              trim[j] += e[j];
              moveNeeded = true;
            }
          }
          if (moveNeeded) {
            reason = String.format(Locale.ROOT, "姿勢未達（Z偏差 %.3f°、A偏差 %.3f°）", e[0], e[1]);
          } else {
            link.sourceLine(moveLine, true);
            link.sourceLine(holdLine, false);
            HoldRetry retry = hold();
            if (retry == null) {
              System.arraycopy(trim, 0, settledTrim, 0, trim.length);
              break;
            }
            reason = retry.reason();
            if (retry.correction() != null) {
              for (int j = 0; j < trim.length; j++) trim[j] += retry.correction()[j];
              moveNeeded = true;
            }
          }
        }
        if (attempt == MAX_RETRIES) {
          skipped.put(pointId, reason);
          link.status("較正点 " + pointId + " をスキップ：" + reason);
        }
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
