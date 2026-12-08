import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Arrays;
import java.util.Properties;

/** 受信行を復元し、全サンプルをCSVに記録する。表示履歴だけをリングに保持する。 */
public class Telemetry {
  public static final String HEADER =
      "dp_total_Pa,dp_aoa_Pa,dp_aos_Pa,temp_total_C,temp_aoa_C,temp_aos_C,yaw_deg,pitch_deg,roll_deg,acc_x_m_s2,acc_y_m_s2,acc_z_m_s2,gyro_x_rad_s,gyro_y_rad_s,gyro_z_rad_s,bmp_temp_C,bmp_pressure_hPa,timestamp_ms";
  public static final int HISTORY_SECONDS = 600;
  private static final int SIZE = (HISTORY_SECONDS + 1) * 100;
  private final long[] times = new long[SIZE];
  private final float[][] pressure = new float[3][SIZE];
  private final float[][] displayPressure = new float[3][SIZE];
  private double filterGain = 1.0;
  private final StringBuilder line = new StringBuilder();
  private boolean oversized;
  private int next, count;
  private long poseAt;
  private double continuousRoll;
  private boolean rollAnchored;
  private long timestamp = -1, elapsed, lastFlush;
  private float[] latest = new float[17];
  private BufferedWriter writer;
  public volatile Path pending;
  public volatile long received, invalid, written;
  public volatile boolean recording;
  public volatile String error = "";

  final ScanSamples scan = new ScanSamples();
  private boolean scanLog;

  public Telemetry() {
    Arrays.fill(latest, Float.NaN);
  }

  public synchronized void resetStream() {
    scan.reset();
    line.setLength(0);
    oversized = false;
    timestamp = -1;
    poseAt = 0;
    rollAnchored = false;
    next = count = 0;
    elapsed = received = invalid = 0;
    Arrays.fill(latest, Float.NaN);
  }

  public synchronized void accept(byte[] bytes, int length) {
    for (int i = 0; i < length; i++) {
      int c = bytes[i] & 255;
      if (c == 10) {
        if (oversized) invalid++;
        else if (line.length() > 0) acceptLine(line.toString());
        oversized = false;
        line.setLength(0);
      } else if (c != 13 && !oversized) {
        if (line.length() == 4096) oversized = true;
        else line.append((char) c);
      }
    }
  }

  private void acceptLine(String row) {
    if (row.startsWith("#CLOCK ")) {
      try {
        scan.clock(Long.parseLong(row.substring(7)), System.nanoTime());
      } catch (NumberFormatException ex) {
        invalid++;
      }
      return;
    }
    String[] fields = row.split("\\t", -1);
    if (fields.length != 18) {
      invalid++;
      return;
    }
    long tick;
    float[] values = new float[17];
    try {
      // 一部の出力関数は整数時刻にも .00 を付ける。CSVでは元表記を保持する。
      tick = new java.math.BigDecimal(fields[17].trim()).longValueExact();
      if (tick < 0 || tick > 0xffffffffL) throw new NumberFormatException();
    } catch (ArithmeticException | NumberFormatException ex) {
      invalid++;
      return;
    }
    for (int i = 0; i < values.length; i++) {
      try {
        values[i] = Float.parseFloat(fields[i].trim());
      } catch (NumberFormatException ex) {
        values[i] = Float.NaN;
      }
    }
    if (timestamp >= 0) {
      long delta = (tick - timestamp) & 0xffffffffL;
      if (delta > HISTORY_SECONDS * 1000L) count = 0; // 再起動、または表示窓を超える中断
      elapsed += delta;
    }
    long now = System.nanoTime();
    if (!Float.isFinite(values[7]) || !Float.isFinite(values[8])) {
      poseAt = 0;
      rollAnchored = false;
    } else if (tick != timestamp) {
      if (poseAt == 0 || now - poseAt > 500_000_000L || ((tick - timestamp) & 0xffffffffL) > 500) {
        rollAnchored = false;
        continuousRoll = values[8];
      } else {
        continuousRoll += ScanPlan.angleError(values[8], continuousRoll);
      }
      poseAt = now;
    }
    timestamp = tick;
    latest = values;
    times[next] = elapsed;
    for (int i = 0; i < 3; i++) pressure[i][next] = values[i];
    filterSample(next, count > 0);
    next = (next + 1) % SIZE;
    count = Math.min(count + 1, SIZE);
    received++;
    String state = scan.add(tick, values[7], values[8], System.nanoTime());
    if (recording) {
      try {
        for (int i = 0; i < fields.length; i++) {
          if (i > 0) writer.write(',');
          String f = fields[i];
          if (f.indexOf(',') >= 0 || f.indexOf('"') >= 0)
            writer.write("\"" + f.replace("\"", "\"\"") + "\"");
          else writer.write(f);
        }
        if (scanLog) writer.write("," + state);
        writer.write("\r\n");
        written++;
        if (System.nanoTime() - lastFlush >= 1000000000L) {
          writer.flush();
          lastFlush = System.nanoTime();
        }
      } catch (IOException ex) {
        error = "記録エラー: " + ex.getMessage();
        stop();
      }
    }
  }

