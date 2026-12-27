package ui;

import java.awt.Color;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JTextField;
import utils.game.GameRules;
import utils.game.Texts;
import utils.protocol.GameSnapshot;

/**
 * 客户端的“屏幕”：所有界面刷新都走这里，网络状态机只管往里塞数据。
 *
 * 这样 BombGameClient 只剩三件事——连接、选房间、玩一局；
 * 界面长什么样、横幅说什么、什么时候禁用输入，全看这一个类。
 *
 * 约定：所有方法都在 EDT 上调用（网络回调由客户端 invokeLater 转过来）。
 */
public final class ClientView {

    private final StatusPill connPill;
    private final PlayerListPanel playerListPanel;
    private final RangeDisplay rangeDisplay;
    private final EventLogPane logPane;
    private final JLabel statusBanner;
    private final RoundedButton guessBtn;
    private final RoundedButton syncBtn;
    private final RoundedButton leaveBtn;
    private final JTextField guessField;
    private final String defaultBanner;
    private final GameRules rules;

    public ClientView(StatusPill connPill, PlayerListPanel playerListPanel, RangeDisplay rangeDisplay,
                      EventLogPane logPane, JLabel statusBanner, RoundedButton guessBtn,
                      RoundedButton syncBtn, RoundedButton leaveBtn, JTextField guessField,
                      String defaultBanner, GameRules rules) {
        this.connPill = connPill;
        this.playerListPanel = playerListPanel;
        this.rangeDisplay = rangeDisplay;
        this.logPane = logPane;
        this.statusBanner = statusBanner;
        this.guessBtn = guessBtn;
        this.syncBtn = syncBtn;
        this.leaveBtn = leaveBtn;
        this.guessField = guessField;
        this.defaultBanner = defaultBanner;
        this.rules = rules == null ? GameRules.standard() : rules;
    }

    /** 顶栏连接徽章 */
    public void setConnection(String text, Color color) {
        connPill.setText(text);
        connPill.setColor(color);
    }

    /** 回到“还没加入任何房间”的画面：清空列表与范围，禁用猜测与同步 */
    public void resetToIdle() {
        playerListPanel.setMyName(null);
        playerListPanel.updateSnapshot(null);
        rangeDisplay.setSnapshot(null);
        statusBanner.setText(defaultBanner);
        statusBanner.setForeground(Theme.TEXT_DIM);
        guessField.setEnabled(false);
        guessBtn.setEnabled(false);
        syncBtn.setEnabled(false);
        leaveBtn.setEnabled(false);
    }

    /** 已加入房间：允许请求同步与离开（能不能猜由 {@link #setGuessEnabled} 决定） */
    public void setInRoom(boolean inRoom) {
        syncBtn.setEnabled(inRoom);
        leaveBtn.setEnabled(inRoom);
        if (!inRoom) {
            guessField.setEnabled(false);
            guessBtn.setEnabled(false);
        }
    }

    /** 是否允许输入猜测（对局中且存活）与点击【猜】（轮到自己且没有未确认的猜测） */
    public void setGuessEnabled(boolean canType, boolean canClick) {
        guessField.setEnabled(canType);
        guessBtn.setEnabled(canClick);
    }

    /** 显示一局快照：玩家列表、范围显示器、横幅文案 */
    public void showSnapshot(GameSnapshot s, String myName) {
        if (s == null) {
            return;
        }
        playerListPanel.setMyName(myName);
        playerListPanel.setHeader("玩家列表 · " + s.getPlayers().size() + " 人");
        playerListPanel.updateSnapshot(s);
        rangeDisplay.setSnapshot(s);
        statusBanner.setText(bannerText(s, myName, rules));
        statusBanner.setForeground(bannerColor(s, myName));
    }

    /** 日志面板（网络状态机也要往里写，所以对外暴露） */
    public EventLogPane log() {
        return logPane;
    }

    /** 需要用户确认的错误提示 */
    public void error(String title, String message) {
        JOptionPane.showMessageDialog(logPane, message, title, JOptionPane.ERROR_MESSAGE);
    }

    /** 警告提示（连接超时之类，语气比错误轻） */
    public void warn(String title, String message) {
        JOptionPane.showMessageDialog(logPane, message, title, JOptionPane.WARNING_MESSAGE);
    }

    // ==================== 文案 ====================

    /**
     * 横幅文案：开局由服务器自动进行（人数够了倒计时开局、本局结束自动续下一局），
     * 所以这里只报“还差什么/几秒后开始”，不再出现需要人点按钮的措辞。
     */
    private static String bannerText(GameSnapshot s, String myName, GameRules rules) {
        Integer startsIn = s.getStartsInSeconds();
        switch (s.getPhase()) {
            case LOBBY:
                if (startsIn != null) {
                    return "⏳ " + startsIn + " 秒后自动开始…（已加入 " + s.getPlayers().size() + " 人）";
                }
                return "⏳ 等待玩家加入…（已加入 " + s.getPlayers().size() + " 人，至少 2 人）";
            case PLAYING:
                GameSnapshot.PlayerView me = s.findPlayer(myName);
                if (me == null || !me.isAlive()) {
                    return "💀 你已被淘汰，观战中…";
                }
                if (myName != null && myName.equals(s.getCurrentPlayer())) {
                    return Texts.bannerTurn(rules);
                }
                return "⏳ 等待 " + s.getCurrentPlayer() + " 猜测…";
            default: // OVER
                String next = startsIn != null ? " · " + startsIn + " 秒后自动开始下一局" : " · 即将开始下一局…";
                if (myName != null && myName.equals(s.getWinner())) {
                    return "🏆 你是本局赢家！" + next;
                }
                return "本局结束 · 赢家：" + (s.getWinner() == null ? "无" : s.getWinner())
                        + " · 炸弹：" + s.getBomb() + next;
        }
    }

    private static Color bannerColor(GameSnapshot s, String myName) {
        switch (s.getPhase()) {
            case LOBBY:
                return Theme.AMBER;
            case PLAYING:
                GameSnapshot.PlayerView me = s.findPlayer(myName);
                if (me == null || !me.isAlive()) {
                    return Theme.RED;
                }
                return (myName != null && myName.equals(s.getCurrentPlayer())) ? Theme.GREEN : Theme.TEXT_DIM;
            default:
                return Theme.GOLD;
        }
    }
}
