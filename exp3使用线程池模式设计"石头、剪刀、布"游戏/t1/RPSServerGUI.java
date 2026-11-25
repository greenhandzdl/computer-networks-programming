import javax.swing.*;
import java.awt.*;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 实验三：使用线程池模式设计"石头、剪刀、布"游戏
 * 带界面的服务器端 - 可视化观察线程池的工作情况
 */
public class RPSServerGUI {
    private JFrame frame;
    private JTextField portField;
    private JTextField poolSizeField;
    private JTextArea logArea;
    private JButton startButton;
    private JButton stopButton;
    private JLabel statusLabel;
    private JLabel poolStatusLabel;

    private ServerSocket serverSocket;
    private ExecutorService threadPool;
    private volatile boolean running;
    private Thread acceptThread;

    private final AtomicInteger activeClients = new AtomicInteger(0);
    private final AtomicInteger totalClients = new AtomicInteger(0);

    public RPSServerGUI() {
        initializeUI();
    }

    private void initializeUI() {
        frame = new JFrame("石头剪刀布服务器 - 线程池版");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setSize(600, 500);
        frame.setLocationRelativeTo(null);

        JPanel mainPanel = new JPanel(new BorderLayout(10, 10));
        mainPanel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel configPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 5));
        configPanel.add(new JLabel("端口:"));
        portField = new JTextField("9999", 6);
        configPanel.add(portField);
        configPanel.add(new JLabel("线程池大小:"));
        poolSizeField = new JTextField("10", 4);
        configPanel.add(poolSizeField);

        startButton = new JButton("启动服务器");
        stopButton = new JButton("停止服务器");
        stopButton.setEnabled(false);
        configPanel.add(startButton);
        configPanel.add(stopButton);

        mainPanel.add(configPanel, BorderLayout.NORTH);

        JPanel statusPanel = new JPanel(new GridLayout(2, 1));
        statusLabel = new JLabel("服务器状态: 未启动", SwingConstants.LEFT);
        poolStatusLabel = new JLabel("活跃客户端: 0 | 总连接数: 0", SwingConstants.LEFT);
        statusPanel.add(statusLabel);
        statusPanel.add(poolStatusLabel);

        logArea = new JTextArea(18, 60);
        logArea.setEditable(false);
        logArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        JScrollPane scrollPane = new JScrollPane(logArea);

        JPanel centerPanel = new JPanel(new BorderLayout(5, 5));
        centerPanel.add(statusPanel, BorderLayout.NORTH);
        centerPanel.add(scrollPane, BorderLayout.CENTER);
        mainPanel.add(centerPanel, BorderLayout.CENTER);

        frame.add(mainPanel);

        startButton.addActionListener(e -> startServer());
        stopButton.addActionListener(e -> stopServer());

        frame.setVisible(true);
    }

    private void startServer() {
        int port;
        int poolSize;
        try {
            port = Integer.parseInt(portField.getText().trim());
            poolSize = Integer.parseInt(poolSizeField.getText().trim());
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(frame, "端口和线程池大小必须是数字！", "错误", JOptionPane.ERROR_MESSAGE);
            return;
        }

        try {
            serverSocket = new ServerSocket(port);
            threadPool = Executors.newFixedThreadPool(poolSize);
            running = true;

            statusLabel.setText("服务器状态: 运行中 (端口 " + port + ")");
            startButton.setEnabled(false);
            stopButton.setEnabled(true);
            portField.setEnabled(false);
            poolSizeField.setEnabled(false);

            log("服务器启动，端口: " + port + "，线程池大小: " + poolSize);

            acceptThread = new Thread(() -> {
                while (running) {
                    try {
                        Socket clientSocket = serverSocket.accept();
                        log("新客户端连接: " + clientSocket.getInetAddress() + ":" + clientSocket.getPort());
                        totalClients.incrementAndGet();
                        activeClients.incrementAndGet();
                        updatePoolStatus();

                        threadPool.execute(new ClientTask(clientSocket));
                    } catch (IOException e) {
                        if (running) {
                            log("接受连接异常: " + e.getMessage());
                        }
                    }
                }
            });
            acceptThread.setDaemon(true);
            acceptThread.start();

        } catch (IOException e) {
            log("启动失败: " + e.getMessage());
            JOptionPane.showMessageDialog(frame, "启动失败: " + e.getMessage(), "错误", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void stopServer() {
        running = false;

        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException e) {
            e.printStackTrace();
        }

        if (threadPool != null && !threadPool.isShutdown()) {
            threadPool.shutdownNow();
        }

        statusLabel.setText("服务器状态: 已停止");
        startButton.setEnabled(true);
        stopButton.setEnabled(false);
        portField.setEnabled(true);
        poolSizeField.setEnabled(true);

        log("服务器已停止");
    }

    private void updatePoolStatus() {
        SwingUtilities.invokeLater(() -> {
            poolStatusLabel.setText("活跃客户端: " + activeClients.get()
                    + " | 总连接数: " + totalClients.get());
        });
    }

    private void log(String message) {
        SwingUtilities.invokeLater(() -> {
            logArea.append(message + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    /**
     * 客户端任务 - 在ThreadPool中执行
     */
    private class ClientTask implements Runnable {
        private Socket clientSocket;

        public ClientTask(Socket socket) {
            this.clientSocket = socket;
        }

        @Override
        public void run() {
            String threadName = Thread.currentThread().getName();
            String clientAddr = clientSocket.getInetAddress() + ":" + clientSocket.getPort();
            log(threadName + " 开始处理客户端 " + clientAddr);

            try (
                    DataInputStream in = new DataInputStream(clientSocket.getInputStream());
                    DataOutputStream out = new DataOutputStream(clientSocket.getOutputStream())
            ) {
                int msgType = in.readInt();
                if (msgType == GameProtocol.MSG_TYPE_CHOICE) {
                    int clientChoice = in.readInt();

                    if (!GameProtocol.isValidChoice(clientChoice)) {
                        out.writeInt(GameProtocol.MSG_TYPE_ERROR);
                        out.writeUTF("无效的选择");
                        return;
                    }

                    int serverChoice = GameLogic.getServerChoice();
                    int result = GameLogic.calculateResult(clientChoice, serverChoice);

                    out.writeInt(GameProtocol.MSG_TYPE_RESULT);
                    out.writeInt(serverChoice);
                    out.writeInt(result);
                    String description = GameLogic.getResultDescription(clientChoice, serverChoice, result);
                    out.writeUTF(description);
                    out.flush();

                    log(threadName + " 处理结果: " + description);
                }
            } catch (IOException e) {
                log(threadName + " 处理客户端 " + clientAddr + " 异常: " + e.getMessage());
            } finally {
                try {
                    clientSocket.close();
                } catch (IOException e) {
                    e.printStackTrace();
                }
                activeClients.decrementAndGet();
                updatePoolStatus();
                log(threadName + " 客户端处理完成: " + clientAddr);
            }
        }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            new RPSServerGUI();
        });
    }
}
