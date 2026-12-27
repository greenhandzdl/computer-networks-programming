import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import ui.EventLogPane;
import ui.GradientHeader;
import ui.PlayerListPanel;
import ui.RoundedButton;
import ui.StatusPill;
import ui.Theme;
import utils.protocol.GameSnapshot;
import utils.protocol.RoomInfo;

/**
 * 实验五：UDP“多人在线数字炸弹”服务器控制台（图形界面）。
 *
 * ■ 界面编写方式（同实验二）：采用 IntelliJ IDEA GUI 设计器（Swing 插件）方式，
 *   同目录 BombGameServerGUI.form 通过 bind-to-class="BombGameServerGUI" 绑定到本类；
 *   .form 是唯一的布局定义（IDEA 预览即最终效果）；Java 侧只做主题与事件装配。
 *
 * ■ 职责：包装 BombGameServer（核心无网络界面），实现其 Listener 接口，
 *   把服务器日志与状态快照实时呈现在界面上；提供【开始新一局】【停止/启动服务器】控制。
 *   启动时自动在端口字段指定的端口（默认 9900）启动服务器。
 */
public class BombGameServerGUI implements BombGameServer.Listener {

    // ==================== .form 绑定字段（与 BombGameServerGUI.form 一一对应） ====================
    private JPanel mainPanel;
    private GradientHeader headerBar;
    private JPanel bodyPanel;
    private JPanel sidePanel;
    private PlayerListPanel playerListPanel;
    private JLabel roundLabel;
    private JPanel mainCol;
    private JScrollPane logScroll;
    private EventLogPane logPane;
    private JPanel controlPanel;
    private JLabel portLabel;
    private JTextField portField;
    private RoundedButton startBtn;
    private RoundedButton stopBtn;
    private JLabel hintLabel;

    // ==================== 运行态 ====================
    private StatusPill serverPill;
    private volatile BombGameServer server;

    // 多房间：每个房间只保留最新一份快照（旧快照无渲染价值），
    // 再叠加房间列表，合并成一屏显示。STATE 是高频广播，逐条排队会把 EDT 灌满，
    // 因此队列里最多只有一个渲染任务。
    private final Map<String, GameSnapshot> roomSnapshots = new ConcurrentHashMap<>();
    private volatile List<RoomInfo> roomList = new ArrayList<>();
    private final AtomicBoolean renderQueued = new AtomicBoolean(false);

    public BombGameServerGUI() {
        if (mainPanel == null) {
            mainPanel = new JPanel(new BorderLayout());
            mainPanel.add(new JLabel("此界面由 IntelliJ IDEA 的 GUI 设计器（BombGameServerGUI.form）生成，请在 IDEA 中运行。", SwingConstants.CENTER), BorderLayout.CENTER);
            return;
        }
        decorate();
        wire();
        logPane.system("服务器控制台就绪，正在自动启动服务器…");
        startServer();
    }

    public JPanel getRootPanel() {
        return mainPanel;
    }

    // ==================== 主题装配 ====================

