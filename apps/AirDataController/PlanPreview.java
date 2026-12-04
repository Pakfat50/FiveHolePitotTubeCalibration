import java.awt.*;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.*;
import javax.swing.text.*;

/** G-Codeと、指令値から計算した4軸の予定軌跡を並べる。 */
final class PlanPreview extends JSplitPane {
  private final Timeline timeline = new Timeline();
  private final JTextPane source;
  private final JScrollPane code;
  private int currentLine = -1;
  private int completedOffset;

  PlanPreview(JTextPane source) {
    super(JSplitPane.HORIZONTAL_SPLIT);
    this.source = source;
    source.setEditable(false);
    source.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 15));
    source.setBackground(PanelArt.BG);
    source.setForeground(PanelArt.INK);
    source.setMargin(new Insets(10, 12, 10, 12));
    code = new JScrollPane(source, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
        JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    code.setPreferredSize(new Dimension(520, 420));
    code.setMinimumSize(new Dimension(200, 0));
    code.setBorder(BorderFactory.createLineBorder(PanelArt.GRID));
    setLeftComponent(code);
    setRightComponent(timeline);
    setResizeWeight(.5);
    setContinuousLayout(true);
    setBorder(null);
  }

  void setPlan(ScanPlan plan) {
    resetCode();
    timeline.samples = samples(plan);
    timeline.completedPoints = 0;
    timeline.repaint();
  }

  void resetCode() {
    currentLine = -1;
    completedOffset = 0;
    style(0, source.getDocument().getLength(), PanelArt.INK, PanelArt.BG);
    source.setCaretPosition(0);
    code.getViewport().setViewPosition(new Point());
  }

  void clearCurrentLine() {
    if (currentLine < 0) return;
    styleLine(currentLine, PanelArt.INK, PanelArt.BG);
    currentLine = -1;
  }

  void showLine(int line, boolean complete) {
    Element row = source.getDocument().getDefaultRootElement().getElement(line);
    if (complete) {
      grayThrough(Math.min(row.getEndOffset(), source.getDocument().getLength()));
      currentLine = -1;
      return;
    }
    clearCurrentLine();
    grayThrough(row.getStartOffset());
    currentLine = line;
    styleLine(line, PanelArt.INK, new Color(255, 229, 125));
    try {
      var bounds = source.modelToView2D(source.getDocument().getDefaultRootElement()
          .getElement(line).getStartOffset());
      if (bounds != null) {
        JViewport view = code.getViewport();
        int height = view.getExtentSize().height;
        int y = (int) Math.round(bounds.getCenterY() - height / 2.0);
        view.setViewPosition(new Point(0, Math.max(0, Math.min(y, source.getHeight() - height))));
      }
    } catch (BadLocationException ex) {
      throw new IllegalStateException(ex);
    }
  }

  void finishCode() {
    clearCurrentLine();
    grayThrough(source.getDocument().getLength());
  }

  private void grayThrough(int offset) {
    if (offset <= completedOffset) return;
    style(completedOffset, offset - completedOffset, new Color(112, 121, 130), PanelArt.BG);
    completedOffset = offset;
  }

  private void styleLine(int line, Color foreground, Color background) {
    Element row = source.getDocument().getDefaultRootElement().getElement(line);
    int start = row.getStartOffset(), end = Math.min(source.getDocument().getLength(), row.getEndOffset());
    style(start, end - start, foreground, background);
  }

  private void style(int start, int length, Color foreground, Color background) {
    SimpleAttributeSet attributes = new SimpleAttributeSet();
    StyleConstants.setForeground(attributes, foreground);
    StyleConstants.setBackground(attributes, background);
    source.getStyledDocument().setCharacterAttributes(start, length, attributes, false);
  }

  void setCompletedPoints(int done) {
    if (timeline.completedPoints == done) return;
    timeline.completedPoints = done;
    timeline.repaint();
  }

  // pointは、このサンプルまでの移動・保持が属する較正点（1始まり）。
  record Sample(double time, double[] axes, int point) {}

  static List<Sample> samples(ScanPlan plan) {
    if (plan.points.isEmpty()) return List.of();
    List<Sample> samples = new ArrayList<>();
    double time = 0;
    double[] previous = plan.points.get(0).axes;
    samples.add(new Sample(time, previous, 1));
    for (int index = 0; index < plan.points.size(); index++) {
      ScanPlan.Point point = plan.points.get(index);
      double distance = 0;
      for (int axis = 0; axis < 4; axis++)
        distance = Math.hypot(distance, point.axes[axis] - previous[axis]);
      // 4軸の指令値の合成距離とG94の送りから、加減速を除いた時間を見積もる。
      time += distance / point.feed * 60;
      if (!Double.isFinite(time)) return List.of();
      samples.add(new Sample(time, point.axes, index + 1));
      time += point.hold;
      if (!Double.isFinite(time)) return List.of();
      if (point.hold > 0) samples.add(new Sample(time, point.axes, index + 1));
      previous = point.axes;
    }
    return samples;
  }

  private static final class Timeline extends JPanel {
    private static final String[] LABELS = {"ロール (A) [°]", "ピッチ (Z) [°]", "X [mm]", "Y [mm]"};
    private static final int[] AXES = {3, 2, 0, 1};
    private static final Color PLANNED = new Color(136, 153, 165);
    private static final String TIME_LABEL = "経過時間 [s]（第1点到達から・概算）";
    private List<Sample> samples = List.of();
    private int completedPoints;

    Timeline() {
      setBackground(PanelArt.BG);
      setBorder(BorderFactory.createLineBorder(PanelArt.GRID));
      setPreferredSize(new Dimension(520, 420));
      setMinimumSize(new Dimension(320, 0));
      setToolTipText("G-Codeの送りと保持時間から算出。加減速、静定待ち、微調整は含みません。");
    }

    @Override protected void paintComponent(Graphics graphics) {
      super.paintComponent(graphics);
      Graphics2D g = (Graphics2D) graphics.create();
      try {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(PanelArt.INK);
        g.setFont(getFont().deriveFont(Font.BOLD));
        g.drawString("指令軌跡（予定）", 12, 22);
        g.setFont(getFont().deriveFont(Font.PLAIN, 12f));
        if (samples.isEmpty()) {
          g.setColor(PanelArt.MUTED);
          g.drawString("表示できる指令軌跡がありません。", 12, 46);
          return;
        }
        legend(g, getWidth() - 138, "完了", PanelArt.ACCENT);
        legend(g, getWidth() - 73, "未完了", PLANNED);
        int left = 73, right = getWidth() - 18;
        int rowHeight = (getHeight() - 72) / 4;
        if (rowHeight < 25 || right <= left) return;
        double total = samples.get(samples.size() - 1).time();
        if (total == 0) total = 1;
        int ticks = right - left < 420 ? 4 : 5;
        for (int row = 0; row < AXES.length; row++) {
          int top = 31 + row * rowHeight;
          drawAxis(g, row, left, right, top, top + rowHeight - 2, total, ticks);
        }
        g.setColor(PanelArt.MUTED);
        int bottom = 31 + AXES.length * rowHeight;
        for (int tick = 0; tick <= ticks; tick++) {
          int x = left + (right - left) * tick / ticks;
          String value = number(total * ((double) tick / ticks));
          int offset = g.getFontMetrics().stringWidth(value) / 2;
          g.drawString(value, Math.min(x - offset, getWidth() - 2 * offset - 4), bottom + 13);
        }
        g.drawString(TIME_LABEL,
            (left + right - g.getFontMetrics().stringWidth(TIME_LABEL)) / 2, bottom + 32);
      } finally {
        g.dispose();
      }
    }

    private void drawAxis(Graphics2D g, int row, int left, int right, int top, int bottom,
                          double duration, int ticks) {
      int axis = AXES[row];
      double low = samples.get(0).axes()[axis], high = low;
      for (Sample sample : samples) {
        low = Math.min(low, sample.axes()[axis]);
        high = Math.max(high, sample.axes()[axis]);
      }
      double middle = low * .5 + high * .5;
      double halfRange = high * .5 - low * .5;
      if (halfRange == 0) halfRange = Math.max(1, Math.abs(middle) * .05);
      int plotTop = top + 19;
      g.setColor(PanelArt.INK);
      g.drawString(LABELS[row], left, top + 13);
      g.setColor(Color.WHITE);
      g.fillRect(left, plotTop, right - left, bottom - plotTop);
      g.setColor(PanelArt.GRID);
      for (int tick = 0; tick <= ticks; tick++) {
        int x = left + (right - left) * tick / ticks;
        g.drawLine(x, plotTop, x, bottom);
      }
      int center = (plotTop + bottom) / 2;
      g.drawLine(left, center, right, center);
      g.drawRect(left, plotTop, right - left, bottom - plotTop);
      g.setColor(PanelArt.MUTED);
      drawTick(g, number(high == low ? middle + halfRange : high), left, plotTop + 7);
      if (bottom - plotTop >= 25)
        drawTick(g, number(low == high ? middle - halfRange : low), left, bottom);
      Path2D line = new Path2D.Double();
      Path2D complete = new Path2D.Double();
      for (int index = 0; index < samples.size(); index++) {
        Sample sample = samples.get(index);
        double x = left + (sample.time() / duration) * (right - left);
        double offset = (sample.axes()[axis] * .5 - middle * .5) / halfRange * 2;
        double y = (plotTop + bottom) * .5 - offset * (bottom - plotTop) * .5;
        if (index == 0) {
          line.moveTo(x, y);
          complete.moveTo(x, y);
        } else {
          line.lineTo(x, y);
          if (sample.point() <= completedPoints) complete.lineTo(x, y);
        }
      }
      g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
      g.setColor(PLANNED);
      g.draw(line);
      if (completedPoints > 0) {
        g.setColor(PanelArt.ACCENT);
        g.draw(complete);
      }
      if (samples.get(samples.size() - 1).time() == 0) {
        g.fillOval(left - 2, (int) line.getCurrentPoint().getY() - 2, 5, 5);
      }
      g.setStroke(new BasicStroke());
    }

    private static void legend(Graphics2D g, int x, String text, Color color) {
      g.setColor(color);
      g.fillRect(x, 16, 15, 3);
      g.setColor(PanelArt.MUTED);
      g.drawString(text, x + 19, 22);
    }

    private static void drawTick(Graphics2D g, String value, int left, int baseline) {
      g.drawString(value, left - 7 - g.getFontMetrics().stringWidth(value), baseline);
    }

    private static String number(double value) {
      return String.format(Locale.ROOT, "%.4g", value)
          .replaceFirst("(\\.\\d*?[1-9])0+(e|$)", "$1$2")
          .replaceFirst("\\.0+(e|$)", "$1");
    }
  }
}
