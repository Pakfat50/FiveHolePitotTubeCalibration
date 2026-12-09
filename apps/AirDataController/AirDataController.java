import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.math.BigDecimal;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.prefs.Preferences;
import javax.swing.*;
import javax.swing.plaf.metal.MetalTabbedPaneUI;

/** 画面スレッドと直列の運転ワーカーを分離した4軸較正コントローラー。 */
public final class AirDataController extends JFrame {
  final Telemetry data = new Telemetry();
  final boolean demo;
  final ExecutorService worker = Executors.newSingleThreadExecutor();
  final Path shared = Paths.get(System.getProperty("user.home"), ".fivehole-calibration");
  final Path projectData =
      Path.of(System.getProperty("airdata.data", "../../data")).toAbsolutePath().normalize();
  final Path gcodeDirectory = projectData.resolve("gcode");
  final Preferences prefs = Preferences.userNodeForPackage(AirDataController.class);
  volatile Device drive, sensor;
  volatile ScanRun run;
  volatile boolean busy, closing, needsReset, resetVerificationPending;
  volatile boolean awaitingResetUnlock;
  final boolean[] origins = new boolean[4];
  final double[] low = new double[4], high = new double[4];
  final JLabel message = new JLabel("COMポートを選択してください。"), pose = new JLabel("IMU —");
  final JComboBox<String> drivePort, sensorPort;
  final JButton driveOpen,
      sensorOpen,
      unlock,
      reset,
      play,
      pause,
      stop,
      home,
      load,
      latest,
      settings;
  final JButton record, endRecord, save;
  private String commandTarget = "指示値　Roll —　Pitch —　α —　β —";
  double correctionFeed;
  final JLabel[] coords = new JLabel[4];
  final JButton[] minus = new JButton[4], plus = new JButton[4], zero = new JButton[4];
  final JComboBox<?>[] steps = new JComboBox<?>[4];
  final JTextField[] feeds = new JTextField[4];
  final JTextField planName = new JTextField("未読込", 1);
  final JTextPane planText = new JTextPane();
  final PlanPreview planPreview = new PlanPreview(planText);
  final JProgressBar progress = new JProgressBar();
  private final JLabel[] planSummary = {
    new JLabel("AoA範囲 —"), new JLabel("AoS範囲 —"), new JLabel("AoA点数 —"),
    new JLabel("AoS点数 —"), new JLabel("各点保持 —")
  };
  final JTabbedPane tabs = new JTabbedPane();
  final PanelArt raw = new PanelArt(false), calibrated = new PanelArt(true);
  PanelArt active = raw;
  Calibration calibration;
  int from = -30, to = 0;
  ScanPlan plan;
  Path planPath;
  private LocalDate recordingDate;
  double tolerance = .3, window = .3, enter = .2, leave = .4, zPlay, aPlay;
  boolean limitsReady;
  FileChannel lockChannel;
  FileLock lock;
  final JPanel monitor;
  final JButton zaAlign, zeroAll;
  private double manualFeed;
  private double imuZeroFeed;
  private volatile boolean limitRecoveryHome;

  JButton button(String text, Runnable action) {
    JButton b = new JButton(text);
    MonitorTheme.button(b, text.startsWith("▶") || text.equals("計測開始"), text.equals("リセット"));
    b.setToolTipText(text);
    b.getAccessibleContext().setAccessibleName(text);
    b.addActionListener(
        e -> {
          try {
            action.run();
          } catch (Exception ex) {
            report(ex);
          }
        });
    return b;
  }

  private JComboBox<String> portSelector(boolean drive) {
    JComboBox<String> selector = new JComboBox<>(Device.ports(drive, demo));
    selector.setPrototypeDisplayValue("COM999");
    if (demo) {
      Dimension size = selector.getPreferredSize();
      selector.setRenderer(new DefaultListCellRenderer() {
        @Override
        public Component getListCellRendererComponent(
            JList<?> list, Object value, int index, boolean selected, boolean focused) {
          return super.getListCellRendererComponent(
              list, value == null ? null : "DEMO", index, selected, focused);
        }
      });
      // サンプル名は表示だけ短縮し、幅の計測にはCOMポート名を使う。
      selector.setPreferredSize(size);
    }
    return selector;
  }

