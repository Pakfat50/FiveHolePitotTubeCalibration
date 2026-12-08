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

  static <T extends Component> void find(Container parent, Class<T> type, java.util.List<T> found) {
    for (Component child : parent.getComponents()) {
      if (type.isInstance(child)) found.add(type.cast(child));
      if (child instanceof Container nested) find(nested, type, found);
    }
  }

  static void saveRegisteredLog() {
    javax.swing.Timer fill = new javax.swing.Timer(100, event -> {
      for (Window window : app.getOwnedWindows()) {
        if (!(window instanceof JDialog dialog)
            || !dialog.isShowing() || !dialog.getTitle().equals("計測ログの保存")) continue;
        ((javax.swing.Timer) event.getSource()).stop();
        var fields = new java.util.ArrayList<JTextField>();
        find(dialog, JTextField.class, fields);
        fields.get(0).setText("PT_004");
        fields.get(1).setText("25.50");
        var buttons = new java.util.ArrayList<JButton>();
        find(dialog, JButton.class, buttons);
        buttons.stream().filter(b -> b.getText().equals("較正用に保存"))
            .findFirst().orElseThrow().doClick();
      }
    });
    fill.start();
    app.save.doClick();
    fill.stop();
  }

  public static void main(String[] args) throws Exception {
    System.setProperty("airdata.data", Files.createTempDirectory("airdata-smoke-").toString());
    ui(
        () -> {
          try {
            MonitorTheme.install();
            java.util.prefs.Preferences.userNodeForPackage(AirDataController.class).putDouble("manualFeed", 75);
            app = new AirDataController(true);
            app.setVisible(true);
          } catch (Exception e) {
            throw new RuntimeException(e);
          }
        });
    for (JTextField feed : app.feeds)
      if (!feed.getText().equals("75")) throw new AssertionError("保存済みの手動調整送り");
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
    Path catalog = CalibrationLog.create("PT_004", "25.50", java.time.LocalDate.now()).path(app.projectData);
    waitFor(() -> app.save.isEnabled());
    ui(Smoke::saveRegisteredLog);
    waitFor(() -> !app.busy);
    if (!Files.isRegularFile(catalog) || !Files.readString(catalog).equals(csv))
      throw new AssertionError("較正ログの規則保存");
    if (app.data.pending != null) throw new AssertionError("保存後の未保存ログ");
    java.util.Properties metadata = new java.util.Properties();
    try (var reader = Files.newBufferedReader(Path.of(catalog + ".run.properties"))) {
      metadata.load(reader);
    }
    if (!"PT_004".equals(metadata.getProperty("pitot.serial"))
        || !"25.5".equals(metadata.getProperty("reference.pressure.pa")))
      throw new AssertionError("保存時の較正ログ情報");
    app.data.start();
    app.data.stop();
    try {
      app.data.saveNew(catalog);
      throw new AssertionError("重複ログの上書き");
    } catch (FileAlreadyExistsException expected) {
      if (!Files.readString(catalog).equals(csv)) throw new AssertionError("既存ログの内容");
    }
    app.data.save(Path.of(args[0], "no-overwrite-error.csv"));
    ui(() -> app.startRun(false));
    waitFor(() -> !app.busy);
    if (app.progress.getValue() != 2 || app.data.pending != null)
      throw new AssertionError("記録なし自動試験");
    ui(() -> app.tabs.setSelectedIndex(1));
    shot(args[0] + "/actual_monitor_raw.png");
    ui(() -> app.active = app.calibrated);
    shot(args[0] + "/actual_monitor_calibrated.png");
    app.data.start();
    ui(() -> app.startRun(true));
    waitFor(() -> app.run != null && app.progress.getValue() == 1);
    ui(() -> app.high[2] = 0.5);  // 実測Zが上限を超えた状態を再現する。
    waitFor(() -> !app.busy && app.save.isEnabled() && app.unlock.isEnabled());
    if (app.run != null || app.progress.getValue() != 0 || app.allOrigins()
        || app.data.recording || !app.load.isEnabled() || app.play.isEnabled())
      throw new AssertionError("異常時に中止・初期表示・ログ保存へ復帰");
    app.data.saveNew(Path.of(args[0], "interrupted.csv"));
    ui(() -> {
      app.high[2] = 20;
      app.readPlan(plan);
      app.unlock.doClick();
    });
    waitFor(() -> !app.busy && app.zeroAll.isEnabled() && app.home.isEnabled());
    if (app.allOrigins()) throw new AssertionError("リミット中止後は原点未確定");
    ui(() -> app.zaAlign.doClick());
    waitFor(() -> !app.busy);
    if (Math.abs(app.drive.coords()[2]) > .3 || Math.abs(app.drive.coords()[3]) > .3)
      throw new AssertionError("Z・A同時実測ゼロ合わせ " + app.message.getText());
    waitFor(() -> app.home.isEnabled() && app.zeroAll.isEnabled());
    ui(() -> {
      app.drive.write("G01 X2 F60\n");
      javax.swing.Timer confirm = new javax.swing.Timer(100, event -> {
        for (Window window : app.getOwnedWindows()) {
          if (window instanceof JDialog dialog && dialog.isShowing()
              && dialog.getTitle().equals("全軸を作業原点へ移動")) {
            var panes = new java.util.ArrayList<JOptionPane>();
            find(dialog, JOptionPane.class, panes);
            panes.get(0).setValue(JOptionPane.OK_OPTION);
            ((javax.swing.Timer) event.getSource()).stop();
          }
        }
      });
      confirm.start();
      app.home.doClick();
      confirm.stop();
    });
    waitFor(() -> !app.busy && app.zeroAll.isEnabled() && app.drive.coords()[0] == 0);
    ui(() -> app.zeroAll.doClick());
    waitFor(() -> !app.busy && app.allOrigins());
    ui(() -> app.startRun(false));
    waitFor(() -> !app.busy);
    if (app.progress.getValue() != 2) throw new AssertionError("リミット中止後の新規走査");
    ui(
        () -> {
          app.reset.doClick();
          app.drive.state = "Idle";  // リセット後すぐにIdleを報告する実機を再現する。
          app.tabs.setSelectedIndex(0);
        });
    waitFor(() -> !app.resetVerificationPending && app.unlock.isEnabled() && app.drive.identified);
    if (!app.drive.state.equals("Idle") || app.allOrigins() || app.minus[0].isEnabled())
      throw new AssertionError("Idle復帰後もアンロックを待ち、原点を未確定にする");
    shot(args[0] + "/actual_reset.png");
    ui(() -> app.unlock.doClick());
    waitFor(() -> !app.busy && app.minus[0].isEnabled());
    if (app.unlock.isEnabled() || app.allOrigins())
      throw new AssertionError("Idleでのアンロック後は手動操作と原点登録を許可");
    // 受信停止を模擬。閉じた機器を「閉じる」と表示したままにしない。
    app.drive.close();
    waitFor(() -> app.drive == null && app.driveOpen.getText().equals("開く") && app.driveOpen.isEnabled());
    ui(() -> app.driveOpen.doClick());
    waitFor(() -> !app.busy && app.drive != null && app.drive.identified);
    for (int j = 0; j < 4; j++) {
      final int axis = j;
      ui(() -> app.register(axis));
      waitFor(() -> !app.busy);
    }
    ui(() -> app.startRun(false));
    waitFor(() -> app.run != null && app.progress.getValue() == 1);
    ui(() -> app.reset.doClick());
    waitFor(() -> !app.busy && !app.resetVerificationPending && app.unlock.isEnabled());
    if (app.run != null || app.progress.getValue() != 0 || !app.load.isEnabled())
      throw new AssertionError("走査中のリセット後に待機へ復帰");
    System.out.println("PASS ソフトリミット中止、記録保存、新規試験、待機・走査中のリセット、再接続");
    app.drive.close();
    app.sensor.close();
    app.lock.release();
    app.lockChannel.close();
    System.exit(0);
  }
}
