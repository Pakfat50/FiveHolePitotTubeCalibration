import java.util.*;

/** 計測時計をPCの単調時計に対応付け、USB一括受信でも各行を取得時刻で分類する。 */
final class ScanSamples {
  static final String HEADER =
      ",point_id,settle_cmd,target_pitch_deg,target_roll_deg,grbl_cmd_x_mm,grbl_cmd_y_mm,grbl_cmd_z_deg,grbl_cmd_a_deg";
  static final String EMPTY = ",0,,,,,,";

  static final class Event {
    final long time;
    final String fields;

    Event(long time, String fields) {
      this.time = time;
      this.fields = fields;
    }
  }

  static final class Sample {
    final long time;
    final double pitch, roll;

    Sample(long t, double p, double r) {
      time = t;
      pitch = p;
      roll = r;
    }
  }

  final Deque<Event> events = new ArrayDeque<>();
  final Deque<Sample> recent = new ArrayDeque<>();
  long lastTick = -1, clockTick, clockTime, requested, lastSample;
  boolean synced;
  long uncertainty, lastEvent;
  private long gateStart, gateWidth;
  private double enter, leave, error, targetZ, targetA;
  private boolean still;
  private int matches;
  private long qualified;
  private static final int REQUIRED_SAMPLES = 10;
  private final int[] outsideCount = new int[2];
  private final double[] outsideError = new double[2];

  // 符号付きの連続回数。閾値内・反対側・静止解除でそれまでの回数を破棄する。
  private void trackOutside(int axis, double deviation) {
    int direction = Math.abs(deviation) > error ? (int) Math.signum(deviation) : 0;
    int count = outsideCount[axis];
    outsideCount[axis] = direction == 0 ? 0
        : direction * Math.min(REQUIRED_SAMPLES, Math.max(0, direction * count) + 1);
    outsideError[axis] = deviation;
  }

  synchronized double[] earlyCorrection() {
    boolean pitch = Math.abs(outsideCount[0]) == REQUIRED_SAMPLES;
    boolean roll = Math.abs(outsideCount[1]) == REQUIRED_SAMPLES;
    if (!pitch && !roll) return null;
    return new double[]{pitch ? outsideError[0] : 0, roll ? outsideError[1] : 0};
  }

  synchronized void gate(
      long start, long width, double on, double off, double tol, double z, double a) {
    Arrays.fill(outsideCount, 0);
    gateStart = start;
    gateWidth = width;
    enter = on;
    leave = off;
    error = tol;
    targetZ = z;
    targetA = a;
    still = false;
    matches = 0;
    qualified = 0;
  }

  synchronized long qualified() {
    return qualified;
  }

  String currentFields = EMPTY;

  synchronized void reset() {
    lastTick = -1;
    requested = 0;
    synced = false;
    recent.clear();
    events.clear();
    currentFields = EMPTY;
  }

  synchronized void requestClock(long now) {
    requested = now;
    recent.clear();
  }

  synchronized void clock(long tick, long now) {
    if (requested == 0 || now - requested > 100_000_000L) return;
    // RTTの往路・復路の非対称性は最大で往復時間の半分。PCとRPの絶対時刻は不要。
    clockTime = requested + (now - requested) / 2;
    uncertainty = (now - requested) / 2 + 1_000_000L;
    clockTick = tick;
    synced = true;
    requested = 0;
  }

  synchronized void mark(String fields) {
    events.addLast(new Event(System.nanoTime(), fields));
  }

  synchronized String add(long tick, double pitch, double roll, long now) {
    if (lastTick >= 0 && ((tick - lastTick) & 0xffffffffL) > 1000) {
      synced = false;
      recent.clear();
    }
    lastTick = tick;
    if (!synced) return EMPTY;
    long dt = (tick - clockTick) & 0xffffffffL;
    long time = clockTime + dt * 1_000_000L;
    // 順序通りのUSBストリーム。未来への外挿や古いサンプルで補正しない。
    if (time > now + 100_000_000L || now - time > 1_000_000_000L) {
      synced = false;
      return EMPTY;
    }
    boolean gap = time <= lastSample || time - lastSample > 50_000_000L;
    if (gap) {
      Arrays.fill(outsideCount, 0);
      recent.clear();
      still = false;
      matches = 0;
      qualified = 0;
    }
    lastSample = time;
    recent.addLast(new Sample(time, pitch, roll));
    while (recent.size() > 512) recent.removeFirst();

    while (!events.isEmpty() && events.peekFirst().time <= time) {
      Event event = events.removeFirst();
      lastEvent = event.time;
      currentFields = event.fields;
    }
    boolean ambiguous =
        time - lastEvent <= uncertainty
            || (!events.isEmpty() && events.peekFirst().time - time <= uncertainty);
    if (gateStart > 0 && time >= gateStart) {
      double[] pose = stable(gateStart, gateWidth, still ? Math.nextDown(leave) : enter);
      still = pose != null;
      double pitchError = still ? targetZ - pose[0] : 0;
      double rollError = still ? ScanPlan.angleError(targetA, pose[1]) : 0;
      trackOutside(0, ambiguous ? 0 : pitchError);
      trackOutside(1, ambiguous ? 0 : rollError);
      // 保持ONを記録するイベント自体で、すでに成立した静止判定を解除しない。
      // 境界時刻のサンプルは下の戻り値で引き続きログ採用から除外する。
      if ((!ambiguous || qualified != 0)
          && still
          && Math.abs(pitchError) <= error
          && Math.abs(rollError) <= error) {
        if (++matches == REQUIRED_SAMPLES) qualified = time;
      } else {
        matches = 0;
        qualified = 0;
      }
    }
    return ambiguous
            || (currentFields.split(",", -1).length > 1
                && currentFields.split(",", -1)[1].equals("1")
                && qualified == 0)
        ? EMPTY
        : currentFields;
  }

  synchronized void healthy() throws java.io.IOException {
    if (!synced || System.nanoTime() - lastSample > 500_000_000L)
      throw new java.io.IOException("計測時計またはRP2040の受信が途切れました。");
  }

  /** 指定時刻後の連続窓。ロールは窓内で展開してから幅と平均を評価する。 */
  synchronized double[] stable(long since, long width, double tolerance) {
    if (recent.isEmpty()) return null;
    long end = recent.getLast().time;
    double pmin = Double.POSITIVE_INFINITY,
        rmin = pmin,
        pmax = -pmin,
        rmax = -pmin,
        ps = 0,
        rs = 0,
        r0 = 0;
    long first = 0, prev = 0;
    int n = 0;
    for (Sample s : recent) {
      if (s.time < since || s.time < end - width - 20_000_000L) continue;
      if (n == 0) {
        first = s.time;
        r0 = s.roll;
      } else if (s.time <= prev || s.time - prev > 50_000_000L) return null;
      prev = s.time;
      double r = r0 + ScanPlan.angleError(s.roll, r0);
      ps += s.pitch;
      rs += r;
      n++;
      pmin = Math.min(pmin, s.pitch);
      pmax = Math.max(pmax, s.pitch);
      rmin = Math.min(rmin, r);
      rmax = Math.max(rmax, r);
    }
    if (n < 2 || end - first < width || !(pmax - pmin <= tolerance && rmax - rmin <= tolerance))
      return null;
    return new double[] {ps / n, rs / n};
  }
}
