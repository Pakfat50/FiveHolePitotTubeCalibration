import com.fazecast.jSerialComm.SerialPort;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** 1本のCOMを所有し、受信行を接続単位のキューに分配する。 */
final class Device implements AutoCloseable {
  final boolean drive, simulated;
  final Telemetry data;
  final Consumer<String> fault;
  final Queue<String> replies = new ConcurrentLinkedQueue<>();
  final SerialPort port;
  final long start = System.nanoTime();
  final double[] position = new double[4];
  double[] wco;
  volatile boolean live = true, identified, banner;
  volatile boolean coordinateValid;
  volatile long stateAt, stateChangedAt;
  volatile String state = "接続確認中";
  volatile Device partner;
  private long simTick;
  volatile String version = "", axisReport = "", lastLine = "", readError = "";
  volatile int reportedWidth;
  private static final java.util.regex.Pattern AXES =
      java.util.regex.Pattern.compile("\\[AXS:([0-9]+):([A-Z]+)\\]");

  Device(
      String name,
      boolean drive,
      Telemetry data,
      Device partner,
      Consumer<String> fault,
      boolean dtr,
      boolean rts)
      throws IOException {
    this.drive = drive;
    this.partner = partner;
    this.data = data;
    this.fault = fault;
    simulated = name.startsWith("DEMO-");
    port = simulated ? null : SerialPort.getCommPort(name);
    if (port != null) {
      int vid = port.getVendorID();
      if ((drive && (vid == 0x239a || vid == 0x2e8a))
          || (!drive && (vid == 0x2341 || vid == 0x2a03)))
        throw new IOException("USB識別情報と選択した機器が一致しません。");
      port.setFlowControl(SerialPort.FLOW_CONTROL_DISABLED);
      port.setComPortParameters(115200, 8, SerialPort.ONE_STOP_BIT, SerialPort.NO_PARITY);
      port.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING, 100, 1000);
      if (!drive && dtr) port.setDTR();
      else port.clearDTR();
      if (rts) port.setRTS();
      else port.clearRTS();
      if (!port.openPort()) throw new IOException(name + " を開けません。占有・配線を確認してください。");
    }
    if (simulated && drive) {
      line("Grbl 1.1h DEMO");
      state = "Idle";
    }
    Thread reader = new Thread(this::read, "airdata-" + name);
    reader.setDaemon(true);
    reader.start();
    // Megaの自動リセット用DTRは、受信を開始してからアサートする。
    if (drive && dtr && port != null && !port.setDTR()) {
      close();
      throw new IOException(name + " のDTRを設定できません。");
    }
  }

  static String[] ports(boolean drive, boolean demo) {
    if (demo) return new String[] {drive ? "DEMO-GRBL" : "DEMO-IMU"};
    return Arrays.stream(SerialPort.getCommPorts())
        .map(SerialPort::getSystemPortName)
        .toArray(String[]::new);
  }

  synchronized double[] coords() {
    return position.clone();
  }

  private synchronized void line(String s) {
    if (!drive) {
      if (s.equals("#AIRDATA 1")) identified = true;
      else {
        byte[] b = (s + "\n").getBytes(StandardCharsets.US_ASCII);
        data.accept(b, b.length);
      }
      return;
    }
    s = s.trim();
    if (!s.isEmpty()) lastLine = s;
    if (s.startsWith("Grbl")) {
      banner = true;
      coordinateValid = false;
      wco = null;
      axisReport = version = "";
      reportedWidth = 0;
      if (identified) {
        identified = false;
        fault.accept("GRBL再起動");
      }
    }
    if (s.startsWith("[VER:")) {
      version = s;
    }
    if (s.startsWith("[AXS:")) {
      axisReport = s;
      wco = null;
      coordinateValid = false;
    }
    if (s.startsWith("<") && s.endsWith(">")) {
      String[] parts = s.substring(1, s.length() - 1).split("\\|");
      long now = System.nanoTime();
      if (!state.equals(parts[0])) stateChangedAt = now;
      state = parts[0];
      stateAt = now;
      double[] machine = null, work = null;
      for (String field : parts) {
        if (!(field.startsWith("WPos:") || field.startsWith("MPos:") || field.startsWith("WCO:")))
          continue;
        double[] values =
            Arrays.stream(field.substring(5 - (field.startsWith("WCO:") ? 1 : 0)).split(","))
                .mapToDouble(ScanPlan::number)
                .toArray();
        reportedWidth = values.length;
        if (!supportsAxes(values.length, axisReport)) {
          coordinateValid = false;
          wco = null;
          if (identified) throw new IllegalArgumentException("GRBL座標の軸数・軸順が変化しました");
          return;
        }
        if (field.startsWith("WCO:")) wco = values;
        else if (field.startsWith("WPos:")) work = values;
        else machine = values;
      }
      if (work == null && machine != null && wco != null) {
        work = machine;
        for (int j = 0; j < 4; j++) work[j] -= wco[j];
      }
      if (work != null) {
        System.arraycopy(work, 0, position, 0, 4);
        coordinateValid = true;
      }
    }
    if (s.startsWith("ALARM")) {
      state = "Alarm";
      if (identified) fault.accept(s);
    }
    replies.add(s);
  }

  private void read() {
    try {
      if (simulated) {
        while (live) {
          if (!drive) {
            double[] a = partner == null ? new double[4] : partner.coords();
            double t = simTick * .001;
            simTick += 10;
            line(
                String.format(
                    Locale.ROOT,
                    "%.3f\t%.3f\t%.3f\t22\t22\t22\t0\t%.3f\t%.3f\t0\t0\t9.81\t0\t0\t0\t22\t1013"
                        + "\t%d",
                    25 + Math.sin(t),
                    1 + .2 * Math.cos(t),
                    -.8 + .1 * Math.sin(t * 2),
                    a[2],
                    a[3],
                    (System.nanoTime() - start) / 1000000L));
          }
          Thread.sleep(10);
        }
      } else {
        byte[] b = new byte[8192];
        StringBuilder row = new StringBuilder();
        while (live) {
          int n = port.readBytes(b, b.length);
          if (n < 0) throw new IOException("COM切断");
          for (int i = 0; i < n; i++) {
            char c = (char) (b[i] & 255);
            if (c == '\n' || (drive && c == '\r')) {
              if (!drive || row.length() > 0) line(row.toString());
              row.setLength(0);
            } else if (c != '\r' && row.length() < 8192) row.append(c);
          }
        }
      }
    } catch (Exception ex) {
      if (live) {
        readError = ex.toString();
        live = false;
        fault.accept(readError);
      }
    }
  }

  synchronized void write(String bytes) {
    if (bytes.isEmpty()) return;
    if (!live) throw new IllegalStateException("COMは閉じています");
    if (!simulated) {
      byte[] b = bytes.getBytes(StandardCharsets.US_ASCII);
      if (port.writeBytes(b, b.length) != b.length) throw new IllegalStateException("送信失敗");
      return;
    }
    String s = bytes.trim();
    if (!drive) {
      if (bytes.equals("I")) line("#AIRDATA 1");
      if (bytes.equals("?")) line("#CLOCK " + ((System.nanoTime() - start) / 1000000L));
    } else if (bytes.equals("?")) {
      StringJoiner j = new StringJoiner(",");
      for (double x : position) j.add(Double.toString(x));
      line("<" + state + "|WPos:" + j + ">");
    } else if (bytes.equals("!")) state = "Hold:0";
    else if (bytes.equals("~")) state = "Idle";
    else if (bytes.equals("\u0018")) {
      state = "Alarm";
      line("Grbl 1.1h DEMO");
    } else {
      if (s.equals("$I")) line("[VER:1.1h.DEMO]");
      if (s.equals("$$")) line("$13=0");
      if (s.equals("$X")) state = "Idle";
      if (s.startsWith("G01") || s.startsWith("G10") || s.startsWith("$J=")) {
        for (String w : s.split(" ")) {
          int axis = "XYZA".indexOf(w.charAt(0));
          if (axis >= 0)
            position[axis] =
                (s.startsWith("$J=") ? position[axis] : 0) + Double.parseDouble(w.substring(1));
        }
      }
      line("ok");
    }
  }

  static boolean supportsAxes(int width, String report) {
    // 軸情報を出さない従来機では従来通り4座標を要求する。
    if (report.isEmpty()) return width == 4;
    var match = AXES.matcher(report);
    return match.matches() && match.group(1).equals(Integer.toString(width))
        && match.group(2).length() == width && match.group(2).startsWith("XYZA")
        && match.group(2).chars().distinct().count() == width;
  }

  // 同じ中断でリセットボタンと作業スレッドが重なっても、一度だけ送信する。
  private boolean recovering;
  synchronized void resetForIdentification() {
    if (recovering) return;
    identified = banner = coordinateValid = false;
    replies.clear();
    stateAt = 0;
    state = "リセット確認中";
    wco = null;
    write("\u0018");
    recovering = true;
  }

  void identify() throws Exception {
    long until = System.nanoTime() + (drive ? 15 : 7) * 1_000_000_000L;
    boolean receivedVersion = false, requestedSettings = false, settingsDone = false;
    String units = "";
    int versionRequests = 0, settingsRequests = 0, statusRequests = 0;
    // 中断した命令の応答待ちが起動行を消費しても、受信済みの起動通知を使う。
    long nextVersionRequest = banner ? System.nanoTime() + 500_000_000L : Long.MAX_VALUE;
    while (System.nanoTime() < until && live) {
      if (drive) {
        String s;
        while ((s = replies.poll()) != null) {
          if (s.startsWith("Grbl")) {
            receivedVersion = requestedSettings = settingsDone = false;
            versionRequests = settingsRequests = statusRequests = 0;
            nextVersionRequest = System.nanoTime() + 500_000_000L;
            units = "";
          }
          if (s.startsWith("[VER:")) receivedVersion = true;
          if (s.startsWith("error:")) throw new IOException("GRBL接続確認中 " + s);
          if (requestedSettings && s.startsWith("$13=")) units = s;
          if (s.equals("ok") && receivedVersion) {
            if (!requestedSettings) {
              write("$$\r");
              settingsRequests++;
              requestedSettings = true;
            } else if (!units.isEmpty()) settingsDone = true;
          }
        }
        if (settingsDone && !units.matches("\\$13=0(?:\\.0+)?(?:\\s+\\([^)]*\\))?"))
          throw new IOException("GRBLの報告単位を確認してください：" + units + "（必要値 $13=0）");
        if (banner && receivedVersion && settingsDone && coordinateValid) {
          synchronized (this) {
            recovering = false;
            identified = true;
          }
          return;
        }
        // 起動処理中に初回の照会が失われた場合だけ、読み取り専用の$Iを再送する。
        // Megaのブートローダーや設定一覧の送信中には状態照会を重ねない。
        if (!receivedVersion && versionRequests < 3 && System.nanoTime() >= nextVersionRequest) {
          write("$I\r");
          versionRequests++;
          nextVersionRequest = System.nanoTime() + 2_000_000_000L;
        }
        if (settingsDone) {
          write("?");
          statusRequests++;
        }
      } else {
        write("I");
        if (identified && data.received > 0) return;
      }
      Thread.sleep(200);
    }
    if (!drive) throw new IOException("AirDataLogger v1 の応答・計測行を確認できません");
    String last = lastLine;
    throw new IOException("GRBL接続確認：起動応答=" + (banner ? "受信" : "未受信")
        + "、$I=" + (version.isEmpty() ? "未受信" : version)
        + "、設定=" + (units.isEmpty() ? "$13未受信" : units) + (settingsDone ? " (ok)" : " (未完了)")
        + "、座標=" + reportedWidth + "軸 " + axisReport + (coordinateValid ? " 確認済" : " 作業座標未確認")
        + "、送信回数 $I=" + versionRequests + "/$$=" + settingsRequests + "/?=" + statusRequests
        + "、最終受信=" + (last.isEmpty() ? "なし" : last.substring(0, Math.min(160, last.length())))
        + (readError.isEmpty() ? "" : "、受信エラー=" + readError));
  }

  public synchronized void close() {
    live = false;
    if (port != null) port.closePort();
  }
}
