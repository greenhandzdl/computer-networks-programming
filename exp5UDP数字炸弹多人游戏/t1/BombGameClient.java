import ui.EventLogPane;
import ui.GradientHeader;
import ui.PlayerListPanel;
import ui.RangeDisplay;
import ui.RoundedButton;
import ui.StatusPill;
import ui.Theme;
import util.GameEngine;
import util.GameMessage;
import util.GameSnapshot;
import util.UdpGameClient;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

/**
 * 实验五：UDP“多人在线数字炸弹”客户端（图形界面）。
 *
 * ■ 界面编写方式（同实验二）：
 *   采用 IntelliJ IDEA GUI 设计器（Swing 插件）方式：同目录 BombGameClient.form
 *   通过 bind-to-class="BombGameClient" 绑定到本类，所有界面控件在 .form 中以
 *   binding 字段声明（mainPanel、headerBar、joinBtn、guessBtn……共 25 个绑定）。

 * ■ 单一布局源：
 *   .form 是唯一的布局定义（IDEA 设计器所见即所得，预览与运行完全一致）。
 *   Java 侧只负责：decorate() 应用 ui.Theme 主题、wire() 装配事件监听，
 *   不再用代码重写布局——避免 form 与代码两套布局分叉、预览对不上。
 *   用 javac / run.py 直接运行时没有表单编译器注入字段，构造器会提示改在 IDEA 中运行。

 * ■ 线程模型：
 *   网络收发在 UdpGameClient 的接收线程；所有界面更新经 SwingUtilities.invokeLater
 *   切回 EDT；加入超时看门狗用 Swing Timer（EDT）。
 */
public class BombGameClient {

    // ==================== .form 绑定字段（与 BombGameClient.form 一一对应） ====================
    private JPanel mainPanel;          // 根面板
    private GradientHeader headerBar;  // 顶部渐变标题栏
    private JPanel bodyPanel;          // 中部主体
    private JPanel sidePanel;          // 左侧玩家列表容器
    private PlayerListPanel playerListPanel;
    private JPanel mainCol;            // 中列：状态 + 范围 + 日志
    private JLabel statusBanner;       // 状态横幅
    private RangeDisplay rangeDisplay; // 大号范围显示器
    private JScrollPane logScroll;     // 日志滚动区
    private EventLogPane logPane;      // 彩色事件日志
    private JPanel inputPanel;         // 底部输入区
    private JPanel joinRow;            // 加入行
    private JLabel nickLabel;
    private JTextField nicknameField;
    private JLabel hostLabel;
    private JTextField hostField;
    private JLabel portLabel;
    private JTextField portField;
    private RoundedButton joinBtn;
    private JPanel guessRow;           // 猜测行
    private JLabel guessLabel;
    private JTextField guessField;
    private RoundedButton guessBtn;
    private RoundedButton syncBtn;
    private RoundedButton leaveBtn;

    // ==================== 运行态（不在 .form 中，代码创建） ====================
    private StatusPill connPill;       // 标题栏右侧连接状态徽章

    // ==================== 网络与游戏状态 ====================
    private UdpGameClient transport;
    private volatile boolean joined;
    private volatile String myName;
    private volatile GameSnapshot snapshot;
    private volatile Integer pendingGuessSeq; // 等待 ACK 的猜测序号
    private Timer joinWatchdog;

    private static final String DEFAULT_BANNER = "输入昵称加入游戏 · 轮流猜 1–1000 的数字 · 命中炸弹者淘汰";

    public BombGameClient() {
        if (mainPanel == null) {
            mainPanel = new JPanel(new BorderLayout());
            mainPanel.add(new JLabel("此界面由 IntelliJ IDEA 的 GUI 设计器（BombGameClient.form）生成，请在 IDEA 中运行。", SwingConstants.CENTER), BorderLayout.CENTER);
            return;
        }
        decorate();
        wire();
    }

    /** 供 main() 取根面板放入 JFrame */
    public JPanel getRootPanel() {
        return mainPanel;
    }

    // ==================== 主题装配（两种模式都执行） ====================

