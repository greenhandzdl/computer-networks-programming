import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import ui.ClientView;
import ui.EventLogPane;
import ui.GradientHeader;
import ui.PlayerListPanel;
import ui.RangeDisplay;
import ui.RoomChooserDialog;
import ui.RoundedButton;
import ui.StatusPill;
import ui.Theme;
import utils.client.ClientSession;
import utils.protocol.GameSnapshot;
import utils.protocol.RoomInfo;

/**
 * 实验五：“多人在线数字炸弹”客户端（图形界面 = 薄壳）。
 *
 * ■ 职责只有三件：
 *   1. 布局：BombGameClient.form（IDEA GUI 设计器）绑定字段，decorate()/wire() 上主题与监听；
 *   2. 渲染：收到 {@link ClientSession.Listener} 事件后，按 session 的当前状态整屏重画（render）；
 *   3. 转发：按钮点击 → 调用 session 的方法；选房窗口的意图 → 调用 session 的方法。
 * 连接、超时、房间列表、猜测校验、对局状态全在 {@link ClientSession}（不依赖 Swing，可单测）。
 *
 * ■ 线程模型：session 的回调在收报线程/超时线程触发，这里统一 invokeLater 回 EDT；
 *   STATE 广播很密集，先用 AtomicBoolean 合并：EDT 队列里最多只有一个待执行的重画任务。
 *
 * ■ 直接用 javac / run.py 运行时没有 IDEA 表单编译器注入字段，构造器会给出提示，
 *   所以界面必须在 IDEA 中运行（Rebuild 后生效）。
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

    // ==================== 运行态（不在 .form 中） ====================
    private StatusPill connPill;       // 标题栏右侧连接状态徽章
    private ClientView view;           // 界面刷新入口（decorate() 里建好）
    private ClientSession session;     // 全部网络与游戏逻辑（非 GUI）
    private RoomChooserDialog roomDialog; // 大厅里显示的选房窗口；没有则为 null
    private ClientSession.Status lastStatus = ClientSession.Status.IDLE;

    // STATE 是全量快照广播（每次有效猜测都会推给所有人）。逐条排队到 EDT 会灌满事件队列，
    // 因此只保证“队列里最多一个重画任务”，执行时读取 session 的最新状态 → 最终一致且队列恒定。
    private final AtomicBoolean renderQueued = new AtomicBoolean(false);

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

    // ==================== 主题装配 ====================

    private void decorate() {
        // 静态配色（背景 / 前景 / 按钮风格）与文案定义在 BombGameClient.form 中；
        // 这里只处理表单表达不了的运行时样式（字体、边框、内边距、尺寸）与动态状态。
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
        leaveBtn.setPreferredSize(new Dimension(100, 36));

        guessField.setEnabled(false);
        guessBtn.setEnabled(false);
        syncBtn.setEnabled(false);
        leaveBtn.setEnabled(false);

        view = new ClientView(connPill, playerListPanel, rangeDisplay, logPane, statusBanner,
                guessBtn, syncBtn, leaveBtn, guessField, DEFAULT_BANNER, configure.RULES);
        session = new ClientSession(
                (host, port) -> configure.newClientTransport(host, port),
                configure.protocolName(),
                configure.RULES,
                new SessionEvents());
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
        joinBtn.addActionListener(e -> onJoinClicked());
        nicknameField.addActionListener(e -> onJoinClicked());
        hostField.addActionListener(e -> onJoinClicked());
        portField.addActionListener(e -> onJoinClicked());
        guessBtn.addActionListener(e -> onGuessClicked());
        guessField.addActionListener(e -> onGuessClicked());   // 回车即猜
        syncBtn.addActionListener(e -> session.sync());
        leaveBtn.addActionListener(e -> session.leaveRoom());
    }

    // ==================== 用户动作（EDT）→ 转交 ClientSession ====================

    private void onJoinClicked() {
        ClientSession.Status st = session.status();
        if (st == ClientSession.Status.LOBBY) {
            // 还连着服务器（选房窗口被关掉了）：重新要一份列表并打开窗口
            session.requestRooms();
            openRoomChooser();
        } else if (st == ClientSession.Status.IDLE || st == ClientSession.Status.FAILED) {
            session.connect(nicknameField.getText(), hostField.getText(), portField.getText());
        }
    }

    private void onGuessClicked() {
        if (session.submitGuess(guessField.getText())) {
            guessField.setText("");
        }
    }

    // ==================== 选房窗口（只在大厅里存在） ====================

    private void openRoomChooser() {
        if (roomDialog != null && roomDialog.isShowing()) {
            roomDialog.toFront();
            return;
        }
        roomDialog = new RoomChooserDialog(SwingUtilities.getWindowAncestor(mainPanel), new RoomChooserDialog.Callback() {
            @Override public void onCreateRoom(String roomName) {
                if (roomDialog != null) {
                    roomDialog.setBusy(true);
                }
                session.createRoom(roomName);
            }

            @Override public void onJoinRoom(String roomId) {
                if (roomDialog != null) {
                    roomDialog.setBusy(true);
                }
                session.joinRoom(roomId);
            }

            @Override public void onRefreshRooms() { session.requestRooms(); }

            @Override public void onDisconnect() { session.leaveRoom(); }

            @Override public void onClosed() { roomDialog = null; }
        });
        List<RoomInfo> cached = session.rooms();
        if (!cached.isEmpty()) {
            roomDialog.setRooms(cached);
        }
        roomDialog.setVisible(true);
        roomDialog.toFront();
    }

    private void disposeRoomChooser() {
        RoomChooserDialog d = roomDialog;
        roomDialog = null;
        if (d != null) {
            d.dispose();   // 停掉自动刷新定时器并销毁窗口
        }
    }

    // ==================== ClientSession 事件 → EDT 渲染 ====================

    private final class SessionEvents implements ClientSession.Listener {
        @Override public void onStatusChanged() { scheduleRender(); }

        @Override public void onRooms(List<RoomInfo> rooms) {
            SwingUtilities.invokeLater(() -> {
                if (roomDialog != null) {
                    roomDialog.setBusy(false);
                    roomDialog.setRooms(rooms);
                }
            });
        }

        @Override public void onLog(ClientSession.LogKind kind, String text) {
            SwingUtilities.invokeLater(() -> appendLog(kind, text));
        }

        @Override public void onNotice(String title, String message, boolean warning) {
            SwingUtilities.invokeLater(() -> {
                if (warning) {
                    view.warn(title, message);
                } else {
                    view.error(title, message);
                }
            });
        }

        @Override public void onRoomAction(String message, boolean error) {
            SwingUtilities.invokeLater(() -> {
                if (roomDialog != null) {
                    roomDialog.setBusy(false);
                    roomDialog.setStatus(message, error);
                } else {
                    view.error("加入失败", message);
                }
            });
        }
    }

    private void appendLog(ClientSession.LogKind kind, String text) {
        switch (kind) {
            case ERROR:    logPane.error(text); break;
            case WARN:     logPane.warn(text); break;
            case INFO:     logPane.info(text); break;
            case MY_GUESS: logPane.myGuess(text); break;
            case TOO_LOW:  logPane.tooLow(text); break;
            case TOO_HIGH: logPane.tooHigh(text); break;
            case BOMB:     logPane.bomb(text); break;
            case JOIN:     logPane.join(text); break;
            case WIN:      logPane.win(text); break;
            default:       logPane.system(text); break;
        }
    }

    /** 合并重画请求：EDT 队列里最多排一个 render() */
    private void scheduleRender() {
        if (renderQueued.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(() -> {
                renderQueued.set(false);
                render();
            });
        }
    }

    /** 以 ClientSession 为唯一数据源，把整屏按当前状态重画一遍（EDT） */
    private void render() {
        if (view == null) {
            return;
        }
        ClientSession.Status st = session.status();
        switch (st) {
            case LOBBY:   view.setConnection("已连接 · 大厅", Theme.AMBER); break;
            case IN_ROOM: view.setConnection("已加入", Theme.GREEN); break;
            case FAILED:  view.setConnection("已断开", Theme.RED); break;
            default:      view.setConnection("未连接", Theme.GRAY); break;
        }
        if (st == ClientSession.Status.IN_ROOM) {
            joinBtn.setText("已加入 ✓");
            joinBtn.setEnabled(false);
        } else if (st == ClientSession.Status.LOBBY) {
            joinBtn.setText("选择房间");
            joinBtn.setEnabled(true);
        } else {
            joinBtn.setText("加入游戏");
            joinBtn.setEnabled(true);
        }

        GameSnapshot s = session.snapshot();
        if (st == ClientSession.Status.IN_ROOM && s != null) {
            view.showSnapshot(s, session.playerName());
        } else {
            view.resetToIdle();
        }
        view.setInRoom(st == ClientSession.Status.IN_ROOM);
        view.setGuessEnabled(session.isGuessInputEnabled(), session.isGuessButtonEnabled());

        // 选房窗口跟着阶段走：刚进入大厅就打开；离开大厅（进房/断开/退出）立刻销毁。
        // 用户自己点红叉关掉窗口时 lastStatus 仍是 LOBBY，不会被这里的重画强行弹回来。
        boolean lobby = st == ClientSession.Status.LOBBY;
        if (lobby && lastStatus != ClientSession.Status.LOBBY) {
            openRoomChooser();
        } else if (!lobby) {
            disposeRoomChooser();
        }
        lastStatus = st;
    }

    // ==================== 程序入口 ====================

    /** 窗口关闭时调用：销毁选房窗口、通知服务器并释放传输与超时线程 */
    public void shutdown() {
        disposeRoomChooser();
        if (session != null) {
            session.shutdown();
        }
    }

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
                    client.shutdown(); // 通知服务器并关闭 socket 后退出
                    frame.dispose();
                    System.exit(0);
                }
            });
            // 最小尺寸取“设计下限”与“布局最小尺寸”的较大者：改了表单会自动跟随，
            // 窗口缩到布局放不下时就停住，而不是把输入行、玩家卡片挤成一团。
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
