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
  volatile boolean live = true, identified, banner, fourAxes;
  volatile boolean coordinateValid;
  volatile long stateAt;
  volatile String state = "接続確認中";
  volatile Device partner;
  private long simTick;
  volatile String version = "";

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
      port.setComPortParameters(115200, 8, SerialPort.ONE_STOP_BIT, SerialPort.NO_PARITY);
      port.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING, 100, 1000);
      if (dtr) port.setDTR();
      else port.clearDTR();
      if (rts) port.setRTS();
      else port.clearRTS();
      if (!port.openPort()) throw new IOException(name + " を開けません。占有・配線を確認してください。");
    }
    if (simulated && drive) {
      banner = true;
      state = "Idle";
    }
    Thread reader = new Thread(this::read, "airdata-" + name);
    reader.setDaemon(true);
    reader.start();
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
    if (s.startsWith("Grbl")) {
      banner = true;
      coordinateValid = false;
      wco = null;
      if (identified) fault.accept("GRBL再起動");
    }
    if (s.startsWith("[VER:")) {
      identified = true;
      version = s;
    }
    if (s.startsWith("<") && s.endsWith(">")) {
      String[] parts = s.substring(1, s.length() - 1).split("\\|");
      state = parts[0];
      stateAt = System.nanoTime();
      double[] machine = null, work = null;
      for (String field : parts) {
        if (!(field.startsWith("WPos:") || field.startsWith("MPos:") || field.startsWith("WCO:")))
          continue;
        double[] values =
            Arrays.stream(field.substring(5 - (field.startsWith("WCO:") ? 1 : 0)).split(","))
                .mapToDouble(ScanPlan::number)
                .toArray();
        if (values.length != 4) throw new IllegalArgumentException("4軸GRBLが必要です");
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
        fourAxes = true;
        coordinateValid = true;
      }
    }
    if (s.startsWith("ALARM")) {
      state = "Alarm";
      fault.accept(s);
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
            if (c == '\n') {
              line(row.toString());
              row.setLength(0);
            } else if (c != '\r' && row.length() < 8192) row.append(c);
          }
        }
      }
    } catch (Exception ex) {
      if (live) {
        live = false;
        fault.accept(ex.toString());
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

  void identify() throws Exception {
    long until = System.nanoTime() + 7_000_000_000L;
    boolean metric = false;
    int acknowledgements = 0;
    boolean queried = false;
    while (System.nanoTime() < until && live) {
      if (drive && banner) {
        if (!queried) {
          write("$I\n");
          write("$$\n");
          queried = true;
        }
        write("?");
        String s;
        while ((s = replies.poll()) != null) {
          if (s.equals("$13=0")) metric = true;
          if (s.equals("ok")) acknowledgements++;
        }
        if (identified && fourAxes && metric && acknowledgements >= 2) return;
      } else if (!drive) {
        write("I");
        if (identified && data.received > 0) return;
      }
      Thread.sleep(200);
    }
    throw new IOException(
        drive ? "起動応答・$I・4軸座標・mm報告($13=0)を確認できません" : "AirDataLogger v1 の応答・計測行を確認できません");
  }

  public synchronized void close() {
    live = false;
    if (port != null) port.closePort();
  }
}