  synchronized double[] limitPose(double workRoll) throws IOException {
    if (poseAt == 0 || System.nanoTime() - poseAt > 500_000_000L)
      throw new IOException("ソフトリミット判定用のIMU姿勢を受信できません。");
    if (!rollAnchored) {
      continuousRoll += 360 * Math.rint((workRoll - continuousRoll) / 360);
      rollAnchored = true;
    }
    return new double[] {latest[7], continuousRoll};
  }

  synchronized void resetRollAnchor() {
    rollAnchored = false;
  }

  /** 生の履歴は保持し、係数変更時には表示履歴だけを古い順に再計算する。 */
  public synchronized void setFilterGain(double gain) {
    if (!(gain > 0 && gain <= 1)) throw new IllegalArgumentException("係数は0より大きく1以下です。");
    if (gain == filterGain) return;
    filterGain = gain;
    int slot = (next - count + SIZE) % SIZE;
    for (int i = 0; i < count; i++) {
      filterSample(slot, i > 0);
      slot = (slot + 1) % SIZE;
    }
  }

  public synchronized double getFilterGain() {
    return filterGain;
  }

  private void filterSample(int slot, boolean hasPrevious) {
    int previous = (slot + SIZE - 1) % SIZE;
    boolean continuous = hasPrevious && times[slot] - times[previous] <= 50;
    for (int k = 0; k < 3; k++) {
      float raw = pressure[k][slot], prior = displayPressure[k][previous];
      displayPressure[k][slot] =
          continuous && filterGain < 1 && Float.isFinite(raw) && Float.isFinite(prior)
              ? (float) (prior + filterGain * ((double) raw - prior))
              : raw;
    }
  }

  public void start() throws IOException {
    start(false);
  }

