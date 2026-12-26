import ui.EventLogPane;
import ui.GradientHeader;
import ui.PlayerListPanel;
import ui.RoundedButton;
import ui.StatusPill;
import ui.Theme;
import utils.GameSnapshot;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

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

    // 快照合并渲染：STATE 是高频全量广播，逐条排队会把 EDT 灌满。
    // 只保留最新一份待渲染快照，队列里最多一个渲染任务。
    private final java.util.concurrent.atomic.AtomicReference<GameSnapshot> pendingSnapshot
            = new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicBoolean renderQueued
            = new java.util.concurrent.atomic.AtomicBoolean(false);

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
    public void onSnapshot(GameSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        pendingSnapshot.set(snapshot);          // 旧快照无渲染价值，只留最新
        if (renderQueued.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(() -> {
                renderQueued.set(false);        // 先放开标志：期间到达的新快照会自行再排一次
                GameSnapshot latest = pendingSnapshot.getAndSet(null);
                if (latest != null) {
                    refreshFromSnapshot(latest);
                }
            });
        }
    }

    private void refreshFromSnapshot(GameSnapshot s) {
        if (s == null) return;
        BombGameServer srv = server;
        boolean running = srv != null && srv.isRunning();

        playerListPanel.setHeader("玩家列表 · " + s.getPlayers().size() + " 人");
        playerListPanel.updateSnapshot(s);

        int aliveCount = 0;
        for (GameSnapshot.PlayerView v : s.getPlayers()) {
            if (v.isAlive()) aliveCount++;
        }

        String roundText;
        String hintText;
        switch (s.getPhase()) {
            case LOBBY:
                roundText = "等待开局 · " + s.getPlayers().size() + " 人待命";
                hintText = s.getPlayers().size() >= 2
                        ? "人数已够，点【开始新一局】开局"
                        : "至少需要 2 名玩家才能开始（当前 " + s.getPlayers().size() + " 人）";
                break;
            case PLAYING:
                roundText = "🎮 第 " + s.getRoundNumber() + " 局 · 存活 " + aliveCount + " 人";
                hintText = "进行中：轮到 " + s.getCurrentPlayer() + " 猜测";
                break;
            default: // OVER
                roundText = "第 " + s.getRoundNumber() + " 局结束 · 赢家："
                        + (s.getWinner() == null ? "无" : s.getWinner());
                hintText = "本局已结束，可点【开始新一局】再战";
                break;
        }
        roundLabel.setText(roundText);
        hintLabel.setText(hintText);
        startBtn.setEnabled(running && s.getPhase() != GameSnapshot.Phase.PLAYING
                && s.getPlayers().size() >= 2);

        if (running) {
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
            frame.setMinimumSize(new Dimension(900, 620));
            frame.setSize(1020, 700);
            frame.setLocationRelativeTo(null);
            frame.setVisible(true);
        });
    }
}