  public AirDataController(boolean demo) throws IOException {
    super("AirDataController" + (demo ? " — 模擬接続" : ""));
    this.demo = demo;
    Files.createDirectories(gcodeDirectory);
    lockChannel =
        FileChannel.open(
            shared.resolve("controller.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    lock = lockChannel.tryLock();
    if (lock == null) {
      Files.writeString(shared.resolve("show-monitor"), "show");
      throw new IOException("AirDataControllerは起動済みです。");
    }
    tolerance = prefs.getDouble("control0", .3);
    window = prefs.getDouble("control1", .3);
    enter = prefs.getDouble("control2", .2);
    leave = prefs.getDouble("control3", .4);
    zPlay = prefs.getDouble("control4", 0);
    aPlay = prefs.getDouble("control5", 0);
    manualFeed = prefs.getDouble("manualFeed", 60);
    imuZeroFeed = prefs.getDouble("imuZeroFeed", 30);
    correctionFeed = prefs.getDouble("correctionFeed", 60);
    limitsReady = prefs.getBoolean("limitsReady", false);
    for (int j = 0; j < 4; j++) {
      low[j] = prefs.getDouble("low" + j, -10);
      high[j] = prefs.getDouble("high" + j, 10);
    }
    setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
    addWindowListener(
        new WindowAdapter() {
          public void windowClosing(WindowEvent e) {
            shutdown();
          }
        });
    JPanel top = new JPanel(new BorderLayout());
    JPanel ports = new JPanel(new FlowLayout(FlowLayout.LEFT));
    drivePort = portSelector(true);
    sensorPort = portSelector(false);
    driveOpen = button("閉じる", () -> connection(true));
    sensorOpen = button("閉じる", () -> connection(false));
    for (JButton open : new JButton[] {driveOpen, sensorOpen}) {
      open.setPreferredSize(open.getPreferredSize());
      open.setText("開く");
    }
    JButton refresh =
        button(
            "ポート再検索",
            () -> {
              if (drive == null) {
                drivePort.removeAllItems();
                for (String p : Device.ports(true, demo)) drivePort.addItem(p);
              }
              if (sensor == null) {
                sensorPort.removeAllItems();
                for (String p : Device.ports(false, demo)) sensorPort.addItem(p);
              }
            });
    unlock =
        button(
            "アンロック",
            () ->
                task(
                    () -> {
                      Device motor = drive;
                      if (!canUnlock(motor)) throw new IOException("GRBLの停止状態を確認してください。");
                      if (motor.state.startsWith("Alarm")) command("$X");
                      awaitingResetUnlock = false;
                      needsReset = false;
                      status(allOrigins() ? "アンロックしました。登録済みの作業原点を使用します。"
                          : "アンロックしました。未確定の軸は原点を登録してください。");
                    }));
    reset = button("リセット", this::resetDrive);
    ports.add(new JLabel("GRBL"));
    ports.add(drivePort);
    ports.add(driveOpen);
    ports.add(new JLabel("RP2040 / IMU"));
    ports.add(sensorPort);
    ports.add(sensorOpen);
    ports.add(refresh);
    JPanel safety = new JPanel(new GridLayout(2, 1, 0, 6));
    safety.add(reset);
    safety.add(unlock);
    JPanel actionsGrid = new JPanel(new GridLayout(2, 3, 6, 6));
    JPanel planControls = new JPanel(new BorderLayout(5, 0));
    planControls.setBorder(BorderFactory.createEmptyBorder(0, 5, 0, 5));
    planName.setEditable(false);
    planName.setBackground(PanelArt.BG);
    planName.getAccessibleContext().setAccessibleName("読込中のG-Codeファイル名");
    planControls.add(planName, BorderLayout.CENTER);
    JPanel planButtons = new JPanel(new BorderLayout(5, 0));
    planButtons.setOpaque(false);
    planControls.add(planButtons, BorderLayout.EAST);
    JPanel connectionControls = new JPanel(new GridLayout(2, 1, 0, 6));
    connectionControls.add(ports);
    connectionControls.add(planControls);

    int groupGap = 20;
    int portPadding = ((FlowLayout) ports.getLayout()).getHgap();
    ((FlowLayout) ports.getLayout()).setVgap(0);
    JPanel controls = new JPanel(new GridBagLayout());
    controls.setBackground(Color.WHITE);
    controls.setBorder(BorderFactory.createEmptyBorder(5, 0, 5, 5));
    for (JPanel group : new JPanel[] {ports, planControls, connectionControls, safety, actionsGrid}) group.setOpaque(false);

    GridBagConstraints position = new GridBagConstraints();
    position.gridy = 0;
    position.anchor = GridBagConstraints.NORTHWEST;
    position.gridx = 0;
    position.insets.right = groupGap - portPadding;
    controls.add(connectionControls, position);

    // 旧配置で中央グループの両側にあった余白を、各グループの幅に振り分ける。
    position.gridx = 1;
    position.weightx = 1;
    position.fill = GridBagConstraints.BOTH;
    position.insets.right = groupGap;
    controls.add(actionsGrid, position);
    position.gridx = 2;
    position.insets.right = 0;
    controls.add(safety, position);
    JPanel ribbon = new JPanel(new GridLayout(1, 2, 8, 0));
    ribbon.setBorder(BorderFactory.createEmptyBorder(6, 5, 6, 5));
    ribbon.add(ribbonButton("G-Code Generator", this::generator));
    ribbon.add(ribbonButton("AirData Calibration",
        () -> launchApplication("AirDataCalibration", "app.py", "AirData Calibration")));
    top.add(ribbon, BorderLayout.NORTH);
    progress.setStringPainted(true);
    Dimension progressSize = progress.getPreferredSize();
    progress.setPreferredSize(
        new Dimension(progressSize.width, Math.round(progressSize.height * 0.8f)));
    JPanel summary = new JPanel(new BorderLayout());
    JPanel ranges = new JPanel(new GridLayout(1, 2));
    JPanel countsAndHold = new JPanel(new GridLayout(1, 3));
    int summaryHeight = progress.getPreferredSize().height;
    summary.setPreferredSize(new Dimension(0, summaryHeight));
    ranges.setPreferredSize(new Dimension(268, summaryHeight));
    summary.setOpaque(false);
    ranges.setOpaque(false);
    countsAndHold.setOpaque(false);
    for (int i = 0; i < planSummary.length; i++) {
      JLabel field = planSummary[i];
      field.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 0));
      (i < 2 ? ranges : countsAndHold).add(field);
    }
    summary.add(ranges, BorderLayout.WEST);
    summary.add(countsAndHold, BorderLayout.CENTER);
    position.gridy = 1;
    position.gridx = 0;
    position.weightx = 0;
    position.insets.top = 5;
    position.insets.right = groupGap - portPadding;
    controls.add(summary, position);

    // 上段と列を共有し、計測開始の左端からリセットの右端までを使う。
    position.gridx = 1;
    position.gridwidth = 2;
    position.insets.right = 0;
    controls.add(progress, position);
    top.add(controls, BorderLayout.CENTER);
    top.add(Box.createVerticalStrut(pose.getPreferredSize().height), BorderLayout.SOUTH);
    add(top, BorderLayout.NORTH);
    JPanel operation = new JPanel(new BorderLayout(12, 12));
    operation.setBorder(BorderFactory.createEmptyBorder(14, 18, 14, 18));
    JPanel manual = new JPanel(new GridLayout(5, 7, 8, 9));
    for (String s : new String[] {"軸", "作業座標 / 原点", "移動量", "送り / min", "－", "＋", "ゼロ登録"})
      manual.add(new JLabel(s));
    for (int j = 0; j < 4; j++) {
      final int axis = j;
      manual.add(new JLabel("" + "XYZA".charAt(j) + (j < 2 ? " [mm]" : " [°]")));
      coords[j] = new JLabel("— / 未確定");
      manual.add(coords[j]);
      steps[j] = new JComboBox<>(new String[] {"0.01", "0.1", "1", "5", "10"});
      steps[j].setSelectedItem("1");
      manual.add(steps[j]);
      feeds[j] = new JTextField(feedText(manualFeed));
      manual.add(feeds[j]);
      minus[j] = button("－", () -> jog(axis, -1));
      plus[j] = button("＋", () -> jog(axis, 1));
      zero[j] = button("現在位置を0に設定", () -> register(axis));
      manual.add(minus[j]);
      manual.add(plus[j]);
      manual.add(zero[j]);
    }
    home = button("全軸を作業原点へ移動", this::returnToWorkZero);
    settings = button("装置設定", this::settings);
    JPanel manualActions = new JPanel(new FlowLayout(FlowLayout.LEFT));
    manualActions.add(home);
    manualActions.add(settings);
    zaAlign = button("Z・Aを実測0°へ合わせる", this::imuZero);
    zeroAll = button("全軸の現在位置を0に設定", () -> register(0, 1, 2, 3));
    manualActions.add(zaAlign);
    manualActions.add(zeroAll);
    JPanel manualArea = new JPanel(new BorderLayout());
    manualArea.add(manual, BorderLayout.CENTER);
    manualArea.add(manualActions, BorderLayout.SOUTH);
    operation.add(MonitorTheme.section("手動調整", manualArea), BorderLayout.NORTH);
    JPanel scan = new JPanel(new BorderLayout(8, 8));
    load = button("G-Codeを開く", this::openPlanChooser);
    latest = button("最新G-Codeを読み込む", this::readLatestPlan);
    play = button("▶ 実行 / 再開", this::startRun);
    pause =
        button(
            "Ⅱ 一時停止",
            () -> {
              if (run != null) run.pause(true);
            });
    stop = button("■ 停止", this::stopRun);
    planButtons.add(load, BorderLayout.WEST);
    planButtons.add(latest, BorderLayout.EAST);
    progress.addChangeListener(event -> planPreview.setCompletedPoints(progress.getValue()));
    scan.add(planPreview, BorderLayout.CENTER);
    operation.add(MonitorTheme.section("自動較正", scan), BorderLayout.CENTER);
    tabs.addTab("装置操作", operation);
    monitor =
        new JPanel() {
          protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            Graphics2D g = (Graphics2D) graphics.create();
            g.scale(getWidth() / 1200., getHeight() / 740.);
            Telemetry.View view = data.snapshot(from, to);
            if (active.calibrated) Calibration.apply(view, calibration);
            active.paint(
                g,
                view,
                sensor == null ? "未接続" : "RP2040",
                sensor != null,
                data.recording,
                data.pending != null,
                busy,
                data.written,
                data.invalid,
                "",
                calibration == null ? "係数CSV未選択" : calibration.filename);
            g.dispose();
          }
        };
    monitor.addMouseListener(
        new MouseAdapter() {
          public void mouseClicked(MouseEvent e) {
            monitorClick(
                e.getX() * 1200 / monitor.getWidth(), e.getY() * 740 / monitor.getHeight());
          }
        });
    tabs.addTab("計測モニター", monitor);
    tabs.setUI(new MetalTabbedPaneUI() {
      @Override
      protected int calculateTabWidth(int placement, int index, FontMetrics metrics) {
        Insets pane = tabs.getInsets();
        Insets strip = getTabAreaInsets(placement);
        int width = tabs.getWidth() - pane.left - pane.right - strip.left - strip.right;
        if (width <= 0) return super.calculateTabWidth(placement, index, metrics);
        int count = tabs.getTabCount();
        return width * (index + 1) / count - width * index / count;
      }
    });
    tabs.setForegroundAt(0, Color.WHITE);
    tabs.setForegroundAt(1, PanelArt.INK);
    tabs.addChangeListener(e -> {
      for (int index = 0; index < tabs.getTabCount(); index++) {
        tabs.setForegroundAt(index, index == tabs.getSelectedIndex() ? Color.WHITE : PanelArt.INK);
      }
    });
    add(tabs, BorderLayout.CENTER);
    JPanel footer = new JPanel(new BorderLayout());
    footer.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
    record = button("計測開始", this::startRecording);
    endRecord = button("計測停止", data::stop);
    save = button("ログ保存", this::saveLog);
    actionsGrid.add(record);
    actionsGrid.add(endRecord);
    actionsGrid.add(save);
    actionsGrid.add(play);
    actionsGrid.add(pause);
    actionsGrid.add(stop);
    footer.setBackground(Color.WHITE);
    JPanel statusLines = new JPanel(new GridLayout(2, 1));
    statusLines.setOpaque(false);
    message.setBorder(BorderFactory.createEmptyBorder(2, 15, 2, 15));
    pose.setBorder(BorderFactory.createEmptyBorder(2, 15, 2, 15));
    pose.setOpaque(true);
    pose.setBackground(PanelArt.BG);
    statusLines.add(message);
    statusLines.add(pose);
    footer.add(statusLines, BorderLayout.SOUTH);
    add(footer, BorderLayout.SOUTH);
    setSize(1280, 1024);
    setMinimumSize(new Dimension(1160, 880));
    setLocationRelativeTo(null);
    new javax.swing.Timer(100, e -> refresh()).start();
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  try {
                    if (drive != null) {
                      drive.write("\u0018");
                      drive.close();
                    }
                  } catch (Exception ignored) {
                  }
                  data.stop();
                }));
  }

  interface Work {
    void run() throws Exception;
  }

  void task(Work action) {
    if (busy || resetVerificationPending || closing) return;
    busy = true;
    worker.execute(
        () -> {
          try {
            action.run();
          } catch (Exception ex) {
            report(ex);
          } finally {
            busy = false;
          }
        });
  }

  void status(String text) {
    String line = Objects.toString(text, "").replaceAll("\\R", " ");
    if (SwingUtilities.isEventDispatchThread()) message.setText(line);
    else SwingUtilities.invokeLater(() -> message.setText(line));
  }

  void report(Exception ex) {
    status("エラー　" + ex.getMessage());
    System.err.println(ex);
  }

  void fault(String text) {
    limitRecoveryHome = false;
    awaitingResetUnlock = false;
    needsReset = true;
    if (text.startsWith("GRBL再起動") || (text.startsWith("ALARM:") && !text.trim().equals("ALARM:2")))
      Arrays.fill(origins, false);
    ScanRun active = run;
    Device motor = drive;
    if (active != null) {
      if (active.cancelled) return;
      // Deviceの受信ロック内からScanRunの送信ロックを取得しない。
      active.faultMessage = text;
      active.cancelled = true;
    }
    if (motor != null && motor.live) {
      try { motor.write("!"); }
      catch (RuntimeException ex) { text += "　ホールド送信失敗 " + ex.getMessage(); }
    }
    data.scan.mark(ScanSamples.EMPTY);
    status(text);
  }

  void connection(boolean motor) {
    task(
        () -> {
          Device old = motor ? drive : sensor;
          if (old != null) {
            if (motor) {
              if (old.live) old.write("\u0018");
              Arrays.fill(origins, false);
              drive = null;
              limitRecoveryHome = false;
            } else {
              sensor = null;
              data.stop();
            }
            old.close();
            return;
          }
          String name = (String) (motor ? drivePort : sensorPort).getSelectedItem();
          if (name == null) throw new IOException("COMポートを選択してください。");
          String other = (String) (motor ? sensorPort : drivePort).getSelectedItem();
          if (name.equals(other)) throw new IOException("同一COMを両機器に指定できません。");
          if (!motor) data.resetStream();
          Device d =
              new Device(
                  name,
                  motor,
                  data,
                  drive,
                  this::fault,
                  prefs.getBoolean("dtr", true),
                  prefs.getBoolean("rts", false));
          try {
            d.identify();
            if (motor) {
              drive = d;
              awaitingResetUnlock = false;
              needsReset = false;
              Arrays.fill(origins, false);
            } else sensor = d;
            status("接続先を確認しました　" + name);
          } catch (Exception ex) {
            d.close();
            throw ex;
          }
        });
  }

  void command(String line) throws Exception {
    Device d = drive;
    if (d == null || !d.live || !d.identified) throw new IOException("GRBL接続を確認してください。");
    d.replies.clear();
    d.write(line + "\n");
    long end = System.nanoTime() + 120_000_000_000L;
    while (System.nanoTime() < end) {
      if (!d.live || !d.identified) throw new IOException("GRBL接続が中断されました。");
      if (manualMotion) checkManualAngles();
      if (closing || (needsReset && !line.equals("$X"))) throw new IOException("リセットが必要です。");
      String s = d.replies.poll();
      if ("ok".equals(s)) return;
      if (s != null && (s.startsWith("error") || s.startsWith("ALARM"))) throw new IOException(s);
      Thread.sleep(5);
    }
    throw new IOException("GRBL応答タイムアウト");
  }

  void idle() throws Exception {
    command("G4 P0.01");
    drive.replies.clear();
    long deadline = System.nanoTime() + 120_000_000_000L;
    while (System.nanoTime() < deadline) {
      drive.write("?");
      Thread.sleep(100);
      if (manualMotion) checkManualAngles();
      if (drive.state.equals("Idle") && drive.coordinateValid) return;
      if (needsReset || closing) throw new IOException("中断");
    }
    throw new IOException("停止確認タイムアウト");
  }

  void check(double[] a) throws IOException {
    if (!limitsReady) throw new IOException("装置設定で各軸の可動範囲を確定してください。");
    for (int j = 0; j < 4; j++)
      if (origins[j] && (a[j] < low[j] || a[j] > high[j]))
        throw new ScanRun.SoftLimit("" + "XYZA".charAt(j) + "軸ソフトリミット　" + a[j]);
  }

  // 自動走査中は装置設定と計画の両方を実測角に適用する。
  void checkMeasuredLimits(ScanPlan activePlan, double[] pose) throws IOException {
    for (int j = 0; j < 2; j++) {
      boolean outsideDevice = origins[j + 2] && (pose[j] < low[j + 2] || pose[j] > high[j + 2]);
      boolean outsidePlan = activePlan != null && (pose[j] < activePlan.low[j] || pose[j] > activePlan.high[j]);
      if (outsideDevice || outsidePlan)
        throw new ScanRun.SoftLimit("ZA".charAt(j) + "軸 IMUソフトリミット " + pose[j] + "°");
    }
  }

  double[] measuredAngles() throws IOException {
    if (sensor == null || !sensor.live) throw new IOException("IMU通信が途切れました。");
    return data.limitPose(drive.coords()[3]);
  }

  boolean manualMotion;
  private double[] recoveryPose;

  private void checkManualAngles() throws IOException {
    double[] pose = measuredAngles();
    if (recoveryPose == null) {
      checkMeasuredLimits(null, pose);
      return;
    }
    for (int j = 0; j < 2; j++) {
      double minimum = low[j + 2], maximum = high[j + 2];
      if (pose[j] >= minimum && pose[j] <= maximum) recoveryPose[j] = pose[j];
      double allowedMin = recoveryPose[j] < minimum ? recoveryPose[j] - tolerance : minimum;
      double allowedMax = recoveryPose[j] > maximum ? recoveryPose[j] + tolerance : maximum;
      if (pose[j] < allowedMin || pose[j] > allowedMax)
        throw new ScanRun.SoftLimit("原点復帰中に" + "ZA".charAt(j) + "軸が許容範囲を超えました。");
    }
  }

  void move(double[] a, double feed) throws Exception {
    move(a, feed, false);
  }

  private void move(double[] a, double feed, boolean recovery) throws Exception {
    double[] endpoint = a.clone();
    double[] pose = null;
    if (sensor != null) {
      pose = measuredAngles();
      double[] previous = drive.coords();
      for (int j = 0; j < 2; j++) endpoint[j + 2] = pose[j] + (a[j + 2] - previous[j + 2]);
    }
    check(endpoint);
    if (recovery) {
      for (int j = 0; j < 4; j++) {
        if (endpoint[j] < low[j] || endpoint[j] > high[j])
          throw new ScanRun.SoftLimit("原点復帰の到達予定位置が" + "XYZA".charAt(j) + "軸の範囲外です。");
      }
    }
    recoveryPose = recovery ? pose : null;
    manualMotion = sensor != null;
    try {
      command("G21 G90 G54");
      command(
        String.format(
            Locale.ROOT, "G01 X%.6f Y%.6f Z%.6f A%.6f F%.3f", a[0], a[1], a[2], a[3], feed));
      idle();
    } catch (Exception ex) {
      if (!manualMotion || closing) throw ex;
      Device motor = drive;
      String result = finishDriveReset(motor, beginDriveReset(motor));
      throw new IOException(ex.getMessage() + "　" + result, ex);
    } finally {
      recoveryPose = null;
      manualMotion = false;
    }
  }

  void jog(int axis, int sign) {
    if (run != null || needsReset) return;
    task(
        () -> {
          double amount = ScanPlan.number(steps[axis].getSelectedItem().toString()) * sign;
          double feed = ScanPlan.number(feeds[axis].getText());
          if (feed <= 0) throw new IOException("送りは正数です。");
          if (!origins[axis] && Math.abs(amount) > 1)
            throw new IOException("原点未確定時は移動量を1以下にしてください。");
          if (!origins[axis]) feed = Math.min(feed, 60);
          double[] a = drive.coords();
          a[axis] += amount;
          move(a, feed);
        });
  }

  private static String feedText(double value) {
    return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
  }

  private void returnToWorkZero() {
    boolean recovering = !allOrigins();
    if (recovering) {
      if (!limitRecoveryHome) return;
      if (JOptionPane.showConfirmDialog(this,
          "停止後の原点は未確定です。表示中のGRBL作業座標を基準に全軸を0へ移動します。\n"
              + "表示座標と装置の位置を確認してから実行してください。",
          "全軸を作業原点へ移動", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE)
          != JOptionPane.OK_OPTION) return;
    }
    boolean recoveryMove = limitRecoveryHome;
    String[] requested = Arrays.stream(feeds).map(JTextField::getText).toArray(String[]::new);
    task(() -> {
      double feed = workZeroFeed(drive.coords(), requested);
      if (feed == 0) {
        status("全軸が作業原点にあります。");
        return;
      }
      move(new double[4], feed, recoveryMove);
    });
  }

  static double workZeroFeed(double[] position, String[] requested) throws IOException {
    double feed = Double.POSITIVE_INFINITY;
    for (int axis = 0; axis < position.length; axis++) {
      if (position[axis] == 0) continue;
      try {
        double value = ScanPlan.number(requested[axis]);
        if (value < 0.001) throw new IllegalArgumentException();
        feed = Math.min(feed, value);
      } catch (IllegalArgumentException ex) {
        throw new IOException("XYZA".charAt(axis) + "軸の手動送りに0.001以上の数値を入力してください。");
      }
    }
    return Double.isInfinite(feed) ? 0 : feed;
  }

  void register(int... axes) {
    if (run != null || needsReset) return;
    task(() -> {
      StringBuilder command = new StringBuilder("G10 L20 P1");
      for (int axis : axes) {
        origins[axis] = false;
        command.append(' ').append("XYZA".charAt(axis)).append('0');
      }
      command("G21 G90 G54");
      command(command.toString());
      drive.coordinateValid = false;
      drive.wco = null;
      idle();
      for (int axis : axes) {
        if (axis == 3) data.resetRollAnchor();
        origins[axis] = true;
      }
      if (allOrigins()) limitRecoveryHome = false;
      status(axes.length == 4 ? "全軸の現在位置を0に登録しました。" : "現在位置を0に登録しました。");
    });
  }

  void imuZero() {
    if (run != null || needsReset) return;
    task(
        () -> {
          if (sensor == null) throw new IOException("IMU接続が必要です。");
          data.scan.requestClock(System.nanoTime());
          sensor.write("?");
          Thread.sleep(150);
          long since = System.nanoTime();
          int moves = 0;
          while (System.nanoTime() - since < 10_000_000_000L) {
            data.scan.healthy();
            double[] p =
                data.scan.stable(since, (long) (window * 1e9), enter);
            if (p == null) {
              Thread.sleep(50);
              continue;
            }
            double zError = -p[0];
            double aError = ScanPlan.angleError(0, p[1]);
            if (Math.abs(zError) > 30 || Math.abs(aError) > 30)
              throw new IOException("Z・Aの実測角が両方とも±30°以内の位置から行ってください。");
            boolean adjustZ = Math.abs(zError) > tolerance;
            boolean adjustA = Math.abs(aError) > tolerance;
            if (!adjustZ && !adjustA) {
              status("Z・Aの実測0°合わせが完了しました。");
              return;
            }
            if (moves == 3) break;
            double[] a = drive.coords();
            if (adjustZ) a[2] += zError;
            if (adjustA) a[3] += aError;
            move(a, imuZeroFeed);
            moves++;
            since = System.nanoTime();
          }
          throw new IOException("実測0°合わせ未達。姿勢を確認してください。");
        });
  }

  private void openPlanChooser() {
    JFileChooser chooser = new JFileChooser(gcodeDirectory.toFile());
    JTextArea details = new JTextArea("G-Codeを選択してください。", 7, 23);
    details.setEditable(false);
    details.setLineWrap(true);
    chooser.setAccessory(new JScrollPane(details));
    chooser.addPropertyChangeListener(JFileChooser.SELECTED_FILE_CHANGED_PROPERTY, event -> {
      if (!(event.getNewValue() instanceof File file) || !file.isFile()) {
        details.setText("G-Codeを選択してください。");
        return;
      }
      try (var lines = Files.lines(file.toPath())) {
        PlanInfo info = PlanInfo.read(lines);
        details.setText(info == null ? "このファイルには計画情報がありません。" : info.preview());
      } catch (IOException | UncheckedIOException | IllegalArgumentException ex) {
        details.setText("計画情報を読み取れません。");
      }
      details.setCaretPosition(0);
    });
    if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
      readPlan(chooser.getSelectedFile().toPath());
  }

  private static Path generatedPlanPath(Path gcodeDirectory, String name) throws IOException {
    if (!name.endsWith(".nc") || name.contains("/") || name.contains("\\")
        || name.chars().anyMatch(Character::isISOControl))
      throw new IOException("G-Codeのファイル名が不正です。");
    Path path = gcodeDirectory.resolve(name);
    if (!gcodeDirectory.equals(path.getParent()))
      throw new IOException("G-Codeのファイル名が不正です。");
    return path;
  }

  private void readLatestPlan() {
    try {
      readPlan(latestPlanPath(gcodeDirectory));
    } catch (IOException | IllegalArgumentException ex) {
      report(ex);
    }
  }

  static Path latestPlanPath(Path gcodeDirectory) throws IOException {
    Path reference = gcodeDirectory.resolve(".latest-plan.txt");
    if (!Files.exists(reference))
      throw new IOException("最新のG-Codeが未登録です。「G-Codeを開く」から選択してください。");
    return generatedPlanPath(gcodeDirectory, Files.readString(reference));
  }

  static Path takeRequestedPlan(Path shared, Path gcodeDirectory) throws IOException {
    Path request = shared.resolve("load-plan");
    if (!Files.exists(request)) return null;
    Path claimed = shared.resolve("load-plan.processing");
    // 読み込み中に次の要求が届いても、そのファイルを削除しない。
    Files.move(request, claimed, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    try {
      var fields = Files.readAllLines(claimed);
      if (fields.size() != 2 || !Files.isSameFile(Path.of(fields.get(0)), gcodeDirectory))
        throw new IOException("このリポジトリのG-Codeを送信してください。");
      return generatedPlanPath(gcodeDirectory, fields.get(1));
    } finally {
      Files.deleteIfExists(claimed);
    }
  }

  private void updatePlanSummary(String source, ScanPlan loaded) {
    PlanInfo info;
    try {
      info = PlanInfo.read(source.lines());
    } catch (IllegalArgumentException ex) {
      info = null;
    }
    var holds = loaded.points.stream().map(point -> point.hold).distinct().limit(2).toList();
    String hold = holds.size() == 1
        ? BigDecimal.valueOf(holds.get(0)).stripTrailingZeros().toPlainString() + " s"
        : "点ごとに異なる";
    String[] values = {
      "AoA範囲 " + (info == null ? "—" : info.aoaRange()),
      "AoS範囲 " + (info == null ? "—" : info.aosRange()),
      "AoA点数 " + (info == null ? "—" : info.aoaPoints()),
      "AoS点数 " + (info == null ? "—" : info.aosPoints()),
      "各点保持 " + hold
    };
    for (int i = 0; i < planSummary.length; i++) {
      planSummary[i].setText(values[i]);
      planSummary[i].setToolTipText(values[i]);
    }
  }

  void readPlan(Path path) {
    if (run != null) return;
    try {
      String source = Files.readString(path).replace("\r\n", "\n").replace('\r', '\n');
      ScanPlan p = ScanPlan.readText(source);
      for (ScanPlan.Point pt : p.points) check(pt.axes);
      plan = p;
      planPath = path;
      planName.setText(path.getFileName().toString());
      planName.setCaretPosition(0);
      planName.setToolTipText(path.toAbsolutePath().toString());
      planText.setText(source);
      planText.setCaretPosition(0);
      planPreview.setPlan(p);
      updatePlanSummary(source, p);
      progress.setMaximum(p.points.size());
      progress.setValue(0);
      showTarget(Double.NaN, Double.NaN);
      status("G-Code読込　" + p.points.size() + "点");
    } catch (Exception ex) {
      report(ex);
    }
  }

  void startRun() {
    if (run != null) {
      run.pause(false);
      return;
    }
    if (busy) return;
    if (!data.recording
        && JOptionPane.showConfirmDialog(this, "計測データを記録していません。記録せずに自動試験を開始しますか？",
            "計測記録なし", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE)
            != JOptionPane.YES_OPTION) return;
    startRun(data.recording);
  }

  void startRun(boolean recording) {
    task(
        () -> {
          if (plan == null || sensor == null || !allOrigins())
            throw new IOException("計画・IMU接続・全軸原点確定が必要です。");
          for (ScanPlan.Point p : plan.points) check(p.axes);
          if (recording) data.prepareScanLog();
          drive.replies.clear();
          ScanRun r =
              new ScanRun(
                  new ScanRun.Link() {
                    public void write(String b) {
                      drive.write(b);
                    }

                    public String readLine() {
                      return drive.replies.poll();
                    }

                    public void clock() {
                      sensor.write("?");
                    }

                    public void status(String s) {
                      AirDataController.this.status(s);
                    }

                    public void checkAxes(double[] a) throws IOException {
                      double[] pose = measuredAngles();
                      check(new double[] {a[0], a[1], pose[0], pose[1]});
                      AirDataController.this.checkMeasuredLimits(plan, pose);
                    }

                    public void checkMeasuredLimits() throws IOException {
                      double[] pose = measuredAngles();
                      double[] position = drive.coords();
                      check(new double[] {position[0], position[1], pose[0], pose[1]});
                      AirDataController.this.checkMeasuredLimits(plan, pose);
                    }

                    public String externalHold(long resumeTime) {
                      Device motor = drive;
                      String state = motor.state;
                      if (motor.stateChangedAt > resumeTime && (state.startsWith("Hold")
                          || (state.startsWith("Door") && !state.equals("Door:3")))) return state;
                      return null;
                    }

                    public void checkResume(long pausedAt) throws IOException {
                      Device motor = drive;
                      if (motor == null || !motor.live || !motor.identified || needsReset
                          || !allOrigins() || !motor.coordinateValid || motor.stateAt <= pausedAt
                          || System.nanoTime() - motor.stateAt > 1_000_000_000L)
                        throw new IOException("GRBLの現在位置・停止応答を確認してください。");
                      if (!Set.of("Idle", "Hold:0", "Door:0").contains(motor.state))
                        throw new IOException("GRBLが再開可能な状態になるまで待ってください：" + motor.state);
                    }

                    public void target(double pitch, double roll) {
                      SwingUtilities.invokeLater(() -> showTarget(pitch, roll));
                    }

                    public void sourceLine(int line, boolean complete) {
                      SwingUtilities.invokeLater(() -> planPreview.showLine(line, complete));
                    }

                    public void progress(int n) {
                      SwingUtilities.invokeLater(() -> progress.setValue(n));
                    }
                  },
                  data,
                  plan,
                  zPlay,
                  aPlay,
                  tolerance,
                  window,
                  correctionFeed,
                  recording);
          r.enter = enter;
          r.leave = leave;
          run = r;
          SwingUtilities.invokeLater(() -> {
            progress.setValue(0);
            planPreview.resetCode();
            showTarget(Double.NaN, Double.NaN);
          });
          try {
            if (resetVerificationPending || needsReset) throw new IOException("GRBLのリセット処理中です。");
            if (recording) saveRunContext("running");
            r.run();
            SwingUtilities.invokeLater(planPreview::finishCode);
            if (recording) saveRunContext("completed");
            String result = r.skipped.isEmpty() ? "全点完了" : "走査終了（" + r.skipped.size() + "点スキップ）";
            status(result + (recording ? "。ログを保存してください。" : "（計測記録なし）。"));
          } catch (Exception ex) {
            abortRun(r, ex);
          } finally {
            data.scan.mark(ScanSamples.EMPTY);
            if (recording) data.stop();
            SwingUtilities.invokeLater(planPreview::clearCurrentLine);
            run = null;
          }
        });
  }

  void abortRun(ScanRun r, Exception ex) {
    r.cancel();
    Device motor = drive;
    String reason = r.faultMessage == null ? ex.getMessage() : r.faultMessage;
    String recovery = beginDriveReset(motor);
    data.scan.mark(ScanSamples.EMPTY);
    if (r.recording) {
      data.stop();
      try { saveRunContext("interrupted: " + reason); }
      catch (IOException logError) { reason += "　走査情報の保存失敗 " + logError.getMessage(); }
    }
    SwingUtilities.invokeLater(() -> {
      progress.setValue(0);
      planPreview.resetCode();
      planPreview.setCompletedPoints(0);
      showTarget(Double.NaN, Double.NaN);
    });
    String result = finishDriveReset(motor, recovery);
    limitRecoveryHome = r.limitStopped && drive == motor && awaitingResetUnlock;
    status("G-Code中止：" + reason + "　" + result);
  }

  private String beginDriveReset(Device motor) {
    limitRecoveryHome = false;
    awaitingResetUnlock = false;
    needsReset = true;
    try {
      motor.resetForIdentification();
      return null;
    } catch (RuntimeException ex) {
      return ex.toString();
    }
  }

  private String finishDriveReset(Device motor, String recovery) {
    if (recovery == null) {
      try {
        motor.identify();
        if (!(motor.state.equals("Idle") || motor.state.startsWith("Alarm")))
          throw new IOException("GRBL状態 " + motor.state);
        awaitingResetUnlock = true;
      } catch (Exception verifyError) {
        recovery = verifyError.toString();
      }
    }
    if (recovery != null) {
      motor.close();
      Arrays.fill(origins, false);
      drive = null;
      return "GRBL停止未確認。装置を確認して再接続してください。 " + recovery;
    }
    return "アンロックしてください。";
  }

  private boolean canUnlock(Device motor) {
    if (motor == null || !motor.live || !motor.identified
        || System.nanoTime() - motor.stateAt >= 1_000_000_000L) return false;
    String state = motor.state;
    return state.startsWith("Alarm") || (awaitingResetUnlock && state.equals("Idle"));
  }

  void showTarget(double pitch, double roll) {
    float[] flow = PanelArt.attitudeFlowAngles((float) pitch, (float) Math.IEEEremainder(roll, 360));
    commandTarget = "指示値　Roll " + degrees(roll) + "　Pitch " + degrees(pitch)
        + "　α " + degrees(flow[0]) + "　β " + degrees(flow[1]);
  }

  private static String degrees(double angle) {
    return Double.isFinite(angle) ? String.format(Locale.ROOT, "%.2f°", angle) : "—";
  }

  void saveRunContext(String outcome) throws IOException {
    Properties values = new Properties();
    values.setProperty("application", "AirDataController 1.0");
    values.setProperty("outcome", outcome);
    run.skipped.forEach((id, reason) -> values.setProperty("skipped.point." + id, reason));
    values.setProperty("gcode", planPath + "\n\n" + planText.getText());
    values.setProperty("limits.low", Arrays.toString(low));
    values.setProperty("limits.high", Arrays.toString(high));
    values.setProperty("origin.confirmed", Arrays.toString(origins));
    values.setProperty("controller.position", Arrays.toString(drive.coords()));
    values.setProperty("imu.tolerance.deg", Double.toString(tolerance));
    values.setProperty("still.window.seconds", Double.toString(window));
    values.setProperty("still.thresholds", enter + "," + leave);
    values.setProperty("backlash.deg", zPlay + "," + aPlay);
    values.setProperty("correction.feed.per.minute", Double.toString(correctionFeed));
    values.setProperty("demo", Boolean.toString(demo));
    values.setProperty("grbl", drive.version);
    values.setProperty("timestamp", java.time.Instant.now().toString());
    try (Writer writer = Files.newBufferedWriter(Paths.get(data.pending + ".run.properties"))) {
      values.store(writer, "AirDataController run context");
    }
  }

  void stopRun() {
    ScanRun active = run;
    if (active != null) {
      needsReset = true;
      status("G-Codeを中止しています。");
      active.cancel();
    }
  }

  void resetDrive() {
    Device motor = drive;
    if (motor == null) return;
    ScanRun active = run;
    if (active != null) active.cancel();
    data.scan.mark(ScanSamples.EMPTY);
    if (resetVerificationPending) return;
    resetVerificationPending = true;
    String error = beginDriveReset(motor);
    if (closing) return;
    status("G-Codeを停止し、GRBLのリセット応答を確認しています。");
    // リセット送信は即時。識別応答の読み取りは進行中の処理と直列化する。
    worker.execute(() -> {
      try {
        if (drive == motor && (!motor.identified || error != null))
          status("リセット　" + finishDriveReset(motor, error));
      } finally {
        resetVerificationPending = false;
      }
    });
  }

  boolean allOrigins() {
    for (boolean o : origins) if (!o) return false;
    return true;
  }

  void refresh() {
    boolean busy = this.busy || resetVerificationPending;
    Device drive = this.drive;
    ScanRun run = this.run;
    if (drive != null && (!drive.live || !drive.identified) && !busy && run == null) {
      drive.close();
      this.drive = drive = null;
      Arrays.fill(origins, false);
      needsReset = true;
      status("GRBL停止未確認。装置を確認し、GRBLの「開く」で再接続してください。");
    }
    if (sensor != null) sensor.partner = drive;
    boolean connected = drive != null && drive.live && drive.identified;
    boolean ready =
        connected
            && drive.coordinateValid
            && System.nanoTime() - drive.stateAt < 1_000_000_000L
            && drive.state.equals("Idle")
            && !needsReset
            && !busy
            && run == null;
    if (connected) {
      try { drive.write("?"); }
      catch (RuntimeException ex) {
        drive.close();
        fault("GRBL状態照会失敗：" + ex.getMessage());
        connected = ready = false;
      }
      if (!busy) drive.replies.clear();
    }
    double[] pos = connected ? drive.coords() : new double[4];
    for (int j = 0; j < 4; j++) {
      coords[j].setText(
          connected
              ? String.format(Locale.ROOT, "%.3f / %s", pos[j], origins[j] ? "確定" : "未確定")
              : "— / 未確定");
      minus[j].setEnabled(ready);
      plus[j].setEnabled(ready);
      zero[j].setEnabled(ready);
    }
    zaAlign.setEnabled(ready && sensor != null && sensor.live);
    zeroAll.setEnabled(ready);
    home.setEnabled(ready && limitsReady && (allOrigins() || limitRecoveryHome));
    driveOpen.setText(drive == null ? "開く" : "閉じる");
    sensorOpen.setText(sensor == null ? "開く" : "閉じる");
    driveOpen.setEnabled(!busy && run == null);
    sensorOpen.setEnabled(!busy && run == null && !data.recording);
    drivePort.setEnabled(drive == null && !busy);
    sensorPort.setEnabled(sensor == null && !busy);
    reset.setEnabled(connected);
    unlock.setEnabled(connected && !busy && run == null && canUnlock(drive));
    play.setEnabled(
        run != null
            ? !run.cancelled && run.paused
            : ready && sensor != null && plan != null && allOrigins());
    pause.setEnabled(run != null && !run.cancelled && !run.paused);
    stop.setEnabled(run != null && !run.cancelled);
    load.setEnabled(!busy);
    latest.setEnabled(!busy);
    settings.setEnabled(!busy);
    record.setEnabled(!busy && sensor != null && !data.recording && data.pending == null && run == null);
    endRecord.setEnabled(!busy && data.recording && run == null);
    save.setEnabled(!busy && !data.recording && data.pending != null);
    Telemetry.View v = data.snapshot(from, to);
    pose.setText(
        String.format(
            Locale.ROOT,
            "%sGRBL %s    IMU Pitch %s / Roll %s    受信 %,d行 / 不正 %,d行    記録 %,d行    |    %s",
            demo ? "【模擬接続】 " : "",
            connected ? drive.state : "未接続",
            degrees(v.current[7]),
            degrees(v.current[8]),
            data.received,
            data.invalid,
            data.written,
            commandTarget));
    progress.setString(
        progress.getValue()
            + " / "
            + progress.getMaximum()
            + " 点（"
            + (int) (progress.getPercentComplete() * 100)
            + "%）");
    monitor.repaint();
    try {
      Files.writeString(shared.resolve("monitor.active"), "active");
      if (!busy) {
        Path requested = takeRequestedPlan(shared, gcodeDirectory);
        if (requested != null) {
          setVisible(true);
          toFront();
          readPlan(requested);
        }
      }
      Path request = shared.resolve("show-monitor");
      if (Files.exists(request)) {
        String s = Files.readString(request);
        if (s.equals("latest") && busy) return;
        Files.delete(request);
        setVisible(true);
        toFront();
        if (s.equals("latest") && !busy) readLatestPlan();
      }
    } catch (IOException | IllegalArgumentException ex) {
      report(ex);
    }
  }

  void settings() {
    JPanel p = new JPanel(new GridLayout(0, 3, 6, 6));
    ArrayList<JTextField> f = new ArrayList<>();
    p.add(new JLabel("軸"));
    p.add(new JLabel("下限"));
    p.add(new JLabel("上限"));
    for (int j = 0; j < 4; j++) {
      p.add(new JLabel("" + "XYZA".charAt(j)));
      for (double n : new double[] {low[j], high[j]}) {
        JTextField t = new JTextField("" + n);
        f.add(t);
        p.add(t);
      }
    }
    String[] names = {
      "到達許容偏差 [°]", "静定窓 [秒]", "静止開始全幅 [°]", "静止解除全幅 [°]", "Z 推定バックラッシュ [°]", "A 推定バックラッシュ [°]",
      "自動試験の微調整 Feedrate [単位/min]", "手動調整の既定送り [単位/min]", "Z・A 実測0°合わせの送り [°/min]"
    };
    double[] values = {tolerance, window, enter, leave, zPlay, aPlay, correctionFeed, manualFeed, imuZeroFeed};
    for (int i = 0; i < names.length; i++) {
      p.add(new JLabel(names[i]));
      JTextField t = new JTextField("" + values[i]);
      f.add(t);
      p.add(t);
      p.add(new JLabel(""));
    }
    JCheckBox dtr = new JCheckBox("DTR", prefs.getBoolean("dtr", true)),
        rts = new JCheckBox("RTS", prefs.getBoolean("rts", false));
    p.add(new JLabel("CNCjs接続設定"));
    p.add(dtr);
    p.add(rts);
    if (JOptionPane.showConfirmDialog(this, p, "装置設定・原点からの可動範囲", JOptionPane.OK_CANCEL_OPTION)
        != JOptionPane.OK_OPTION) return;
    try {
      double[] a = f.stream().mapToDouble(t -> ScanPlan.number(t.getText())).toArray();
      for (int j = 0; j < 4; j++)
        if (a[j * 2] >= a[j * 2 + 1] || a[j * 2] > 0 || a[j * 2 + 1] < 0)
          throw new IOException("軸範囲は原点を含み、下限<上限にしてください。");
      if (a[8] <= 0
          || a[9] < .05
          || a[9] > 2
          || a[10] <= 0
          || a[11] <= a[10]
          || a[12] < 0
          || a[13] < 0
          || a[14] < 0.000001) throw new IOException("静定・補正設定を確認してください。");
      if (a[16] < 0.001)
        throw new IOException("Z・A実測0°合わせの送りは0.001°/min以上にしてください。");
      if (a[15] <= 0) throw new IOException("手動調整の既定送りは正数にしてください。");
      for (int j = 0; j < 4; j++) {
        low[j] = a[j * 2];
        high[j] = a[j * 2 + 1];
        prefs.putDouble("low" + j, low[j]);
        prefs.putDouble("high" + j, high[j]);
      }
      tolerance = a[8];
      window = a[9];
      enter = a[10];
      leave = a[11];
      zPlay = a[12];
      aPlay = a[13];
      correctionFeed = a[14];
      manualFeed = a[15];
      imuZeroFeed = a[16];
      prefs.putDouble("imuZeroFeed", imuZeroFeed);
      prefs.putDouble("manualFeed", manualFeed);
      for (JTextField feed : feeds) feed.setText(feedText(manualFeed));
      prefs.putDouble("correctionFeed", correctionFeed);
      limitsReady = true;
      prefs.putBoolean("limitsReady", true);
      prefs.putBoolean("dtr", dtr.isSelected());
      prefs.putBoolean("rts", rts.isSelected());
      for (int i = 0; i < values.length; i++) prefs.putDouble("control" + i, a[8 + i]);
    } catch (Exception ex) {
      report(ex);
    }
  }

  void startRecording() {
    try {
      LocalDate date = LocalDate.now();
      data.start(false);
      recordingDate = date;
      status("記録開始");
    } catch (IOException ex) {
      report(ex);
    }
  }

  void saveLog() {
    JTextField serial = new JTextField(prefs.get("logSerial", ""), 18);
    JTextField pressure = new JTextField(prefs.get("logPressure", ""), 18);
    JPanel fields = new JPanel(new GridLayout(2, 2, 8, 6));
    fields.add(new JLabel("ピトー管シリアル"));
    fields.add(serial);
    fields.add(new JLabel("基準動圧 [Pa]"));
    fields.add(pressure);
    Object[] options = {"較正用に保存", "保存先を指定", "データ破棄", "キャンセル"};
    while (true) {
      int choice = JOptionPane.showOptionDialog(this, fields, "計測ログの保存",
          JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
      if (choice == 1) {
        saveLogToChosenPath();
        return;
      }
      if (choice == 2) {
        Object[] confirm = {"キャンセル", "破棄する"};
        int answer = JOptionPane.showOptionDialog(this,
            "未保存の計測ログ（" + data.written + "行）を破棄しますか？",
            "計測ログの破棄", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE,
            null, confirm, confirm[0]);
        if (answer != 1) continue;
        task(() -> {
          data.discard();
          status("未保存ログを破棄しました。");
        });
        return;
      }
      if (choice != 0) return;
      try {
        CalibrationLog log = CalibrationLog.create(serial.getText(), pressure.getText(), recordingDate);
        Path target = log.path(projectData);
        if (Files.exists(target))
          throw new IllegalArgumentException("同じシリアル・基準動圧・較正日のログが既にあります。");
        Properties metadata = new Properties();
        metadata.setProperty("pitot.serial", log.serial());
        metadata.setProperty("reference.pressure.pa", log.pressure());
        metadata.setProperty("calibration.date", log.date());
        task(() -> {
          Files.createDirectories(target.getParent());
          data.saveNew(target, metadata);
          prefs.put("logSerial", log.serial());
          prefs.put("logPressure", log.pressure());
          status("較正ログを保存しました　" + target);
        });
        return;
      } catch (IllegalArgumentException ex) {
        JOptionPane.showMessageDialog(this, ex.getMessage(), "計測ログの保存", JOptionPane.WARNING_MESSAGE);
      }
    }
  }

  private void saveLogToChosenPath() {
    Path logs = projectData.resolve("logs");
    JFileChooser f = new JFileChooser(logs.toFile());
    f.setSelectedFile(
        logs.resolve(
            "airdata_"
                + java.time.LocalDateTime.now()
                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
                + ".csv").toFile());
    if (f.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
    Path path = f.getSelectedFile().toPath();
    if (!path.toString().toLowerCase().endsWith(".csv")) path = Paths.get(path + ".csv");
    if (Files.exists(path)
        && JOptionPane.showConfirmDialog(
                this, "既存ファイルを置き換えますか？", "上書き確認", JOptionPane.YES_NO_OPTION)
            != JOptionPane.YES_OPTION) return;
    final Path target = path;
    task(
        () -> {
          data.save(target);
          status("保存しました　" + target);
        });
  }

  void chooseCalibration() throws IOException {
    Path coefficients = projectData.resolve("coefficients");
    SortedMap<String, List<Path>> catalog = Calibration.list(coefficients);
    JComboBox<String> serial = new JComboBox<>(catalog.keySet().toArray(String[]::new));
    JComboBox<String> file = new JComboBox<>();
    Runnable updateFiles = () -> {
      file.removeAllItems();
      String selected = (String) serial.getSelectedItem();
      if (selected != null) {
        for (Path entry : catalog.get(selected)) file.addItem(entry.getFileName().toString());
      }
    };
    serial.addActionListener(event -> updateFiles.run());
    updateFiles.run();

    JPanel fields = new JPanel(new GridLayout(0, 2, 8, 6));
    fields.add(new JLabel("ピトー管シリアル"));
    fields.add(serial);
    fields.add(new JLabel("較正データ"));
    fields.add(file);
    if (catalog.isEmpty()) {
      fields.add(new JLabel("登録済みの較正データがありません。"));
    }
    Object[] options = catalog.isEmpty()
        ? new Object[] {"CSVファイルを指定", "キャンセル"}
        : new Object[] {"読み込む", "CSVファイルを指定", "キャンセル"};
    int choice = JOptionPane.showOptionDialog(this, fields, "較正データの読み込み",
        JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
    Path selected;
    if (!catalog.isEmpty() && choice == 0) {
      selected = catalog.get((String) serial.getSelectedItem()).get(file.getSelectedIndex());
    } else if (choice == (catalog.isEmpty() ? 0 : 1)) {
      JFileChooser chooser = new JFileChooser(coefficients.toFile());
      if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
      selected = chooser.getSelectedFile().toPath();
    } else {
      return;
    }
    calibration = Calibration.load(selected);
    status("較正データを読み込みました　" + calibration.filename);
    monitor.repaint();
  }

  void monitorClick(int x, int y) {
    try {
      if (PanelArt.RAW_TAB.contains(x, y)) {
        active = raw;
        return;
      }
      if (PanelArt.CAL_TAB.contains(x, y)) {
        active = calibrated;
        return;
      }
      if (PanelArt.LOAD.contains(x, y) && active.calibrated) {
        chooseCalibration();
        return;
      }
      if (PanelArt.FILTER.contains(x, y)) {
        String s = JOptionPane.showInputDialog(this, "表示用LPF係数（0 < k ≦ 1）", data.getFilterGain());
        if (s != null) data.setFilterGain(ScanPlan.number(s));
        return;
      }
      for (int j = 5; j < 8; j++)
        if (active.buttons[j].contains(x, y)) {
          String s =
              JOptionPane.showInputDialog(
                  this,
                  "縦軸下限, 上限, 共通開始秒, 終了秒",
                  active.low[j - 5] + "," + active.high[j - 5] + "," + from + "," + to);
          if (s != null) {
            double[] a = Arrays.stream(s.split(",")).mapToDouble(ScanPlan::number).toArray();
            if (a.length != 4 || a[0] >= a[1] || a[2] < -600 || a[3] > 0 || a[2] >= a[3])
              throw new IOException("表示範囲が不正です。");
            active.low[j - 5] = (float) a[0];
            active.high[j - 5] = (float) a[1];
            from = (int) a[2];
            to = (int) a[3];
          }
          return;
        }
    } catch (Exception ex) {
      report(ex);
    }
  }

  private JButton ribbonButton(String title, Runnable action) {
    JButton launch = button(title + "を起動", action);
    launch.setPreferredSize(new Dimension(launch.getPreferredSize().width, 26));
    return launch;
  }

  private void launchApplication(String folder, String script, String title) {
    Path entry = Path.of("..", folder, script).toAbsolutePath().normalize();
    try {
      if (!Files.isRegularFile(entry)) throw new IOException("起動ファイルがありません: " + entry);
      String python = System.getProperty("airdata.python", "python");
      Process process = new ProcessBuilder(python, entry.toString())
          .directory(entry.getParent().toFile())
          .inheritIO()
          .start();
      status(title + "を起動しました。");
      process.onExit().thenAccept(result -> {
        if (result.exitValue() != 0)
          status(title + "がエラー終了しました。Pythonの依存ライブラリを確認してください。");
      });
    } catch (IOException ex) {
      report(ex);
    }
  }

  void generator() {
    try {
      Path heartbeat = shared.resolve("generator.active");
      if (Files.exists(heartbeat)
          && System.currentTimeMillis() - Files.getLastModifiedTime(heartbeat).toMillis() < 4000) {
        Files.writeString(shared.resolve("show-generator"), "show");
        return;
      }
      launchApplication("gcode_generator", "main.py", "G-Code Generator");
    } catch (Exception ex) {
      report(ex);
    }
  }

  void shutdown() {
    if (closing) return;
    closing = true;
    resetDrive();
    worker.shutdownNow();
    if (sensor != null) sensor.close();
    if (drive != null) drive.close();
    data.stop();
    if (data.pending != null) JOptionPane.showMessageDialog(this, "未保存ログを保持しました\n" + data.pending);
    try {
      Files.deleteIfExists(shared.resolve("monitor.active"));
      lock.release();
      lockChannel.close();
    } catch (IOException ex) {
      report(ex);
    }
    dispose();
    System.exit(0);
  }

  public static void main(String[] args) {
    SwingUtilities.invokeLater(
        () -> {
          try {
            MonitorTheme.install();
            new AirDataController(Arrays.asList(args).contains("--demo")).setVisible(true);
          } catch (Exception ex) {
            JOptionPane.showMessageDialog(null, ex.getMessage());
          }
        });
  }
}
