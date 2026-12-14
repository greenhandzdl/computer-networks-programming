import javax.swing.*;
import java.awt.*;
import java.io.*;
import java.net.*;

public class RPSClient {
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

    private Socket socket;
    private DataOutputStream outStream;
    private DataInputStream inStream;

    private volatile int winCount = 0;
    private volatile int loseCount = 0;
    private volatile int drawCount = 0;

    public RPSClient() {
        initializeUI();
    }

    private void initializeUI() {
        frame = new JFrame("石头剪刀布 - 线程池版");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setSize(500, 450);
        frame.setLocationRelativeTo(null);

        JPanel mainPanel = new JPanel(new BorderLayout(10, 10));
        mainPanel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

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

        statusLabel = new JLabel("未连接", SwingConstants.CENTER);
        statusLabel.setFont(new Font("微软雅黑", Font.PLAIN, 14));
        scoreLabel = new JLabel("胜: 0  负: 0  平: 0", SwingConstants.CENTER);
        scoreLabel.setFont(new Font("微软雅黑", Font.PLAIN, 14));

        logArea = new JTextArea(10, 40);
        logArea.setEditable(false);
        logArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        JScrollPane scrollPane = new JScrollPane(logArea);

        mainPanel.add(topPanel, BorderLayout.NORTH);
        mainPanel.add(gamePanel, BorderLayout.CENTER);

        JPanel southPanel = new JPanel(new BorderLayout(5, 5));
        southPanel.add(statusLabel, BorderLayout.NORTH);
        southPanel.add(scoreLabel, BorderLayout.CENTER);
        southPanel.add(scrollPane, BorderLayout.SOUTH);
        mainPanel.add(southPanel, BorderLayout.SOUTH);

        frame.add(mainPanel);

        connectButton.addActionListener(e -> connectToServer());
        disconnectButton.addActionListener(e -> disconnectFromServer());

        rockButton.addActionListener(e -> sendChoice(GameProtocol.ROCK));
        scissorsButton.addActionListener(e -> sendChoice(GameProtocol.SCISSORS));
        paperButton.addActionListener(e -> sendChoice(GameProtocol.PAPER));

        frame.setVisible(true);
    }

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

            outStream.writeInt(GameProtocol.MSG_TYPE_JOIN);
            outStream.flush();

            startReaderThread();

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

    private void startReaderThread() {
        final Socket s = socket;
        final DataInputStream in = inStream;

        Thread reader = new Thread(() -> {
            try {
                while (true) {
                    int msgType = in.readInt(); // 没消息时阻塞在这里，不耗 CPU
                    switch (msgType) {
                        case GameProtocol.MSG_TYPE_RESULT -> {
                            int serverChoice = in.readInt();
                            int result = in.readInt();
                            String description = in.readUTF();
                            log(description);
                            SwingUtilities.invokeLater(() -> updateScore(result));
                        }
                        case GameProtocol.MSG_TYPE_ERROR ->
                                log("服务器错误: " + in.readUTF());
                        case GameProtocol.MSG_TYPE_SERVER_SHUTDOWN -> {
                            log("服务器通知: " + in.readUTF());
                            SwingUtilities.invokeLater(() -> {
                                if (socket == s) cleanupAndResetUI(false);
                            });
                            return; // 收到关机通知，接收线程退出
                        }
                        default -> log("收到未知消息类型: " + msgType);
                    }
                }
            } catch (EOFException e) {
                log("服务器已断开连接");
                SwingUtilities.invokeLater(() -> { if (socket == s) cleanupAndResetUI(false); });
            } catch (IOException e) {
                // isClosed() 只反映"本地是否调过 close()"：
                // 本地主动断开 -> s 已关闭 -> 安静退出；远端异常 -> s 还开着 -> 报告并清理
                if (!s.isClosed()) {
                    log("接收消息异常: " + e.getMessage());
                    SwingUtilities.invokeLater(() -> { if (socket == s) cleanupAndResetUI(false); });
                }
            }
        }, "server-reader");
        reader.setDaemon(true);
        reader.start();
    }

    private void disconnectFromServer() {
        if (socket != null && !socket.isClosed()) {
            try {
                outStream.writeInt(GameProtocol.MSG_TYPE_LEAVE);
                outStream.flush();
            } catch (IOException ignored) {}
        }
        cleanupAndResetUI(true);
    }

    private void cleanupAndResetUI(boolean userInitiated) {
        try {
            if (socket != null && !socket.isClosed()) socket.close(); // 这行同时唤醒阻塞中的接收线程
        } catch (IOException ignored) {}

        socket = null;
        outStream = null;
        inStream = null;

        if (userInitiated) {
            log("已断开连接");
        }
        statusLabel.setText("未连接");

        connectButton.setEnabled(true);
        disconnectButton.setEnabled(false);
        rockButton.setEnabled(false);
        scissorsButton.setEnabled(false);
        paperButton.setEnabled(false);
    }

    private void sendChoice(int choice) {
        if (socket == null || socket.isClosed()) {
            log("请先连接到服务器！");
            return;
        }
        try {
            outStream.writeInt(GameProtocol.MSG_TYPE_CHOICE);
            outStream.writeInt(choice);
            outStream.flush();
            log("已选择: " + GameProtocol.choiceToString(choice) + "，等待服务器响应...");
        } catch (IOException e) {
            log("发送失败: " + e.getMessage());
            cleanupAndResetUI(false);
        }
    }

    private void updateScore(int result) {
        switch (result) {
            case GameProtocol.WIN: winCount++; break;
            case GameProtocol.LOSE: loseCount++; break;
            case GameProtocol.DRAW: drawCount++; break;
        }
        scoreLabel.setText(String.format("胜: %d  负: %d  平: %d", winCount, loseCount, drawCount));
    }

    private void log(String message) {
        SwingUtilities.invokeLater(() -> {
            logArea.append(message + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new RPSClient());
    }
}