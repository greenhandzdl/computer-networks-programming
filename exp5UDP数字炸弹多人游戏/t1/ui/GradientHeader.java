package ui;

import javax.swing.*;
import java.awt.*;

/**
 * 顶部渐变标题栏：靛蓝→紫罗兰对角渐变 + 半透明装饰圆 + 白色标题，
 * 右侧可放置状态徽章（StatusPill）。服务器与客户端界面共用。
 */
public class GradientHeader extends JPanel {
    private final JLabel titleLabel = new JLabel();
    private final JPanel rightPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));

    public GradientHeader() {
        setLayout(new BorderLayout());
        setOpaque(true);
        setBorder(BorderFactory.createEmptyBorder(0, 18, 0, 16));
        setPreferredSize(new Dimension(10, 60));
        titleLabel.setOpaque(false);
        titleLabel.setForeground(Color.WHITE);
        titleLabel.setFont(Theme.font(Font.BOLD, 19));
        rightPanel.setOpaque(false);
        add(titleLabel, BorderLayout.CENTER);
        add(rightPanel, BorderLayout.EAST);
    }

    /** 标题文案（Bean 属性，可在 IDEA 设计器的属性表中直接修改） */
    public void setTitle(String text) {
        titleLabel.setText(text);
    }

    public String getTitle() {
        return titleLabel.getText();
    }

    /** 在标题栏右侧放置组件（如状态徽章） */
    public void setRight(JComponent comp) {
        rightPanel.removeAll();
        if (comp != null) rightPanel.add(comp);
        rightPanel.revalidate();
        rightPanel.repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.antialias(g2);
        int w = getWidth();
        int h = getHeight();
        g2.setPaint(new GradientPaint(0, 0, Theme.INDIGO, w, h, Theme.VIOLET));
        g2.fillRect(0, 0, w, h);
        // 右上半透明装饰圆，增加层次
        g2.setColor(Theme.withAlpha(Color.WHITE, 16));
        g2.fillOval(w - 170, -46, 120, 120);
        g2.fillOval(w - 74, 14, 72, 72);
        g2.setColor(Theme.withAlpha(Color.BLACK, 70));
        g2.fillRect(0, h - 1, w, 1);
        g2.dispose();
        // 注意：不调用 super.paintComponent(g)——JComponent 的默认实现会用不透明背景色
        // 覆盖自绘渐变；子组件（标题、右侧徽章）由 paint() 流程的 paintChildren 绘制，
        // 天然位于渐变之上。
    }
}
