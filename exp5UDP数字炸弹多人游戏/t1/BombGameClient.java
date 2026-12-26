import ui.EventLogPane;
import ui.GradientHeader;
import ui.PlayerListPanel;
import ui.RoomChooserDialog;
import ui.RangeDisplay;
import ui.RoundedButton;
import ui.StatusPill;
import ui.Theme;
import utils.GameEngine;
import utils.GameMessage;
import utils.GameSnapshot;
import utils.ClientTransport;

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
    private ClientTransport transport;   // 具体实现由 configure.PROTOCOL 决定
    private volatile boolean joined;
    private volatile String myName;
    private volatile GameSnapshot snapshot;
    private volatile Integer pendingGuessSeq; // 等待 ACK 的猜测序号
    private volatile boolean joining;         // 正在等待 JOIN_OK（防重复点击/重复加入）
    private int session;                      // 会话代号：关闭/新建连接时递增，用于丢弃迟到报文
    private String currentRoom;                // 当前所在房间号（不在房间里为 null）
    private RoomChooserDialog roomDialog;      // 房间选择对话框（大厅里显示）
    private Timer joinWatchdog;

    // STATE 是全量快照广播（每次有效猜测都会推给所有人）。若逐条排队到 EDT，
    // 多人连点就能把事件队列灌满、界面卡死；因此只保留最新一份待渲染快照，
    // 队列里最多一个渲染任务——保证最终一致，且队列长度恒定。
    private final java.util.concurrent.atomic.AtomicReference<GameSnapshot> pendingSnapshot
            = new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicBoolean renderQueued
            = new java.util.concurrent.atomic.AtomicBoolean(false);

    /** 横幅里的范围文案取自当前规则，改规则后自动跟随 */
    private static final String DEFAULT_BANNER =
            "输入昵称加入游戏 · 轮流猜 " + configure.RULES.minNumber + "–" + configure.RULES.maxNumber
                    + " 的数字 · 命中炸弹者淘汰";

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
        // 静态配色（背景 / 前景 / 按钮风格）与文案全部定义在 BombGameClient.form 中，
        // 想改颜色或标题直接在 IDEA 设计器里改即可；这里只处理表单表达不了的运行时样式
        // （字体、边框、内边距、尺寸）与动态状态。

        connPill = new StatusPill("未连接", Theme.GRAY);
        headerBar.setRight(connPill);

        sidePanel.setBorder(new EmptyBorder(10, 12, 8, 4));
        sidePanel.setPreferredSize(new Dimension(276, 10));

        statusBanner.setOpaque(false);
        statusBanner.setFont(Theme.font(Font.BOLD, 15));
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

        inputPanel.setBorder(new EmptyBorder(6, 12, 12, 12));
        joinRow.setOpaque(false);
        guessRow.setOpaque(false);

        joinBtn.setPreferredSize(new Dimension(118, 38));
        guessBtn.setFont(Theme.font(Font.BOLD, 16));
        guessBtn.setPreferredSize(new Dimension(140, 44));
        syncBtn.setPreferredSize(new Dimension(108, 36));
        leaveBtn.setPreferredSize(new Dimension(92, 36));

        joinBtn.setEnabled(true);
        guessBtn.setEnabled(false);
        syncBtn.setEnabled(false);
        leaveBtn.setEnabled(false);
        guessField.setEnabled(false);
    }

    /** 标签字体（颜色由 .form 的 <foreground> 定义） */
    private void styleLabel(JLabel label) {
        label.setOpaque(false);
        label.setFont(Theme.font(Font.BOLD, 13));
    }

    /** 输入框边框/字体/光标（背景与文字色由 .form 的 <background>/<foreground> 定义） */
    private void styleField(JTextField field) {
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
        if (joined || joining) return;   // 已加入 / 正在加入中，忽略重复触发
        // 连接还在（刚离开房间、正在挑房间）：直接回到房间列表，不必重连
        if (transport != null) {
            transport.send(new GameMessage(GameMessage.Command.ROOM_LIST_REQUEST, myName, ""));
            openRoomChooser();
            return;
        }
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
        if (port < 1 || port > 65535) {
            JOptionPane.showMessageDialog(mainPanel, "端口号必须在 1–65535 之间", "输入错误", JOptionPane.ERROR_MESSAGE);
            return;
        }

        closeTransport();                       // 清理上一次连接残留（超时/异常后可能还有 socket）
        final int sid = ++session;
        try {
            transport = configure.newClientTransport(host, port);
            transport.setMyName(name);
            transport.setHandler(msg -> onMessage(sid, msg));
            transport.start();                  // TCP 在这里真正建连，连不上会立即抛异常
        } catch (Exception ex) {
            closeTransport();
            transport = null;
            connPill.setText("连接失败");
            connPill.setColor(Theme.RED);
            logPane.error("连接 " + host + ":" + port + " 失败：" + ex.getMessage());
            JOptionPane.showMessageDialog(mainPanel,
                    "无法连接 " + configure.protocolName() + " 服务器 " + host + ":" + port + "\n\n"
                            + ex.getMessage() + "\n\n请确认服务器已启动、地址与端口正确。",
                    "连接失败", JOptionPane.ERROR_MESSAGE);
            return;
        }
        // 先要房间列表：服务器支持多房间，具体进哪个房间由用户在对话框里选
        transport.send(new GameMessage(GameMessage.Command.ROOM_LIST_REQUEST, name, ""));

        joining = true;
        myName = name;
        joined = false; // 等待 JOIN_OK 确认
        joinBtn.setEnabled(false);
        joinBtn.setText("加入中…");
        connPill.setText("连接中…");
        connPill.setColor(Theme.AMBER);
        logPane.system("正在通过 " + configure.protocolName() + " 连接 " + host + ":" + port + " …");

        joinWatchdog = new Timer(3000, e -> onJoinTimeout(sid, host, port));
        joinWatchdog.setRepeats(false);
        joinWatchdog.start();

        openRoomChooser();
    }

    /** 打开（或复用）房间选择对话框：列表由服务器推送，这里只发请求 */
    private void openRoomChooser() {
        if (roomDialog != null && roomDialog.isDisplayable()) {
            roomDialog.toFront();
            return;
        }
        roomDialog = new RoomChooserDialog(SwingUtilities.getWindowAncestor(mainPanel),
                new RoomChooserDialog.Callback() {
                    @Override
                    public void onCreateRoom(String roomName) {
                        if (transport == null) {
                            return;
                        }
                        roomDialog.setBusy(true);
                        transport.send(new GameMessage(GameMessage.Command.ROOM_CREATE, myName, roomName));
                    }

                    @Override
                    public void onJoinRoom(String roomId) {
                        if (transport == null) {
                            return;
                        }
                        roomDialog.setBusy(true);
                        transport.send(new GameMessage(GameMessage.Command.JOIN, myName, "").setRoom(roomId));
                    }

                    @Override
                    public void onRefreshRooms() {
                        if (transport == null) {
                            return;
                        }
                        transport.send(new GameMessage(GameMessage.Command.ROOM_LIST_REQUEST, myName, ""));
                    }

                    @Override
                    public void onDisconnect() {
                        closeTransport();
                        resetToNotJoined();
                        connPill.setText("未连接");
                        connPill.setColor(Theme.GRAY);
                        logPane.system("已断开连接。");
                    }
                });
        roomDialog.setVisible(true);
    }

    /**
     * 加入超时。服务器没开 / 地址端口写错 / 被防火墙拦截时，UDP 不会报错，
     * 只能靠超时判定；此时必须把界面恢复到“未加入”，否则按钮会永久卡在“加入中…”。
     */
    private void onJoinTimeout(int sid, String host, int port) {
        if (sid != session || joined) return;   // 已成功加入，或已切换到别的会话
        closeTransport();
        resetToNotJoined();
        connPill.setText("连接失败");
        connPill.setColor(Theme.RED);
        logPane.error("连接超时：" + host + ":" + port + " 在 3 秒内无响应。");
        JOptionPane.showMessageDialog(mainPanel,
                "连接 " + host + ":" + port + " 超时。\n\n请检查：\n"
                        + "① 服务器是否已启动（服务器窗口左上角应显示“运行中 · 端口 ”）\n"
                        + "② 服务器地址与端口是否填写正确\n"
                        + "③ 防火墙是否拦截了 UDP 报文\n\n"
                        + "确认后可直接再次点击【加入游戏】重试。",
                "连接失败", JOptionPane.WARNING_MESSAGE);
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
        // 本地校验只拦截明显不可能的输入；范围取自 configure.RULES，
        // 改规则后客户端自动跟随，不会出现“服务端允许、客户端却拦下”的情况
        if (number < configure.RULES.minNumber || number > configure.RULES.maxNumber) {
            logPane.error("数字必须在 " + configure.RULES.minNumber + "–" + configure.RULES.maxNumber + " 之间");
            return;
        }
        GameSnapshot s = snapshot;   // 已被排除的范围不必发出去，省一次往返
        if (s != null && (number < s.getLowHint() || number > s.getHighHint())) {
            logPane.error("超出当前有效范围 " + s.getLowHint() + "–" + s.getHighHint() + "：范围外的数字不可能命中");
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

    /**
     * 离开房间：连接保持，回到大厅继续挑房间。
     * 房间只剩你一个人时会被服务器解散，其余情况其他玩家照常继续。
     */
    private void doLeave() {
        if (transport != null && joined) {
            transport.send(new GameMessage(GameMessage.Command.LEAVE, myName, ""));
        }
        resetToNotJoined();
        connPill.setText("已连接 · 大厅");
        connPill.setColor(Theme.AMBER);
        logPane.system("已离开房间，回到大厅。");
        openRoomChooser();
    }

    /** 窗口关闭时调用：通知服务器并释放网络资源 */
    public void shutdown() {
        if (transport != null && joined) {
            transport.send(new GameMessage(GameMessage.Command.LEAVE, myName, ""));
        }
        closeTransport();
        if (roomDialog != null) {
            roomDialog.dispose();
            roomDialog = null;
        }
    }

    private void closeTransport() {
        session++;                        // 使旧会话的迟到报文失效
        myName = null;                    // 连接断了，昵称也就失效了（离开房间时不清，还能直接再选）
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
        joining = false;
        currentRoom = null;
        snapshot = null;
        pendingSnapshot.set(null);   // 丢弃待渲染的旧快照，避免旧局画面回闪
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
        // 连接已经没了：房间列表也就没有意义了（只是离开房间时连接还在，对话框要留着）
        if (transport == null && roomDialog != null) {
            roomDialog.dispose();
            roomDialog = null;
        }
    }

    // ==================== 网络回调（接收线程 → EDT） ====================

    private void onMessage(int sid, GameMessage msg) {
        if (msg.getCommand() == GameMessage.Command.STATE && msg.getSnapshot() != null) {
            // 合并渲染：旧快照没有渲染价值（新快照已包含全部状态），只保留最新一份。
            pendingSnapshot.set(msg.getSnapshot());
            if (renderQueued.compareAndSet(false, true)) {
                SwingUtilities.invokeLater(() -> {
                    renderQueued.set(false);            // 先放开标志，再取值：期间到达的新快照会自行再排一次
                    if (sid != session) {
                        pendingSnapshot.set(null);
                        return;
                    }
                    GameSnapshot latest = pendingSnapshot.getAndSet(null);
                    if (latest != null) {
                        snapshot = latest;
                        refreshFromSnapshot();
                    }
                });
            }
            return;
        }
        SwingUtilities.invokeLater(() -> {
            if (sid != session) return;   // 上一个会话的迟到报文，直接丢弃
            handleOnEdt(msg);
        });
    }

    private void handleOnEdt(GameMessage msg) {
        // 房间号对不上的报文直接丢弃：退出/换房时，旧房间的广播可能还在路上
        String room = msg.getRoom();
        if (room != null && !room.isEmpty() && currentRoom != null && !room.equals(currentRoom)) {
            return;
        }
        switch (msg.getCommand()) {
            case ROOM_LIST:
                if (roomDialog != null && roomDialog.isDisplayable()) {
                    roomDialog.setBusy(false);
                    roomDialog.setRooms(msg.getRooms());
                }
                break;
            case ROOM_CLOSED:
                // 房间被解散（空房 / 长时间只剩一人）：回到大厅重新选房间
                logPane.warn("房间 " + (currentRoom == null ? "" : currentRoom) + " 已解散："
                        + (msg.getContent() == null ? "" : msg.getContent()));
                currentRoom = null;
                resetToNotJoined();
                if (transport != null) {
                    transport.send(new GameMessage(GameMessage.Command.ROOM_LIST_REQUEST, myName, ""));
                    openRoomChooser();
                }
                break;
            case JOIN_OK:
                if (joinWatchdog != null) joinWatchdog.stop();
                currentRoom = msg.getRoom();
                if (roomDialog != null) {
                    roomDialog.dispose();
                    roomDialog = null;
                }
                joined = true;
                joining = false;
                joinBtn.setText("已加入 ✓");
                connPill.setText("已加入");
                connPill.setColor(Theme.GREEN);
                // 文案由服务器按当前规则生成（自定义范围时不会再说 1–1000），这里原样显示
                String welcome = msg.getContent();
                logPane.join(welcome == null || welcome.isEmpty() ? "欢迎加入数字炸弹！" : welcome);
                syncBtn.setEnabled(true);
                leaveBtn.setEnabled(true);
                guessField.setEnabled(true);
                break;
            case JOIN_FAIL:
                if (joinWatchdog != null) joinWatchdog.stop();
                logPane.error("加入失败：" + msg.getContent());
                if (roomDialog != null && roomDialog.isDisplayable()) {
                    // 还在选房间：只是这个房间进不去，连接保持，让用户改选
                    roomDialog.setBusy(false);
                    roomDialog.setStatus(msg.getContent(), true);
                } else {
                    closeTransport();
                    resetToNotJoined();
                    connPill.setText("加入失败");
                    connPill.setColor(Theme.RED);
                    JOptionPane.showMessageDialog(mainPanel, msg.getContent(), "加入失败", JOptionPane.ERROR_MESSAGE);
                }
                break;
            case STATE:
                if (!joined) break;        // 还在大厅/已离开：旧房间的广播一律不认
                if (msg.getSnapshot() != null) {
                    snapshot = msg.getSnapshot();
                    refreshFromSnapshot();
                }
                break;
            case GAME_OVER:
                if (!joined) break;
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
                if (!joined) break;
                logResult(msg);
                break;
            case GUESS_ACK:
                if (!joined) break;
                onGuessAck(msg);
                break;
            case SYSTEM:
                logPane.system(msg.getContent());
                break;
            case DISCONNECT:
                onServerDisconnected(msg.getContent());
                break;
            default:
                break;
        }
    }

    /**
     * 服务器通知停止：UDP 下服务器突然消失时客户端无从感知，因此由服务器主动广播 DISCONNECT，
     * 客户端收到后立刻释放连接并把界面恢复到“未加入”。
     */
    private void onServerDisconnected(String reason) {
        if (!joined && transport == null) return;   // 已经恢复过，忽略重复通知
        closeTransport();
        resetToNotJoined();
        connPill.setText("已断开");
        connPill.setColor(Theme.RED);
        logPane.error(reason == null || reason.isEmpty() ? "服务器已停止。" : reason);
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

    /** 猜测控件可用性：仅“对局中 + 存活”可输入；仅“我的回合 + 无未确认猜测”可点【猜！】 */
    private void refreshGuessControls() {
        GameSnapshot s = snapshot;
        GameSnapshot.PlayerView me = (s != null && myName != null) ? s.findPlayer(myName) : null;
        boolean alive = joined && s != null && me != null && me.isAlive();
        boolean playing = alive && s.getPhase() == GameSnapshot.Phase.PLAYING;
        boolean myTurn = playing && pendingGuessSeq == null && myName.equals(s.getCurrentPlayer());
        guessField.setEnabled(playing);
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
            // 最小尺寸取“设计下限”与“布局最小尺寸”的较大者：
            // GridBagLayout 的最小尺寸是各控件最小尺寸之和，改了表单会自动跟随，
            // 因此窗口缩到布局放不下时就会停住，而不是把输入行、玩家卡片挤成一团。
            Dimension layoutMin = client.getRootPanel().getMinimumSize();
            frame.setMinimumSize(new Dimension(
                    Math.max(920, layoutMin.width + 48),
                    Math.max(640, layoutMin.height + 48)));
            frame.setSize(1020, 720);
            frame.setLocationRelativeTo(null);
            frame.setVisible(true);
        });
    }
}