    private void decorate() {
        mainPanel.setBackground(Theme.BG);
        bodyPanel.setBackground(Theme.BG);

        headerBar.setTitle("💣 数字炸弹 · 多人互动客户端");
        connPill = new StatusPill("未连接", Theme.GRAY);
        headerBar.setRight(connPill);

        sidePanel.setBackground(Theme.BG);
        sidePanel.setBorder(new EmptyBorder(10, 12, 8, 4));
        sidePanel.setPreferredSize(new Dimension(276, 10));

        mainCol.setBackground(Theme.BG);
        statusBanner.setOpaque(false);
        statusBanner.setFont(Theme.font(Font.BOLD, 15));
        statusBanner.setForeground(Theme.TEXT_DIM);
        statusBanner.setText(DEFAULT_BANNER);

        logScroll.setBorder(new LineBorder(Theme.CARD_LINE, 1, true));
        logScroll.getViewport().setBackground(Theme.FIELD_BG);

        styleLabel(nickLabel);
        styleLabel(hostLabel);
        styleLabel(portLabel);
        styleLabel(guessLabel);
        styleField(nicknameField);
        styleField(hostField);
        styleField(portField);
        styleField(guessField);
        guessField.setFont(Theme.font(Font.BOLD, 16));

        inputPanel.setBackground(Theme.BG);
        inputPanel.setBorder(new EmptyBorder(6, 12, 12, 12));
        joinRow.setOpaque(false);
        guessRow.setOpaque(false);

        joinBtn.setStyle(RoundedButton.Style.SUCCESS);
        joinBtn.setPreferredSize(new Dimension(118, 38));
        guessBtn.setStyle(RoundedButton.Style.PRIMARY);
        guessBtn.setFont(Theme.font(Font.BOLD, 16));
        guessBtn.setPreferredSize(new Dimension(140, 44));
        syncBtn.setStyle(RoundedButton.Style.GHOST);
        syncBtn.setPreferredSize(new Dimension(108, 36));
        leaveBtn.setStyle(RoundedButton.Style.DANGER);
        leaveBtn.setPreferredSize(new Dimension(92, 36));

        joinBtn.setEnabled(true);
        guessBtn.setEnabled(false);
        syncBtn.setEnabled(false);
        leaveBtn.setEnabled(false);
        guessField.setEnabled(false);
    }

    private void styleLabel(JLabel label) {
        label.setOpaque(false);
        label.setForeground(Theme.TEXT_DIM);
        label.setFont(Theme.font(Font.BOLD, 13));
    }

