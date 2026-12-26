package ui;

import util.GameSnapshot;

import javax.swing.*;
import java.awt.*;
import java.util.List;

/**
 * 玩家列表面板（服务器与客户端界面共用）：
 * 每位玩家一张卡片——彩色头像（昵称首字）+ 昵称 + 猜测次数 + 状态
 * （ amber 描边=当前回合、金色描边+🏆=赢家、灰化删除线=已淘汰）。
 * 快照为 null 时显示空状态提示。
 */
public class PlayerListPanel extends JPanel {
    private static final long serialVersionUID = 1L;
    private static final int CARD_HEIGHT = 58;

    private final JLabel headerLabel = new JLabel();
    private final JPanel listPanel = new JPanel();
    private String myName;

    public PlayerListPanel() {
        setLayout(new BorderLayout(0, 8));
        setOpaque(false);
        headerLabel.setText("玩家列表");
        headerLabel.setOpaque(false);
        headerLabel.setForeground(Theme.TEXT_DIM);
        headerLabel.setFont(Theme.font(Font.BOLD, 13));
        headerLabel.setBorder(BorderFactory.createEmptyBorder(2, 6, 0, 0));
        add(headerLabel, BorderLayout.NORTH);

        listPanel.setOpaque(false);
        listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));
        JScrollPane scroll = new JScrollPane(listPanel);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setViewportBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        add(scroll, BorderLayout.CENTER);
    }

    /** 列表标题（Bean 属性，可在 IDEA 设计器的属性表中直接修改） */
    public void setHeader(String text) {
        headerLabel.setText(text);
    }

    public String getHeader() {
        return headerLabel.getText();
    }

    /** 设置“我”的昵称（列表中会标注（我）并高亮） */
    public void setMyName(String myName) {
        this.myName = myName;
    }

    /** 依据最新快照重建玩家卡片；snapshot 为 null 时显示空状态 */
    public void updateSnapshot(GameSnapshot snapshot) {
        listPanel.removeAll();
        if (snapshot == null || snapshot.getPlayers().isEmpty()) {
            JLabel empty = new JLabel("暂无玩家加入", SwingConstants.CENTER);
            empty.setOpaque(false);
            empty.setForeground(Theme.TEXT_DIM);
            empty.setFont(Theme.font(Font.PLAIN, 13));
            empty.setAlignmentX(CENTER_ALIGNMENT);
            empty.setBorder(BorderFactory.createEmptyBorder(24, 0, 0, 0));
            listPanel.add(empty);
        } else {
            for (GameSnapshot.PlayerView v : snapshot.getPlayers()) {
                boolean current = v.getName().equals(snapshot.getCurrentPlayer());
                boolean winner = v.getName().equals(snapshot.getWinner());
                PlayerCard card = new PlayerCard(v, current, winner, v.getName().equals(myName));
                listPanel.add(card);
                listPanel.add(Box.createVerticalStrut(6));
            }
        }
        listPanel.revalidate();
        listPanel.repaint();
    }

    /** 单张玩家卡片：完全自绘 */
    private class PlayerCard extends JPanel {
        private static final long serialVersionUID = 1L;
        private final GameSnapshot.PlayerView view;
        private final boolean current;
        private final boolean winner;
        private final boolean mine;

        PlayerCard(GameSnapshot.PlayerView view, boolean current, boolean winner, boolean mine) {
            this.view = view;
            this.current = current;
            this.winner = winner;
            this.mine = mine;
            setOpaque(false);
            setPreferredSize(new Dimension(220, CARD_HEIGHT));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, CARD_HEIGHT));
            setAlignmentX(LEFT_ALIGNMENT);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.antialias(g2);
            int w = getWidth();
            int h = getHeight();
            boolean eliminated = !view.isAlive();

            // 卡片底
            if (eliminated) {
                g2.setColor(Theme.withAlpha(Theme.CARD, 110));
            } else {
                g2.setColor(Theme.CARD);
            }
            g2.fillRoundRect(0, 0, w - 1, h - 1, 14, 14);

            // 状态描边
            if (winner) {
                g2.setColor(Theme.GOLD);
                g2.setStroke(new BasicStroke(1.8f));
                g2.drawRoundRect(1, 1, w - 3, h - 3, 14, 14);
            } else if (current) {
                g2.setColor(Theme.AMBER);
                g2.setStroke(new BasicStroke(1.6f));
                g2.drawRoundRect(1, 1, w - 3, h - 3, 14, 14);
            } else {
                g2.setColor(Theme.CARD_LINE);
                g2.setStroke(new BasicStroke(1f));
                g2.drawRoundRect(0, 0, w - 1, h - 1, 14, 14);
            }

            // 头像圆 + 首字
            Color avatar = Theme.avatarColor(view.getName());
            if (eliminated) avatar = Theme.shade(avatar, -0.5f);
            g2.setColor(avatar);
            g2.fillOval(12, h / 2 - 16, 32, 32);
            g2.setColor(eliminated ? Theme.withAlpha(Color.WHITE, 160) : Color.WHITE);
            g2.setFont(Theme.font(Font.BOLD, 15));
            FontMetrics afm = g2.getFontMetrics();
            String initial = view.getName().substring(0, 1);
            g2.drawString(initial, 12 + (32 - afm.stringWidth(initial)) / 2,
                    h / 2 - 16 + (32 + afm.getAscent() - afm.getDescent()) / 2 - 2);

            // 昵称（我 → 追加标注）
            int textX = 56;
            g2.setFont(Theme.font(eliminated ? Font.PLAIN : Font.BOLD, 14));
            String nameText = view.getName() + (mine ? "（我）" : "");
            g2.setColor(eliminated ? Theme.TEXT_DIM : Theme.TEXT);
            int nameY = h / 2 - 4;
            g2.drawString(nameText, textX, nameY);
            if (eliminated) {
                FontMetrics nfm = g2.getFontMetrics();
                int tw = nfm.stringWidth(nameText);
                g2.setStroke(new BasicStroke(1f));
                g2.drawLine(textX, nameY - 5, textX + tw, nameY - 5);
            }

            // 状态行
            g2.setFont(Theme.font(Font.PLAIN, 11.5f));
            String status;
            Color statusColor;
            if (winner) {
                status = "🏆 本局赢家";
                statusColor = Theme.GOLD;
            } else if (eliminated) {
                status = "💀 已淘汰";
                statusColor = Theme.RED;
            } else if (current) {
                status = "● 轮到他猜测";
                statusColor = Theme.AMBER;
            } else {
                status = "第 " + view.getJoinOrder() + " 位加入";
                statusColor = Theme.TEXT_DIM;
            }
            g2.setColor(statusColor);
            g2.drawString(status, textX, h / 2 + 14);

            // 右侧猜测次数
            g2.setFont(Theme.font(Font.BOLD, 12.5f));
            String countText = "猜 " + view.getGuessCount() + " 次";
            FontMetrics cfm = g2.getFontMetrics();
            g2.setColor(eliminated ? Theme.TEXT_DIM : Theme.SKY);
            g2.drawString(countText, w - 14 - cfm.stringWidth(countText), h / 2 + 2);

            g2.dispose();
        }
    }
}
