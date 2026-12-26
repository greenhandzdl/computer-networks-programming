package ui;

import javax.swing.*;
import java.awt.*;
import java.awt.FontMetrics;

/**
 * 胶囊形状态徽章：半透明圆角底 + 圆点 + 文本，用于显示连接状态、服务器状态等。
 * 颜色随状态切换（灰=未连接、绿=正常、琥珀=等待、红=异常）。
 */
public class StatusPill extends JComponent {
    private static final int HEIGHT = 28;
    private String text = "";
    private Color color = Theme.SKY;
    private boolean filled;

    public StatusPill() {
        setOpaque(false);
    }

    public StatusPill(String text, Color color) {
        this();
        setText(text);
        setColor(color);
    }

    public void setText(String text) {
        this.text = text == null ? "" : text;
        updatePreferredSize();
        repaint();
    }

    public void setColor(Color color) {
        this.color = color == null ? Theme.SKY : color;
        repaint();
    }

    /** true=实心底白字（强调），false=半透明底彩字（默认） */
    public void setFilled(boolean filled) {
        this.filled = filled;
        repaint();
    }

    private void updatePreferredSize() {
        FontMetrics fm = getFontMetrics(getFont());
        int w = 34 + (fm.stringWidth(text) > 0 ? fm.stringWidth(text) : 60);
        setPreferredSize(new Dimension(w, HEIGHT));
    }

    @Override
    public Font getFont() {
        Font f = super.getFont();
        return f != null ? f : Theme.font(Font.BOLD, 12.5f);
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.antialias(g2);
        int w = getWidth();
        int h = getHeight();
        int arc = h;
        if (filled) {
            g2.setColor(color);
            g2.fillRoundRect(0, 0, w - 1, h - 1, arc, arc);
        } else {
            g2.setColor(Theme.withAlpha(color, 38));
            g2.fillRoundRect(0, 0, w - 1, h - 1, arc, arc);
            g2.setColor(Theme.withAlpha(color, 150));
            g2.setStroke(new BasicStroke(1.2f));
            g2.drawRoundRect(0, 0, w - 1, h - 1, arc, arc);
        }
        // 左侧圆点
        g2.setColor(filled ? Color.WHITE : color);
        g2.fillOval(12, h / 2 - 4, 8, 8);
        // 文本
        g2.setFont(getFont());
        g2.setColor(filled ? Color.WHITE : Theme.shade(color, 0.35f));
        FontMetrics fm = g2.getFontMetrics();
        int ty = (h - fm.getHeight()) / 2 + fm.getAscent();
        g2.drawString(text, 26, ty);
        g2.dispose();
    }
}
