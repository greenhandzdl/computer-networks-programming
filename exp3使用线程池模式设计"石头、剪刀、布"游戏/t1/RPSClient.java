import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.net.*;

/**
 * 实验三：使用线程池模式设计"石头、剪刀、布"游戏
 * 客户端程序 - 带图形界面
 *
 * 功能：
 * 1. 创建客户端Socket，连接服务器端主机和端口
 * 2. 发送客户端选择给服务器
 * 3. 接收服务器处理并返回结果
 * 4. 显示游戏结果
 */
public class RPSClient {
    // 界面组件
    private JFrame frame;
    private JTextField serverField;
    private JTextField portField;
    private JTextArea logArea;
    private JButton connectButton;
    private JButton rockButton;
    private JButton scissorsButton;
    private JButton paperButton;
    private JButton disconnectButton;
    private JLabel statusLabel;
    private JLabel scoreLabel;

    // 网络组件
    private Socket socket;
    private DataOutputStream outStream;
    private DataInputStream inStream;

    // 计分
    private int winCount = 0;
    private int loseCount = 0;
    private int drawCount = 0;

    public RPSClient() {
        initializeUI();
    }

    /**
     * 初始化界面
     */
    private void initializeUI() {
        frame = new JFrame("石头剪刀布 - 线程池版");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setSize(500, 450);
        frame.setLocationRelativeTo(null);

        // 主面板
        JPanel mainPanel = new JPanel(new BorderLayout(10, 10));
        mainPanel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        // 顶部连接面板
        JPanel connectPanel = new JPanel(new GridLayout(2, 4, 5, 5));
        connectPanel.add(new JLabel("服务器地址:"));
        serverField = new JTextField("localhost", 10);
        connectPanel.add(serverField);
        connectPanel.add(new JLabel("端口:"));
        portField = new JTextField("9999", 10);
        connectPanel.add(portField);

        connectButton = new JButton("连接服务器");
        disconnectButton = new JButton("断开连接");
        disconnectButton.setEnabled(false);

        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 5));
        buttonPanel.add(connectButton);
        buttonPanel.add(disconnectButton);

        JPanel topPanel = new JPanel(new BorderLayout(5, 5));
        topPanel.add(connectPanel, BorderLayout.NORTH);
        topPanel.add(buttonPanel, BorderLayout.SOUTH);

        // 中间游戏按钮面板
        JPanel gamePanel = new JPanel(new GridLayout(1, 3, 10, 10));
        gamePanel.setBorder(BorderFactory.createTitledBorder("出拳选择"));

        rockButton = new JButton("✊ 石头");
        scissorsButton = new JButton("✌ 剪刀");
        paperButton = new JButton("✋ 布");

        rockButton.setFont(new Font("微软雅黑", Font.BOLD, 18));
        scissorsButton.setFont(new Font("微软雅黑", Font.BOLD, 18));
        paperButton.setFont(new Font("微软雅黑", Font.BOLD, 18));

        rockButton.setEnabled(false);
        scissorsButton.setEnabled(false);
        paperButton.setEnabled(false);

        gamePanel.add(rockButton);
        gamePanel.add(scissorsButton);
        gamePanel.add(paperButton);

        // 状态标签
        statusLabel = new JLabel("未连接", SwingConstants.CENTER);
        statusLabel.setFont(new Font("微软雅黑", Font.PLAIN, 14));
        scoreLabel = new JLabel("胜: 0  负: 0  平: 0", SwingConstants.CENTER);
        scoreLabel.setFont(new Font("微软雅黑", Font.PLAIN, 14));

        // 底部日志区域
        logArea = new JTextArea(10, 40);
        logArea.setEditable(false);
        logArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        JScrollPane scrollPane = new JScrollPane(logArea);

        // 布局
        mainPanel.add(topPanel, BorderLayout.NORTH);
        mainPanel.add(gamePanel, BorderLayout.CENTER);

        JPanel southPanel = new JPanel(new BorderLayout(5, 5));
        southPanel.add(statusLabel, BorderLayout.NORTH);
        southPanel.add(scoreLabel, BorderLayout.CENTER);
        southPanel.add(scrollPane, BorderLayout.SOUTH);
        mainPanel.add(southPanel, BorderLayout.SOUTH);

        frame.add(mainPanel);

        // 事件监听
        connectButton.addActionListener(e -> connectToServer());
        disconnectButton.addActionListener(e -> disconnectFromServer());

        rockButton.addActionListener(e -> sendChoice(GameProtocol.ROCK));
        scissorsButton.addActionListener(e -> sendChoice(GameProtocol.SCISSORS));
        paperButton.addActionListener(e -> sendChoice(GameProtocol.PAPER));

        frame.setVisible(true);
    }

    /**
     * 连接服务器
     */
    private void connectToServer() {
        String server = serverField.getText().trim();
        int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(frame, "端口号格式不正确！", "错误", JOptionPane.ERROR_MESSAGE);
            return;
        }

        try {
            socket = new Socket(server, port);
            outStream = new DataOutputStream(socket.getOutputStream());
            inStream = new DataInputStream(socket.getInputStream());

            log("连接服务器 " + server + ":" + port + " 成功");
            statusLabel.setText("已连接: " + server + ":" + port);

            connectButton.setEnabled(false);
            disconnectButton.setEnabled(true);
            rockButton.setEnabled(true);
            scissorsButton.setEnabled(true);
            paperButton.setEnabled(true);
        } catch (IOException e) {
            log("连接失败: " + e.getMessage());
            JOptionPane.showMessageDialog(frame, "连接失败: " + e.getMessage(), "错误", JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * 断开连接
     */
    private void disconnectFromServer() {
        try {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        } catch (IOException e) {
            e.printStackTrace();
        }

        socket = null;
        outStream = null;
        inStream = null;

        log("已断开连接");
        statusLabel.setText("未连接");

        connectButton.setEnabled(true);
        disconnectButton.setEnabled(false);
        rockButton.setEnabled(false);
        scissorsButton.setEnabled(false);
        paperButton.setEnabled(false);
    }

    /**
     * 发送选择给服务器
     */
    private void sendChoice(int choice) {
        if (socket == null || socket.isClosed()) {
            log("请先连接到服务器！");
            return;
        }

        try {
            // 发送选择
            outStream.writeInt(GameProtocol.MSG_TYPE_CHOICE);
            outStream.writeInt(choice);
            outStream.flush();

            log("已选择: " + GameProtocol.choiceToString(choice) + "，等待服务器响应...");

            // 接收服务器响应
            int msgType = inStream.readInt();
            if (msgType == GameProtocol.MSG_TYPE_RESULT) {
                int serverChoice = inStream.readInt();
                int result = inStream.readInt();
                String description = inStream.readUTF();

                log(description);
                updateScore(result);
            } else if (msgType == GameProtocol.MSG_TYPE_ERROR) {
                String errorMsg = inStream.readUTF();
                log("服务器错误: " + errorMsg);
            }
        } catch (IOException e) {
            log("通信异常: " + e.getMessage());
            disconnectFromServer();
        }
    }

    /**
     * 更新计分
     */
    private void updateScore(int result) {
        switch (result) {
            case GameProtocol.WIN:
                winCount++;
                break;
            case GameProtocol.LOSE:
                loseCount++;
                break;
            case GameProtocol.DRAW:
                drawCount++;
                break;
        }
        scoreLabel.setText(String.format("胜: %d  负: %d  平: %d", winCount, loseCount, drawCount));
    }

    /**
     * 在日志区域追加信息
     */
    private void log(String message) {
        SwingUtilities.invokeLater(() -> {
            logArea.append(message + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            new RPSClient();
        });
    }
}
