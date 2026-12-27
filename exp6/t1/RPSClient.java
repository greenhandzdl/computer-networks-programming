import javax.swing.*;
import java.awt.*;
import java.io.*;
import java.net.*;
import java.util.concurrent.atomic.AtomicInteger;

import static java.lang.Thread.sleep;

public class RPSClient {
    private JFrame frame;
    private JTextField serverField;
    private JTextField portField;
    private JTextArea logArea;
    private JButton connectButton;
    private JButton diceBtn;
    private JButton disconnectButton;
    private JLabel statusLabel;
    private JLabel scoreLabel;

    private Socket socket;
    private DataOutputStream outStream;
    private DataInputStream inStream;

    private volatile int winCount = 0;
    private volatile int loseCount = 0;
    private volatile int drawCount = 0;

    private AtomicInteger winCtn = new AtomicInteger(0);
    private AtomicInteger loseCtn = new AtomicInteger(0);
    private AtomicInteger drawCtn = new AtomicInteger(0);

    private volatile int RoundRemaining = GameProtocol.Total_Rounds;


    public RPSClient() {
        initializeUI();
    }

    private void initializeUI() {
        frame = new JFrame("骰子比大小客户端");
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
        portField = new JTextField("10220", 10);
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
        gamePanel.setBorder(BorderFactory.createTitledBorder("猜点数"));

        diceBtn = new JButton("🎲 骰子");
        diceBtn.setFont(new Font("微软雅黑", Font.BOLD, 18));
        gamePanel.add(diceBtn);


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

        diceBtn.addActionListener(e -> sendChoice());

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
            diceBtn.setEnabled(true);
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

                    int msgType = in.readInt();
                    System.out.println("msgType: " + msgType);
                    switch (msgType) {
                        case GameProtocol.MSG_TYPE_RESULT -> {
                            int clientChoice = in.readInt();
                            int serverChoice = in.readInt();
                            int result = in.readInt();
                            String description = in.readUTF();
                            log(description);
                            SwingUtilities.invokeLater(() -> updateScore(result));
                        }
                        case GameProtocol.MSG_TYPE_ERROR ->
                                log("服务器错误: " + in.readUTF());
                        case GameProtocol.MSG_TYPE_GAME_OVER -> {

                            System.out.println("drawCtn: " + drawCtn.get() + ", winCtn: " + winCtn.get() + ", loseCtn: " + loseCtn.get());
                            boolean isDraw = (winCtn.get() == loseCtn.get());
                           boolean isWin = winCtn.get() >= loseCtn.get();
                           String msgStr = isDraw ? "平局！你在这三局里面获胜了" + winCtn + "局，输了" + loseCtn + "局"
                                   : ( isWin ? "你赢了！你在这三局里面获胜了" + winCtn + "局" : "你输了！你在这三局里面输了" + loseCtn + "局" );
                           JOptionPane.showMessageDialog(frame, "本轮游戏结束！" + msgStr, "提示", JOptionPane.INFORMATION_MESSAGE);
                           if(isDraw){
                               drawCount += 1;
                           }else{
                               winCount += isWin ? 1 : 0;
                               loseCount += isWin ? 0 : 1;
                           }
                            winCtn.set(0);
                            loseCtn.set(0);
                            drawCtn.set(0);
                            RoundRemaining = GameProtocol.Total_Rounds;

                            scoreLabel.setText(String.format("胜: %d  负: %d  平: %d", winCount, loseCount, drawCount));

                            SwingUtilities.invokeLater(() -> {
                                if (socket == s) cleanupAndResetUI(false);
                            });
                            SwingUtilities.invokeLater(() -> connectToServer());
                        }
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
        diceBtn.setEnabled(false);
        RoundRemaining = GameProtocol.Total_Rounds;
    }

    private void sendChoice() {
        if (socket == null || socket.isClosed()) {
            log("请先连接到服务器！");
            return;
        }
        try {
            outStream.writeInt(GameProtocol.MSG_TYPE_CHOICE);
            outStream.writeInt(GameProtocol.DICE);
            outStream.flush();
            if (--RoundRemaining <= 0) {
                new SwingWorker<Void, Void>() {
                    @Override
                    protected Void doInBackground() throws Exception {
                        diceBtn.setEnabled(false);
                        Thread.sleep(500);
                        outStream.writeInt(GameProtocol.MSG_TYPE_CHOICE);
                        outStream.writeInt(GameProtocol.DICE);
                        outStream.flush();
                        return null;
                    }

                    @Override
                    protected void done() {
                        diceBtn.setEnabled(true);
                    }
                }.execute();
            }
            log("等待服务器响应...");
        } catch (IOException e) {
            log("发送失败: " + e.getMessage());
            cleanupAndResetUI(false);
        }
    }

    private void updateScore(int result) {
        switch (result) {
            case GameProtocol.WIN: System.out.println("Win:" +  winCtn.incrementAndGet()); break;
            case GameProtocol.LOSE: System.out.println("Lose:" + loseCtn.incrementAndGet()); break;
            case GameProtocol.DRAW: System.out.println("Draw:" + drawCtn.incrementAndGet()); break;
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