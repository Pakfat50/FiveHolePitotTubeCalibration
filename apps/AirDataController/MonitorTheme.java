import java.awt.*;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicButtonUI;
import javax.swing.plaf.metal.*;

/** Swingの操作部品に計測画面と共通の色と書体を適用する。 */
final class MonitorTheme {
  private static final Color DANGER = new Color(170, 48, 46);

  static void install() throws UnsupportedLookAndFeelException {
    MetalLookAndFeel.setCurrentTheme(new DefaultMetalTheme() {
      protected javax.swing.plaf.ColorUIResource getPrimary1() { return color(PanelArt.ACCENT); }
      protected javax.swing.plaf.ColorUIResource getPrimary2() { return color(PanelArt.GRID); }
      protected javax.swing.plaf.ColorUIResource getPrimary3() { return color(new Color(220, 240, 236)); }
      protected javax.swing.plaf.ColorUIResource getSecondary1() { return color(PanelArt.MUTED); }
      protected javax.swing.plaf.ColorUIResource getSecondary2() { return color(PanelArt.GRID); }
      protected javax.swing.plaf.ColorUIResource getSecondary3() { return color(PanelArt.BG); }
    });
    UIManager.setLookAndFeel(new MetalLookAndFeel());
    var defaults = UIManager.getLookAndFeelDefaults();
    for (Object key : defaults.keySet().toArray()) {
      if (key.toString().endsWith(".font")) {
        defaults.put(key, new javax.swing.plaf.FontUIResource(PanelArt.UI, Font.PLAIN, 14));
      }
    }
    defaults.put("Label.foreground", color(PanelArt.INK));
    defaults.put("ProgressBar.foreground", color(PanelArt.ACCENT));
    defaults.put("ProgressBar.selectionBackground", color(PanelArt.INK));
    defaults.put("ProgressBar.selectionForeground", color(Color.WHITE));
    defaults.put("TabbedPane.selected", color(new Color(220, 240, 236)));
  }

  static JPanel section(String title, JPanel content) {
    JPanel card = new JPanel(new BorderLayout(0, 8)) {
      @Override
      protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 12, 12);
        g.setColor(PanelArt.GRID);
        g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 12, 12);
        g.dispose();
      }
    };
    card.setOpaque(false);
    card.setBorder(new EmptyBorder(12, 14, 12, 14));
    JLabel heading = new JLabel(title);
    heading.setFont(heading.getFont().deriveFont(Font.BOLD, 18f));
    card.add(heading, BorderLayout.NORTH);
    makePanelsTransparent(content);
    card.add(content, BorderLayout.CENTER);
    return card;
  }

  private static void makePanelsTransparent(JPanel panel) {
    panel.setOpaque(false);
    for (Component child : panel.getComponents()) {
      if (child instanceof JPanel nested) makePanelsTransparent(nested);
    }
  }

  private static javax.swing.plaf.ColorUIResource color(Color value) {
    return new javax.swing.plaf.ColorUIResource(value);
  }

  static void button(JButton button, boolean primary, boolean danger) {
    Color accent = danger ? DANGER : primary ? PanelArt.ACCENT : Color.WHITE;
    button.setUI(new BasicButtonUI() {
      @Override
      public void paint(Graphics graphics, JComponent component) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        Color fill = button.isEnabled() ? accent : PanelArt.BG;
        if (button.isEnabled() && button.getModel().isPressed()) fill = fill.darker();
        int width = button.getWidth() - 1;
        int height = button.getHeight() - 1;
        g.setColor(fill);
        g.fillRoundRect(0, 0, width, height, 8, 8);
        g.setColor(button.hasFocus() ? PanelArt.ACCENT : PanelArt.GRID);
        g.drawRoundRect(0, 0, width, height, 8, 8);
        g.dispose();
        super.paint(graphics, component);
      }
    });
    button.setContentAreaFilled(false);
    button.setOpaque(false);
    button.setRolloverEnabled(false);
    button.setBorder(new EmptyBorder(7, 12, 7, 12));
    button.setFont(button.getFont().deriveFont(Font.BOLD));
    button.setForeground(primary || danger ? Color.WHITE : PanelArt.INK);
  }
}
