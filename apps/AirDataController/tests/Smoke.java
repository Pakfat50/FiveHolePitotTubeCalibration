import java.awt.*;
import java.nio.file.*;
import javax.imageio.ImageIO;
import javax.swing.*;

/** 実ウィンドウを開き、接続・原点・走査・記録を模擬機器で確認する。 */
public class Smoke {
  static AirDataController app;

  static void ui(Runnable r) throws Exception {
    SwingUtilities.invokeAndWait(r);
  }

  static void waitFor(java.util.function.BooleanSupplier f) throws Exception {
    long end = System.nanoTime() + 20_000_000_000L;
    while (!f.getAsBoolean()) {
      if (System.nanoTime() > end) throw new AssertionError(app.message.getText());
      Thread.sleep(30);
    }
  }

  static void shot(String name) throws Exception {
    Thread.sleep(500);
    Rectangle[] bounds = new Rectangle[1];
    ui(() -> bounds[0] = app.getBounds());
    ImageIO.write(new Robot().createScreenCapture(bounds[0]), "png", Path.of(name).toFile());
  }

  public static void main(String[] args) throws Exception {
    ui(
        () -> {
          try {
            MonitorTheme.install();
            app = new AirDataController(true);
            app.setVisible(true);
          } catch (Exception e) {
            throw new RuntimeException(e);
          }
        });
    ui(() -> app.driveOpen.doClick());
    waitFor(() -> app.drive != null && !app.busy);
    waitFor(() -> app.sensorOpen.isEnabled());
    ui(() -> app.sensorOpen.doClick());
    waitFor(() -> app.sensor != null && !app.busy);
    ui(
        () -> {
          app.limitsReady = true;
          for (int j = 0; j < 4; j++) {
            app.low[j] = -20;
            app.high[j] = 20;
          }
        });
    for (int j = 0; j < 4; j++) {
      final int axis = j;
      ui(() -> app.register(axis));
      waitFor(() -> !app.busy);
    }
    if (!app.allOrigins()) throw new AssertionError("原点登録");
    Path plan = Files.createTempFile("smoke-", ".nc");
    Files.writeString(
        plan, "G21\nG90\nG94\nG01 X0 Y0 Z1 A2 F60\nG04 P1\nG01 X0 Y0 Z2 A3 F60\nG04 P1\n");
    ui(() -> app.readPlan(plan));
    if (app.plan == null) throw new AssertionError("計画読込");
    ui(() -> app.tabs.setSelectedIndex(1));
    waitFor(() -> app.record.isEnabled());
    ui(() -> app.record.doClick());
    if (!app.data.recording) throw new AssertionError("計測開始");
    waitFor(() -> app.play.isEnabled());
    ui(() -> app.play.doClick());
    waitFor(() -> app.run != null);
    waitFor(() -> app.progress.getValue() == 1);
    ui(() -> app.pause.doClick());
    Thread.sleep(200);
    if (!app.run.paused) throw new AssertionError("一時停止");
    shot(args[0] + "/actual_scan.png");
    ui(() -> app.play.doClick());
    waitFor(() -> !app.busy);
    if (app.progress.getValue() != 2) throw new AssertionError("走査完了 " + app.message.getText());
    if (app.data.written < 100) throw new AssertionError("ログ行数");
    String csv = Files.readString(app.data.pending);
    if (!csv.contains(",1,1,1.0,2.0,"))
      throw new AssertionError("保持ログ " + csv.substring(Math.max(0, csv.length() - 200)));
    app.data.save(Path.of(args[0], "smoke.csv"));
    ui(() -> app.startRun(false));
    waitFor(() -> !app.busy);
    if (app.progress.getValue() != 2 || app.data.pending != null)
      throw new AssertionError("記録なし自動試験");
    ui(() -> app.tabs.setSelectedIndex(1));
    shot(args[0] + "/actual_monitor_raw.png");
    ui(() -> app.active = app.calibrated);
    shot(args[0] + "/actual_monitor_calibrated.png");
    ui(
        () -> {
          app.resetDrive();
          app.tabs.setSelectedIndex(0);
        });
    Thread.sleep(300);
    if (app.allOrigins()) throw new AssertionError("リセット原点失効");
    shot(args[0] + "/actual_reset.png");
    System.out.println("PASS 接続識別、4軸原点、2点走査、保持ログ、進捗、保存、画面切替、リセット");
    app.drive.close();
    app.sensor.close();
    app.lock.release();
    app.lockChannel.close();
    System.exit(0);
  }
}
