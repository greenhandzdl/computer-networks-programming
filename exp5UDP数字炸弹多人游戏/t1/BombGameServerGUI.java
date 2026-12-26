import ui.EventLogPane;
import ui.GradientHeader;
import ui.PlayerListPanel;
import ui.RoundedButton;
import ui.StatusPill;
import ui.Theme;
import util.GameSnapshot;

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
 *   javac / run.py 模式下由 buildUiIfAbsent() 以相同结构重建（详见 BombGameClient 类注释）。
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

    public BombGameServerGUI() {
        buildUiIfAbsent();
        decorate();
        wire();
        logPane.system("服务器控制台就绪，正在自动启动服务器…");
        startServer();
    }

    public JPanel getRootPanel() {
        return mainPanel;
    }

    // ==================== 界面构建（javac 回退模式） ====================

    private void buildUiIfAbsent() {
        if (mainPanel != null) {
            return;
        }

        headerBar = new GradientHeader();

        playerListPanel = new PlayerListPanel();
        roundLabel = new JLabel();
        sidePanel = new JPanel(new GridBagLayout());
        GridBagConstraints sg = new GridBagConstraints();
        sg.gridx = 0;
        sg.weightx = 1;
        sg.gridy = 0;
        sg.weighty = 1;
        sg.fill = GridBagConstraints.BOTH;
        sidePanel.add(playerListPanel, sg);
        sg.gridy = 1;
        sg.weighty = 0;
        sg.fill = GridBagConstraints.HORIZONTAL;
        sidePanel.add(roundLabel, sg);

        logPane = new EventLogPane();
        logScroll = new JScrollPane(logPane);
        logScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        mainCol = new JPanel(new GridBagLayout());
        GridBagConstraints mg = new GridBagConstraints();
        mg.gridx = 0;
        mg.gridy = 0;
        mg.weightx = 1;
        mg.weighty = 1;
        mg.fill = GridBagConstraints.BOTH;
        mg.insets = new Insets(10, 6, 10, 12);
        mainCol.add(logScroll, mg);

        bodyPanel = new JPanel(new GridBagLayout());
        GridBagConstraints bg = new GridBagConstraints();
        bg.gridx = 0;
        bg.gridy = 0;
        bg.weighty = 1;
        bg.fill = GridBagConstraints.BOTH;
        bodyPanel.add(sidePanel, bg);
        bg.gridx = 1;
        bg.weightx = 1;
        bodyPanel.add(mainCol, bg);

        portLabel = new JLabel("端口");
        portField = new JTextField("9900");
        startBtn = new RoundedButton("开始新一局", RoundedButton.Style.PRIMARY);
        stopBtn = new RoundedButton("停止服务器", RoundedButton.Style.DANGER);
        hintLabel = new JLabel();
        controlPanel = new JPanel(new GridBagLayout());
        GridBagConstraints cg = new GridBagConstraints();
        cg.gridy = 0;
        cg.insets = new Insets(0, 0, 0, 8);
        cg.gridx = 0;
        controlPanel.add(portLabel, cg);
        cg.gridx = 1;
        controlPanel.add(portField, cg);
        cg.gridx = 2;
        controlPanel.add(startBtn, cg);
        cg.gridx = 3;
        controlPanel.add(stopBtn, cg);
        cg.gridx = 4;
        cg.weightx = 1;
        cg.fill = GridBagConstraints.HORIZONTAL;
        controlPanel.add(hintLabel, cg);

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
        mainPanel.add(controlPanel, rg);
    }

    // ==================== 主题装配 ====================

    private void decorate() {
        mainPanel.setBackground(Theme.BG);
        bodyPanel.setBackground(Theme.BG);

        headerBar.setTitle("💣 数字炸弹 · 服务器控制台");
        serverPill = new StatusPill("启动中…", Theme.AMBER);
        headerBar.setRight(serverPill);

        sidePanel.setBackground(Theme.BG);
        sidePanel.setBorder(new EmptyBorder(10, 12, 8, 4));
        sidePanel.setPreferredSize(new Dimension(276, 10));

        roundLabel.setOpaque(false);
        roundLabel.setForeground(Theme.SKY);
        roundLabel.setFont(Theme.font(Font.BOLD, 13));
        roundLabel.setBorder(new EmptyBorder(8, 6, 2, 6));

        mainCol.setBackground(Theme.BG);
        logScroll.setBorder(new LineBorder(Theme.CARD_LINE, 1, true));
        logScroll.getViewport().setBackground(Theme.FIELD_BG);

        controlPanel.setBackground(Theme.BG);
        controlPanel.setBorder(new EmptyBorder(8, 12, 12, 12));

        portLabel.setOpaque(false);
        portLabel.setForeground(Theme.TEXT_DIM);
        portLabel.setFont(Theme.font(Font.BOLD, 13));
        portField.setBackground(Theme.FIELD_BG);
        portField.setForeground(Theme.TEXT);
        portField.setCaretColor(Theme.TEXT);
        portField.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Theme.CARD_LINE, 1, true),
                new EmptyBorder(7, 10, 7, 10)));
        portField.setFont(Theme.font(Font.BOLD, 14));
        portField.setPreferredSize(new Dimension(80, 36));

        startBtn.setStyle(RoundedButton.Style.PRIMARY);
        startBtn.setPreferredSize(new Dimension(130, 40));
        startBtn.setEnabled(false);
        stopBtn.setStyle(RoundedButton.Style.DANGER);
        stopBtn.setPreferredSize(new Dimension(130, 40));

        hintLabel.setOpaque(false);
        hintLabel.setForeground(Theme.TEXT_DIM);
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
        SwingUtilities.invokeLater(() -> refreshFromSnapshot(snapshot));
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
