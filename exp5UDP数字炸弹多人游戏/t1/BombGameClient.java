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

 * ■ 双模式说明（工程化）：
 *   - 在 IDEA 中编译运行：GUI 设计器把 .form 编译进类（构造前完成字段注入），
 *     buildUiIfAbsent() 检测到字段非空即跳过；
 *   - 用 javac / run.py 编译运行：没有设计器注入，绑定字段为 null，
 *     buildUiIfAbsent() 以与 .form 相同的结构用代码重建界面（GridBag 对应 Grid 布局）。
 *   两种模式均应用 ui.Theme 主题、装配相同的监听器，视觉一致。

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
        buildUiIfAbsent(); // javac 模式下以代码重建 .form 界面
        decorate();        // 应用主题（两种模式都执行）
        wire();            // 装配事件监听
    }

    /** 供 main() 取根面板放入 JFrame */
    public JPanel getRootPanel() {
        return mainPanel;
    }

    // ==================== 界面构建（javac 回退模式） ====================

    /**
     * IDEA 设计器编译时字段已被 .form 注入，直接返回；
     * javac 编译时字段为 null，按 .form 的相同结构（Grid 布局 → GridBag 等价实现）重建。
     */
    private void buildUiIfAbsent() {
        if (mainPanel != null) {
            return;
        }

        // -- 顶部：渐变标题栏 --
        headerBar = new GradientHeader();

        // -- 中部：左侧玩家列表 + 中列（状态/范围/日志） --
        playerListPanel = new PlayerListPanel();
        sidePanel = new JPanel(new GridBagLayout());
        GridBagConstraints spg = new GridBagConstraints();
        spg.gridx = 0;
        spg.gridy = 0;
        spg.weightx = 1;
        spg.weighty = 1;
        spg.fill = GridBagConstraints.BOTH; // 填满侧栏（默认 NONE 会收缩为 preferred 并居中）
        sidePanel.add(playerListPanel, spg);

        statusBanner = new JLabel(DEFAULT_BANNER);
        rangeDisplay = new RangeDisplay();
        logPane = new EventLogPane();
        logScroll = new JScrollPane(logPane);
        logScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);

        mainCol = new JPanel(new GridBagLayout());
        GridBagConstraints g = new GridBagConstraints();
        g.gridx = 0;
        g.weightx = 1;
        g.fill = GridBagConstraints.HORIZONTAL;
        g.insets = new Insets(12, 14, 4, 14);
        g.gridy = 0;
        mainCol.add(statusBanner, g);
        g.insets = new Insets(0, 14, 6, 14);
        g.gridy = 1;
        mainCol.add(rangeDisplay, g);
        g.insets = new Insets(0, 14, 10, 14);
        g.gridy = 2;
        g.fill = GridBagConstraints.BOTH;
        g.weighty = 1;
        mainCol.add(logScroll, g);

        bodyPanel = new JPanel(new GridBagLayout());
        GridBagConstraints bg = new GridBagConstraints();
        bg.gridx = 0;
        bg.gridy = 0;
        bg.weighty = 1;
        bg.fill = GridBagConstraints.BOTH;
        bg.insets = new Insets(0, 0, 0, 0);
        bodyPanel.add(sidePanel, bg);
        bg.gridx = 1;
        bg.weightx = 1;
        bodyPanel.add(mainCol, bg);

        // -- 底部：加入行 + 猜测行 --
        nickLabel = new JLabel("昵称");
        nicknameField = new JTextField();
        hostLabel = new JLabel("服务器");
        hostField = new JTextField("localhost");
        portLabel = new JLabel("端口");
        portField = new JTextField("9900");
        joinBtn = new RoundedButton("加入游戏", RoundedButton.Style.SUCCESS);
        joinRow = buildRow(nickLabel, nicknameField, hostLabel, hostField, portLabel, portField, joinBtn);

        guessLabel = new JLabel("猜测数字");
        guessField = new JTextField();
        guessBtn = new RoundedButton("猜！", RoundedButton.Style.PRIMARY);
        syncBtn = new RoundedButton("同步状态", RoundedButton.Style.GHOST);
        leaveBtn = new RoundedButton("退出", RoundedButton.Style.DANGER);
        guessRow = buildRow(guessLabel, guessField, guessBtn, syncBtn, leaveBtn);

        inputPanel = new JPanel(new GridBagLayout());
        GridBagConstraints ig = new GridBagConstraints();
        ig.gridx = 0;
        ig.weightx = 1;
        ig.fill = GridBagConstraints.HORIZONTAL;
        ig.gridy = 0;
        inputPanel.add(joinRow, ig);
        ig.gridy = 1;
        inputPanel.add(guessRow, ig);

        // -- 根面板 --
        mainPanel = new JPanel(new GridBagLayout());
        GridBagConstraints rg = new GridBagConstraints();
        rg.gridx = 0;
        rg.weightx = 1;
        rg.fill = GridBagConstraints.HORIZONTAL;
        rg.gridy = 0;
        mainPanel.add(headerBar, rg);
        rg.gridy = 1;
        rg.fill = GridBagConstraints.BOTH;
        rg.weighty = 1;
        mainPanel.add(bodyPanel, rg);
        rg.gridy = 2;
        rg.fill = GridBagConstraints.HORIZONTAL;
        rg.weighty = 0;
        mainPanel.add(inputPanel, rg);
    }

    /** 底部一行控件的通用装配（标签权重 0、输入框权重 1 拉伸、按钮权重 0） */
    private JPanel buildRow(JComponent... comps) {
        JPanel row = new JPanel(new GridBagLayout());
        GridBagConstraints g = new GridBagConstraints();
        g.gridy = 0;
        g.insets = new Insets(3, 0, 3, 8);
        for (int i = 0; i < comps.length; i++) {
            g.gridx = i;
            boolean stretch = comps[i] instanceof JTextField;
            g.weightx = stretch ? 1 : 0;
            g.fill = stretch ? GridBagConstraints.HORIZONTAL : GridBagConstraints.NONE;
            row.add(comps[i], g);
        }
        return row;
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