    private void decorate() {
        // 静态配色（背景 / 前景 / 按钮风格）与文案全部定义在 BombGameServerGUI.form 中，
        // 想改颜色或标题直接在 IDEA 设计器里改即可；这里只处理表单表达不了的运行时样式
        // （字体、边框、内边距、尺寸）与动态状态。

        serverPill = new StatusPill("启动中…", Theme.AMBER);
        headerBar.setRight(serverPill);

        sidePanel.setBorder(new EmptyBorder(10, 12, 8, 4));
        sidePanel.setPreferredSize(new Dimension(276, 10));

        roundLabel.setOpaque(false);
        roundLabel.setFont(Theme.font(Font.BOLD, 13));
        roundLabel.setBorder(new EmptyBorder(8, 6, 2, 6));

        logScroll.setBorder(new LineBorder(Theme.CARD_LINE, 1, true));
        logScroll.getViewport().setBackground(Theme.FIELD_BG);

        controlPanel.setBorder(new EmptyBorder(8, 12, 12, 12));

        portLabel.setOpaque(false);
        portLabel.setFont(Theme.font(Font.BOLD, 13));
        portField.setCaretColor(Theme.TEXT);
        portField.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Theme.CARD_LINE, 1, true),
                new EmptyBorder(7, 10, 7, 10)));
        portField.setFont(Theme.font(Font.BOLD, 14));
        portField.setPreferredSize(new Dimension(80, 36));

        startBtn.setPreferredSize(new Dimension(130, 40));
        startBtn.setEnabled(false);
        stopBtn.setPreferredSize(new Dimension(130, 40));

        hintLabel.setOpaque(false);
        hintLabel.setFont(Theme.font(Font.PLAIN, 13));
    }

    // ==================== 事件装配 ====================

    private void wire() {
        startBtn.addActionListener(e -> doStartNewGame());
        stopBtn.addActionListener(e -> doToggleServer());
    }

    // ==================== 业务动作（EDT） ====================

    private void doStartNewGame() {
        BombGameServer s = server;
        if (s == null || !s.isRunning()) {
            JOptionPane.showMessageDialog(mainPanel, "服务器尚未启动", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        s.startNewGame(); // 引擎广播状态，界面经 onSnapshot 自动刷新
    }

    private void doToggleServer() {
        BombGameServer s = server;
        if (s != null && s.isRunning()) {
            s.stop(); // start() 返回后在后台线程触发 onServerStopped
        } else {
            startServer();
        }
    }

    private void startServer() {
        int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(mainPanel, "端口号必须是数字", "输入错误", JOptionPane.ERROR_MESSAGE);
            return;
        }
        if (port < 1 || port > 65535) {
            // 端口越界时 DatagramSocket 抛的是 IllegalArgumentException，
            // 若不在这里拦住，界面会永久停在“启动中…”
            JOptionPane.showMessageDialog(mainPanel, "端口号必须在 1–65535 之间", "输入错误", JOptionPane.ERROR_MESSAGE);
            return;
        }
        BombGameServer old = server;
        if (old != null) old.stop();   // 避免遗留的旧实例仍占着端口
        BombGameServer s = new BombGameServer(port);
        s.setListener(this);
        server = s;
        serverPill.setText("启动中…");
        serverPill.setColor(Theme.AMBER);
        portField.setEnabled(false);
        stopBtn.setText("停止服务器");

        Thread t = new Thread(() -> {
            try {
                s.start(); // 阻塞直到服务器停止
                SwingUtilities.invokeLater(this::onServerStopped);
            } catch (IllegalStateException e) {
                SwingUtilities.invokeLater(() -> {
                    logPane.error("启动失败：端口 " + port + " 无法绑定（" + e.getMessage() + "）");
                    JOptionPane.showMessageDialog(mainPanel,
                            "无法绑定端口 " + port + "：\n" + e.getMessage()
                                    + "\n\n请检查端口是否被占用（lsof -i UDP:" + port + "）或更换端口后点【启动服务器】。",
                            "启动失败", JOptionPane.ERROR_MESSAGE);
                    onServerStopped();
                });
            } catch (Throwable e) {
                // 兜底：任何异常都必须恢复界面，避免永久停在“启动中…”
                SwingUtilities.invokeLater(() -> {
                    logPane.error("服务器启动异常：" + e);
                    JOptionPane.showMessageDialog(mainPanel,
                            "服务器启动失败：\n" + e, "启动失败", JOptionPane.ERROR_MESSAGE);
                    onServerStopped();
                });
            }
        }, "bomb-server-main");
        t.setDaemon(true);
        t.start();
    }

    private void onServerStopped() {
        server = null;
        serverPill.setText("已停止");
        serverPill.setColor(Theme.GRAY);
        portField.setEnabled(true);
        stopBtn.setText("启动服务器");
        startBtn.setEnabled(false);
        roomSnapshots.clear();
        roomList = new ArrayList<>();
        playerListPanel.updateSnapshot(null);
        roundLabel.setText("服务器已停止");
        hintLabel.setText("");
        logPane.system("服务器已停止。");
    }

    /** 窗口关闭时调用：停止服务器并释放线程 */
    public void shutdownServer() {
        BombGameServer s = server;
        if (s != null && s.isRunning()) {
            s.stop();
        }
    }

    // ==================== BombGameServer.Listener 实现（服务器线程 → EDT） ====================

    @Override
    public void onLog(String level, String text) {
        SwingUtilities.invokeLater(() -> {
            switch (level) {
                case "WARN":
                    logPane.warn(text);
                    break;
                case "ERROR":
                    logPane.error(text);
                    break;
                default:
                    logPane.info(text);
                    break;
            }
        });
    }

    @Override
    public void onSnapshot(String roomId, GameSnapshot snapshot) {
        if (snapshot == null || roomId == null) {
            return;
        }
        roomSnapshots.put(roomId, snapshot);    // 旧快照无渲染价值，只留最新
        scheduleRender();
    }

    @Override
    public void onRooms(List<RoomInfo> rooms) {
        roomList = rooms == null ? new ArrayList<>() : new ArrayList<>(rooms);
        // 房间列表里已经没有的房间，快照一起丢掉，免得玩家列表里留幽灵
        roomSnapshots.keySet().removeIf(id -> {
            for (RoomInfo r : roomList) {
                if (r.getId().equals(id)) {
                    return false;
                }
            }
            return true;
        });
        scheduleRender();
    }

    /** 合并渲染：队列里最多一个任务，先放开标志再渲染，期间到达的新变化会自行再排一次 */
    private void scheduleRender() {
        if (renderQueued.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(() -> {
                renderQueued.set(false);
                refreshFromRooms();
            });
        }
    }

    /**
     * 把所有房间合并成一屏：
     *   - 玩家列表：每行前缀房间号，一眼看出谁在哪个房间；
     *   - 顶部：房间数与在线人数；
     *   - 提示：每个房间当前的状态（等人 / 倒计时 / 对局中 / 已结束）。
     */
    private void refreshFromRooms() {
        BombGameServer srv = server;
        boolean running = srv != null && srv.isRunning();
        List<RoomInfo> rooms = roomList;

        GameSnapshot merged = new GameSnapshot();
        merged.setPhase(GameSnapshot.Phase.LOBBY);
        List<GameSnapshot.PlayerView> all = new ArrayList<>();
        for (RoomInfo r : rooms) {
            GameSnapshot s = roomSnapshots.get(r.getId());
            if (s == null) {
                continue;
            }
            for (GameSnapshot.PlayerView v : s.getPlayers()) {
                all.add(new GameSnapshot.PlayerView(r.getId() + "·" + v.getName(),
                        v.getJoinOrder(), v.getGuessCount(), v.isAlive()));
            }
        }
        merged.setPlayers(all);

        playerListPanel.setHeader("房间 " + rooms.size() + " 个 · 在线 " + all.size() + " 人");
        playerListPanel.updateSnapshot(merged);

        roundLabel.setText(rooms.isEmpty()
                ? "暂无房间 · 等待玩家创建"
                : "房间 " + rooms.size() + " 个 · 在线 " + all.size() + " 人");

        if (rooms.isEmpty()) {
            hintLabel.setText("客户端连上后会看到房间列表，可新建房间或加入已有房间");
        } else {
            StringBuilder detail = new StringBuilder();
            for (RoomInfo r : rooms) {
                if (detail.length() > 0) {
                    detail.append("　·　");
                }
                detail.append(r.getId()).append(' ').append(r.statusText());
            }
            hintLabel.setText(detail.toString());
        }

        // 【开始新一局】= 让所有人数够的房间立刻开局（不等自动倒计时）
        startBtn.setEnabled(running && !rooms.isEmpty());

        if (running && srv != null) {
            serverPill.setText("运行中 · 端口 " + srv.getBoundPort());
            serverPill.setColor(Theme.GREEN);
        }
    }

    // ==================== 程序入口 ====================

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception e) {
                // 使用默认跨平台 L&F
            }
            BombGameServerGUI gui = new BombGameServerGUI();
            JFrame frame = new JFrame("💣 数字炸弹 · 服务器控制台");
            frame.setContentPane(gui.getRootPanel());
            frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
            frame.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    gui.shutdownServer();
                    frame.dispose();
                    System.exit(0);
                }
            });
            // 与客户端同理：最小尺寸 = max(设计下限, 布局最小尺寸 + 边距)
            Dimension layoutMin = gui.getRootPanel().getMinimumSize();
            frame.setMinimumSize(new Dimension(
                    Math.max(920, layoutMin.width + 48),
                    Math.max(620, layoutMin.height + 48)));
            frame.setSize(1020, 700);
            frame.setLocationRelativeTo(null);
            frame.setVisible(true);
        });
    }
}
