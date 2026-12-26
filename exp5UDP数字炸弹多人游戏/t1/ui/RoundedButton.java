package ui;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/**
 * 圆角按钮：五种配色风格，悬停加亮、按下加深、禁用置灰。
 * 完全自绘（背景 + 居中文字），不依赖系统 L&F 的按钮渲染，
 * 因此在 macOS/Windows/Linux 上呈现一致的色彩效果。
 */
public class RoundedButton extends JButton {
    private static final long serialVersionUID = 1L;

    public enum Style { PRIMARY, ACCENT, SUCCESS, DANGER, GHOST }

    private Style style = Style.PRIMARY;
    private boolean hover;

    public RoundedButton() {
        this("", Style.PRIMARY);
    }

    public RoundedButton(String text, Style style) {
        super(text);
        this.style = style;
        setContentAreaFilled(false);
        setBorderPainted(false);
        setFocusPainted(false);
        setOpaque(false);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setFont(Theme.font(Font.BOLD, 14));
        addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
            @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
        });
    }

    public void setStyle(Style style) {
        this.style = style;
        repaint();
    }

    public Style getStyle() {
        return style;
    }

    private Color baseColor() {
        switch (style) {
            case PRIMARY: return Theme.SKY;
            case ACCENT:  return Theme.VIOLET;
            case SUCCESS: return Theme.GREEN;
            case DANGER:  return Theme.RED;
            default:      return Theme.CARD_LINE;
        }
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.antialias(g2);
        int w = getWidth();
        int h = getHeight();
        boolean pressed = getModel().isPressed() || getModel().isArmed();
        boolean enabled = isEnabled();

        Color base = enabled ? baseColor() : Theme.GRAY;
        if (style == Style.GHOST && enabled) {
            // 幽灵按钮：透明底 + 彩色描边
            g2.setColor(Theme.withAlpha(base, hover ? 60 : 26));
            g2.fillRoundRect(0, 0, w - 1, h - 1, 12, 12);
            g2.setColor(Theme.withAlpha(base, hover ? 220 : 150));
            g2.setStroke(new BasicStroke(1.4f));
            g2.drawRoundRect(0, 0, w - 1, h - 1, 12, 12);
        } else {
            Color fill = base;
            if (enabled) {
                if (pressed) fill = Theme.shade(base, -0.18f);
                else if (hover) fill = Theme.shade(base, 0.14f);
            }
            g2.setColor(fill);
            g2.fillRoundRect(0, 0, w - 1, h - 1, 12, 12);
        }

        // 居中文字
        g2.setFont(getFont());
        Color textColor;
        if (!enabled) {
            textColor = Theme.withAlpha(Theme.TEXT, 90);
        } else if (style == Style.GHOST) {
            textColor = Theme.shade(base, 0.4f);
        } else {
            textColor = Color.WHITE;
        }
        g2.setColor(textColor);
        FontMetrics fm = g2.getFontMetrics();
        int tx = (w - fm.stringWidth(getText())) / 2;
        int ty = (h - fm.getHeight()) / 2 + fm.getAscent();
        g2.drawString(getText(), tx, ty);
        g2.dispose();
    }
}