  public synchronized void start(boolean scanLog) throws IOException {
    if (pending != null) throw new IOException("先に現在のログを保存または破棄してください。");
    this.scanLog = scanLog;
    Path directory = Paths.get(System.getProperty("user.home"), ".fivehole-calibration", "unsaved");
    Files.createDirectories(directory);
    Path path = Files.createTempFile(directory, "airdata-", ".csv");
    try {
      writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8);
      writer.write(HEADER + (scanLog ? ScanSamples.HEADER : "") + "\r\n");
      writer.flush();
    } catch (IOException ex) {
      if (writer != null) writer.close();
      Files.deleteIfExists(path);
      throw ex;
    }
    written = 0;
    error = "";
    lastFlush = System.nanoTime();
    pending = path;
    recording = true;
  }

  /** 試験前の計測も保持したまま、試験指令列を追加する。 */
  public synchronized void prepareScanLog() throws IOException {
    if (!recording) throw new IOException("計測記録が停止しました。");
    if (scanLog) return;
    writer.flush();
    Path previous = pending;
    Path expanded = Files.createTempFile(previous.getParent(), "airdata-", ".csv");
    BufferedWriter nextWriter = null;
    try {
      nextWriter = Files.newBufferedWriter(expanded, StandardCharsets.UTF_8);
      nextWriter.write(HEADER + ScanSamples.HEADER + "\r\n");
      try (BufferedReader reader = Files.newBufferedReader(previous, StandardCharsets.UTF_8)) {
        reader.readLine();
        String row;
        while ((row = reader.readLine()) != null) {
          nextWriter.write(row + "," + ScanSamples.EMPTY + "\r\n");
        }
      }
      nextWriter.flush();
    } catch (IOException ex) {
      if (nextWriter != null) nextWriter.close();
      Files.deleteIfExists(expanded);
      throw ex;
    }
    BufferedWriter previousWriter = writer;
    writer = nextWriter;
    pending = expanded;
    scanLog = true;
    try {
      previousWriter.close();
      Files.delete(previous);
    } catch (IOException ex) {
      previous.toFile().deleteOnExit();
    }
  }

  public synchronized void stop() {
    recording = false;
    if (writer == null) return;
    try {
      writer.close();
    } catch (IOException ex) {
      error = "記録エラー: " + ex.getMessage();
    }
    writer = null;
  }

  /** 計測停止後に、現在の一時CSVと付随する走査情報だけを削除する。 */
  public synchronized void discard() throws IOException {
    if (recording || pending == null) throw new IOException("停止済みの未保存ログが必要です。");
    Files.deleteIfExists(pending);
    Files.deleteIfExists(Paths.get(pending + ".run.properties"));
    pending = null;
    written = 0;
  }

  /** 一時コピーが完成してから置換し、キャンセル・保存失敗時は元ログを保持する。 */
  public void save(Path target) throws IOException {
    save(target, true, new Properties());
  }

  public void saveNew(Path target) throws IOException {
    save(target, false, new Properties());
  }

  public void saveNew(Path target, Properties metadata) throws IOException {
    save(target, false, metadata);
  }

  private void save(Path target, boolean replace, Properties metadata) throws IOException {
    Path source;
    synchronized (this) {
      if (recording || pending == null) throw new IOException("記録を停止してください。");
      source = pending;
    }
    target = target.toAbsolutePath();
    if (source.equals(target.normalize())
        || (Files.exists(target) && Files.isSameFile(source, target)))
      throw new IOException("一時ログとは別の保存先を選んでください。");
    Path stage = Files.createTempFile(target.getParent(), ".airdata-", ".part");
    try {
      Files.copy(source, stage, StandardCopyOption.REPLACE_EXISTING);
      if (replace) {
        try {
          Files.move(
              stage, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
          Files.move(stage, target, StandardCopyOption.REPLACE_EXISTING);
        }
      } else {
        Files.move(stage, target);
      }
      Path context = Paths.get(source + ".run.properties");
      if (Files.exists(context)) {
        try {
          Path destination = Paths.get(target + ".run.properties");
          if (replace) Files.copy(context, destination, StandardCopyOption.REPLACE_EXISTING);
          else if (metadata.isEmpty()) Files.copy(context, destination);
          else {
            Properties values = new Properties();
            try (Reader reader = Files.newBufferedReader(context)) {
              values.load(reader);
            }
            values.putAll(metadata);
            Path stagedContext = Files.createTempFile(target.getParent(), ".airdata-context-", ".part");
            try {
              try (Writer writer = Files.newBufferedWriter(stagedContext)) {
                values.store(writer, "AirDataController run context");
              }
              Files.move(stagedContext, destination);
            } finally {
              Files.deleteIfExists(stagedContext);
            }
          }
        } catch (IOException ex) {
          if (!replace) {
            try {
              Files.delete(target);
            } catch (IOException cleanup) {
              ex.addSuppressed(cleanup);
            }
          }
          throw ex;
        }
        Files.delete(context);
      }
      Files.delete(source);
      synchronized (this) {
        pending = null;
      }
    } finally {
      Files.deleteIfExists(stage);
    }
  }

  public static class View {
    public float[] current;
    public double filterGain;
    public long tick;
    public int fromSecond, toSecond;
    public long[] ageMs;
    public float[][] dp;
  }

  private int firstAtOrAfter(int oldest, long target) {
    int lo = 0, hi = count;
    while (lo < hi) {
      int mid = (lo + hi) >>> 1;
      if (times[(oldest + mid) % SIZE] < target) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  }

  public synchronized View snapshot(int fromSecond, int toSecond) {
    View v = new View();
    v.current = latest.clone();
    v.filterGain = filterGain;
    if (count > 0) {
      int newest = (next + SIZE - 1) % SIZE;
      for (int k = 0; k < 3; k++) v.current[k] = displayPressure[k][newest];
    }
    v.tick = timestamp;
    int first = (next - count + SIZE) % SIZE;
    v.fromSecond = fromSecond;
    v.toSecond = toSecond;
    int begin = firstAtOrAfter(first, elapsed + fromSecond * 1000L);
    int end = firstAtOrAfter(first, elapsed + toSecond * 1000L + 1);
    int n = end - begin;
    first = (first + begin) % SIZE;
    v.ageMs = new long[n];
    v.dp = new float[3][n];
    for (int i = 0; i < n; i++) {
      int j = (first + i) % SIZE;
      v.ageMs[i] = times[j] - elapsed;
      for (int k = 0; k < 3; k++) v.dp[k][i] = displayPressure[k][j];
    }
    return v;
  }
}