    private void styleField(JTextField field) {
        field.setBackground(Theme.FIELD_BG);
        field.setForeground(Theme.TEXT);
        field.setCaretColor(Theme.TEXT);
        field.setSelectionColor(Theme.INDIGO);
        field.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Theme.CARD_LINE, 1, true),
                new EmptyBorder(7, 10, 7, 10)));
        field.setFont(Theme.font(Font.PLAIN, 14));
    }

    // ==================== 事件装配 ====================

    private void wire() {
        joinBtn.addActionListener(e -> doJoin());
        nicknameField.addActionListener(e -> doJoin());
        guessBtn.addActionListener(e -> doGuess());
        guessField.addActionListener(e -> doGuess()); // 回车即猜
        syncBtn.addActionListener(e -> doSync());
        leaveBtn.addActionListener(e -> doLeave());
    }

    // ==================== 业务动作（EDT） ====================

    private void doJoin() {
        if (joined) return;
        String name = nicknameField.getText().trim();
        String host = hostField.getText().trim();
        String portStr = portField.getText().trim();
        if (name.isEmpty() || host.isEmpty() || portStr.isEmpty()) {
            JOptionPane.showMessageDialog(mainPanel, "请填写昵称、服务器地址与端口", "输入不完整", JOptionPane.WARNING_MESSAGE);
            return;
        }
        int port;
        try {
            port = Integer.parseInt(portStr);
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(mainPanel, "端口号必须是数字", "输入错误", JOptionPane.ERROR_MESSAGE);
            return;
        }
        try {
            transport = new UdpGameClient(host, port);
        } catch (Exception ex) {
            transport = null;
            JOptionPane.showMessageDialog(mainPanel, "无法创建网络客户端：" + ex.getMessage(), "错误", JOptionPane.ERROR_MESSAGE);
            return;
        }
        transport.setMyName(name);
        transport.setHandler(this::onMessage);
        transport.start();
        transport.send(new GameMessage(GameMessage.Command.JOIN, name, ""));
        myName = name;
        joined = false; // 等待 JOIN_OK 确认
        joinBtn.setEnabled(false);
        joinBtn.setText("加入中…");
        connPill.setText("连接中…");
        connPill.setColor(Theme.AMBER);
        logPane.system("正在连接 " + host + ":" + port + " …");

        joinWatchdog = new Timer(3000, e -> {
            if (!joined) {
                logPane.error("连接超时：服务器无响应。请确认服务器已启动、地址与端口正确。");
            }
        });
        joinWatchdog.setRepeats(false);
        joinWatchdog.start();
    }

    private void doGuess() {
        if (!joined || transport == null || pendingGuessSeq != null) return;
        String text = guessField.getText().trim();
        int number;
        try {
            number = Integer.parseInt(text);
        } catch (NumberFormatException ex) {
            logPane.error("请输入有效数字");
            return;
        }
        if (number < GameEngine.MIN_NUMBER || number > GameEngine.MAX_NUMBER) {
            logPane.error("数字必须在 " + GameEngine.MIN_NUMBER + "–" + GameEngine.MAX_NUMBER + " 之间");
            return;
        }
        int seq = transport.nextSeq();
        pendingGuessSeq = seq;
        guessBtn.setEnabled(false);
        transport.sendGuess(number, seq);
        guessField.setText("");
        logPane.myGuess("我 猜 " + number + " …（等待服务器确认）");
    }

    private void doSync() {
        if (transport == null || !joined) return;
        transport.send(new GameMessage(GameMessage.Command.STATE_REQUEST, myName, ""));
        logPane.system("已发送状态同步请求");
    }

    private void doLeave() {
        if (transport != null && joined) {
            transport.send(new GameMessage(GameMessage.Command.LEAVE, myName, ""));
        }
        closeTransport();
        resetToNotJoined();
        connPill.setText("未连接");
        connPill.setColor(Theme.GRAY);
        logPane.system("已退出房间。");
    }

    /** 窗口关闭时调用：通知服务器并释放网络资源 */
    public void shutdown() {
        if (transport != null && joined) {
            transport.send(new GameMessage(GameMessage.Command.LEAVE, myName, ""));
        }
        closeTransport();
    }

    private void closeTransport() {
        if (transport != null) {
            transport.close();
            transport = null;
        }
        if (joinWatchdog != null) {
            joinWatchdog.stop();
            joinWatchdog = null;
        }
    }

    private void resetToNotJoined() {
        joined = false;
        myName = null;
        snapshot = null;
        pendingGuessSeq = null;
        joinBtn.setEnabled(true);
        joinBtn.setText("加入游戏");
        syncBtn.setEnabled(false);
        leaveBtn.setEnabled(false);
        guessField.setEnabled(false);
        guessBtn.setEnabled(false);
        playerListPanel.setMyName(null);
        playerListPanel.updateSnapshot(null);
        rangeDisplay.setSnapshot(null);
        statusBanner.setText(DEFAULT_BANNER);
        statusBanner.setForeground(Theme.TEXT_DIM);
    }

    // ==================== 网络回调（接收线程 → EDT） ====================

    private void onMessage(GameMessage msg) {
        SwingUtilities.invokeLater(() -> handleOnEdt(msg));
    }

    private void handleOnEdt(GameMessage msg) {
        switch (msg.getCommand()) {
            case JOIN_OK:
                if (joinWatchdog != null) joinWatchdog.stop();
                joined = true;
                joinBtn.setText("已加入 ✓");
                connPill.setText("已加入");
                connPill.setColor(Theme.GREEN);
                logPane.join("欢迎加入数字炸弹！轮流猜 1–1000，命中炸弹者淘汰，最后存活者获胜。");
                syncBtn.setEnabled(true);
                leaveBtn.setEnabled(true);
                guessField.setEnabled(true);
                break;
            case JOIN_FAIL:
                if (joinWatchdog != null) joinWatchdog.stop();
                closeTransport();
                resetToNotJoined();
                connPill.setText("加入失败");
                connPill.setColor(Theme.RED);
                logPane.error("加入失败：" + msg.getContent());
                JOptionPane.showMessageDialog(mainPanel, msg.getContent(), "加入失败", JOptionPane.ERROR_MESSAGE);
                break;
            case STATE:
                if (msg.getSnapshot() != null) {
                    snapshot = msg.getSnapshot();
                    refreshFromSnapshot();
                }
                break;
            case GAME_OVER:
                if (msg.getSnapshot() != null) {
                    snapshot = msg.getSnapshot();
                    refreshFromSnapshot();
                    GameSnapshot s = msg.getSnapshot();
                    if (myName != null && myName.equals(s.getWinner())) {
                        logPane.win("🏆 恭喜！你是本局赢家！");
                    } else {
                        logPane.info("本局赢家：" + (s.getWinner() == null ? "无" : s.getWinner()) + "，炸弹是 " + s.getBomb());
                    }
                }
                break;
            case RESULT:
                logResult(msg);
                break;
            case GUESS_ACK:
                onGuessAck(msg);
                break;
            case SYSTEM:
                logPane.system(msg.getContent());
                break;
            default:
                break;
        }
    }

    private void logResult(GameMessage msg) {
        GameSnapshot.Verdict v = msg.getVerdict();
        boolean mine = myName != null && myName.equals(msg.getSender());
        String who = mine ? "我" : msg.getSender();
        String text = who + " 猜 " + msg.getNumber();
        if (v == GameSnapshot.Verdict.TOO_LOW) {
            logPane.tooLow(text + " → 太小了");
        } else if (v == GameSnapshot.Verdict.TOO_HIGH) {
            logPane.tooHigh(text + " → 太大了");
        } else if (v == GameSnapshot.Verdict.BOMB) {
            logPane.bomb(text + " → 💥 命中炸弹！");
        }
    }

    private void onGuessAck(GameMessage msg) {
        Integer pending = pendingGuessSeq;
        if (pending != null && msg.getSeq() == pending) {
            pendingGuessSeq = null;
            if (!msg.isAckOk()) {
                logPane.error("猜测被拒绝：" + msg.getContent());
            }
            refreshGuessControls();
        }
    }

    // ==================== 界面状态刷新（EDT） ====================

    private void refreshFromSnapshot() {
        GameSnapshot s = snapshot;
        if (s == null) return;
        playerListPanel.setMyName(myName);
        playerListPanel.setHeader("玩家列表 · " + s.getPlayers().size() + " 人");
        playerListPanel.updateSnapshot(s);
        rangeDisplay.setSnapshot(s);

        GameSnapshot.PlayerView me = s.findPlayer(myName);
        Color color;
        String text;
        switch (s.getPhase()) {
            case LOBBY:
                color = Theme.AMBER;
                text = "⏳ 等待服务器开始新一局…（已加入 " + s.getPlayers().size() + " 人，至少 2 人）";
                break;
            case PLAYING:
                if (me == null || !me.isAlive()) {
                    color = Theme.RED;
                    text = "💀 你已被淘汰，观战中…";
                } else if (myName != null && myName.equals(s.getCurrentPlayer())) {
                    color = Theme.GREEN;
                    text = "🎯 轮到你了！输入 1–1000 的数字";
                } else {
                    color = Theme.TEXT_DIM;
                    text = "⏳ 等待 " + s.getCurrentPlayer() + " 猜测…";
                }
                break;
            default: // OVER
                color = Theme.GOLD;
                if (myName != null && myName.equals(s.getWinner())) {
                    text = "🏆 你是本局赢家！等待服务器开始新一局…";
                } else {
                    text = "本局结束 · 赢家：" + (s.getWinner() == null ? "无" : s.getWinner()) + " · 炸弹：" + s.getBomb();
                }
                break;
        }
        statusBanner.setText(text);
        statusBanner.setForeground(color);
        refreshGuessControls();
    }

    /** 猜测控件可用性：加入后且存活可输入；仅当前回合且无未确认猜测时可点“猜！” */
    private void refreshGuessControls() {
        GameSnapshot s = snapshot;
        boolean canType = joined && s != null && s.getPhase() == GameSnapshot.Phase.PLAYING;
        boolean myTurn = false;
        if (canType && pendingGuessSeq == null && myName != null) {
            GameSnapshot.PlayerView me = s.findPlayer(myName);
            myTurn = me != null && me.isAlive() && myName.equals(s.getCurrentPlayer());
        }
        if (joined && s != null) {
            GameSnapshot.PlayerView me = s.findPlayer(myName);
            canType = me != null && me.isAlive();
        }
        guessField.setEnabled(canType);
        guessBtn.setEnabled(myTurn);
    }

    // ==================== 程序入口 ====================

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception e) {
                // 使用默认跨平台 L&F
            }
            BombGameClient client = new BombGameClient();
            JFrame frame = new JFrame("💣 数字炸弹 · 多人互动游戏");
            frame.setContentPane(client.getRootPanel());
            frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
            frame.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    client.shutdown(); // 通知服务器后退出
                    frame.dispose();
                    System.exit(0);
                }
            });
            frame.setMinimumSize(new Dimension(900, 640));
            frame.setSize(1020, 720);
            frame.setLocationRelativeTo(null);
            frame.setVisible(true);
        });
    }
}
