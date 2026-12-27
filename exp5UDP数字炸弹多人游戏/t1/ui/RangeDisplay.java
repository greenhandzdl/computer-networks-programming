package ui;

import java.awt.*;
import javax.swing.*;
import utils.protocol.GameSnapshot;

/**
 * 大号范围显示器（客户端核心视觉组件）：
 * - 大堂：显示 1–1000 全范围 + “等待开局”；
 * - 对局：用大字号显示当前可猜测区间，并随公开反馈（太大/太小）实时收窄，
 *   底部滑轨以发光线段标出已知窗口，直观呈现“炸弹在哪里”；
 * - 结束：红色揭示炸弹数字，金色显示赢家，滑轨标出炸弹位置。
 */
public class RangeDisplay extends JPanel {
    private static final long serialVersionUID = 1L;

    private GameSnapshot snapshot;
    private String myName;

    public RangeDisplay() {
        setOpaque(false);
        setPreferredSize(new Dimension(10, 168));
    }

    public void setSnapshot(GameSnapshot snapshot) {
        this.snapshot = snapshot;
        repaint();
    }

    public void setMyName(String myName) {
        this.myName = myName;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.antialias(g2);
        int w = getWidth();
        int h = getHeight();
        int cx = w / 2;

        GameSnapshot.Phase phase = snapshot == null ? GameSnapshot.Phase.LOBBY : snapshot.getPhase();

        if (phase == GameSnapshot.Phase.OVER && snapshot.getBomb() != null) {
            paintGameOver(g2, w, h, cx);
        } else {
            paintPlaying(g2, w, h, cx, phase);
        }
        g2.dispose();
    }

    /** 对局中 / 大堂：大字号范围 + 底部滑轨窗口 */
    private void paintPlaying(Graphics2D g2, int w, int h, int cx, GameSnapshot.Phase phase) {
        int lo = snapshot == null ? GameEngine_MIN : snapshot.getLowHint();
        int hi = snapshot == null ? GameEngine_MAX : snapshot.getHighHint();

        // 标题
        g2.setFont(Theme.font(Font.PLAIN, 13));
        g2.setColor(Theme.TEXT_DIM);
        String title = phase == GameSnapshot.Phase.PLAYING ? "当前可能范围（由公开反馈推算）" : "数字范围 · 等待服务器开局";
        drawCentered(g2, title, cx, 26);

        // 大数字范围
        g2.setFont(Theme.font(Font.BOLD, 42));
        g2.setColor(Theme.SKY);
        drawCentered(g2, lo + "  –  " + hi, cx, 78);

        // 滑轨：1–1000 全量轨道 + 已知窗口高亮
        int trackX = 36;
        int trackW = w - 72;
        int trackY = h - 34;
        g2.setColor(Theme.withAlpha(Theme.CARD_LINE, 160));
        g2.fillRoundRect(trackX, trackY, trackW, 10, 10, 10);

        float x1 = trackX + trackW * (lo - 1) / 1000f;
        float x2 = trackX + trackW * hi / 1000f;
        if (x2 - x1 < 6) x2 = x1 + 6;
        g2.setPaint(new GradientPaint(x1, 0, Theme.SKY, x2, 0, Theme.VIOLET));
        g2.fillRoundRect((int) x1, trackY - 2, (int) (x2 - x1), 14, 14, 14);

        // 轨道两端刻度
        g2.setFont(Theme.font(Font.PLAIN, 11));
        g2.setColor(Theme.TEXT_DIM);
        g2.drawString("1", trackX - 4, trackY + 30);
        String max = "1000";
        g2.drawString(max, trackX + trackW - g2.getFontMetrics().stringWidth(max) + 4, trackY + 30);
    }

    /** 结束：揭示炸弹 + 赢家 */
    private void paintGameOver(Graphics2D g2, int w, int h, int cx) {
        int bomb = snapshot.getBomb();
        g2.setFont(Theme.font(Font.PLAIN, 13));
        g2.setColor(Theme.TEXT_DIM);
        drawCentered(g2, "第 " + snapshot.getRoundNumber() + " 局结束 · 炸弹揭晓", cx, 26);

        g2.setFont(Theme.font(Font.BOLD, 42));
        g2.setColor(Theme.RED);
        drawCentered(g2, "💣 " + bomb, cx, 78);

        g2.setFont(Theme.font(Font.BOLD, 16));
        g2.setColor(Theme.GOLD);
        String winner = snapshot.getWinner() == null ? "本局无人获胜" : "🏆 赢家：" + snapshot.getWinner();
        drawCentered(g2, winner, cx, 108);

        // 滑轨：全量轨道 + 炸弹位置红点
        int trackX = 36;
        int trackW = w - 72;
        int trackY = h - 34;
        g2.setColor(Theme.withAlpha(Theme.CARD_LINE, 160));
        g2.fillRoundRect(trackX, trackY, trackW, 10, 10, 10);
        float bx = trackX + trackW * (bomb - 1) / 999f;
        g2.setColor(Theme.RED);
        g2.fillOval((int) bx - 7, trackY - 2, 14, 14);
        g2.setColor(Theme.withAlpha(Color.WHITE, 200));
        g2.fillOval((int) bx - 3, trackY + 2, 6, 6);
    }

    private void drawCentered(Graphics2D g2, String text, int cx, int y) {
        FontMetrics fm = g2.getFontMetrics();
        g2.drawString(text, cx - fm.stringWidth(text) / 2, y);
    }

    private static final int GameEngine_MIN = 1;
    private static final int GameEngine_MAX = 1000;
}
