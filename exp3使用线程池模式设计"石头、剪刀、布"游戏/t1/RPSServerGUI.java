import javax.swing.*;
import java.awt.*;
import java.io.*;
import java.net.*;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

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

    private final Set<Socket> clientSockets = ConcurrentHashMap.newKeySet();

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
                        clientSockets.add(clientSocket); // 核心修复：立即登记，防止排队任务漏关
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

        // 1. 关监听 socket
        try {
            if (serverSocket != null && !serverSocket.isClosed()) serverSocket.close();
        } catch (IOException ignored) {}

        // 2. 拒收新任务
        threadPool.shutdown();

        // 3. 广播关机通知并关闭所有客户端 socket
        for (Socket s : clientSockets) {
            try {
                synchronized (s) {
                    DataOutputStream out = new DataOutputStream(s.getOutputStream());
                    out.writeInt(GameProtocol.MSG_TYPE_SERVER_SHUTDOWN); // 注意：这里发 SHUTDOWN
                    out.writeUTF("服务器正在关闭，连接即将断开");
                    out.flush();
                }
            } catch (IOException ignored) {}
            try { s.close(); } catch (IOException ignored) {}
        }
        clientSockets.clear();

        // 4. 收尾
        try {
            if (!threadPool.awaitTermination(2, TimeUnit.SECONDS)) {
                threadPool.shutdownNow();
            }
        } catch (InterruptedException e) {
            threadPool.shutdownNow();
            Thread.currentThread().interrupt();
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

    private class ClientTask implements Runnable {
        private final Socket clientSocket;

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
                while (true) {
                    int msgType;
                    try {
                        msgType = in.readInt();
                    } catch (EOFException e) {
                        log(threadName + " 客户端 " + clientAddr + " 意外断开连接 (EOF)");
                        break;
                    } catch (IOException e) {
                        if (!clientSocket.isClosed()) {
                            log(threadName + " 读取消息类型时发生IO异常: " + e.getMessage());
                        }
                        break;
                    }

                    if (msgType == GameProtocol.MSG_TYPE_LEAVE) {
                        log(threadName + " 客户端 " + clientAddr + " 正常请求退出");
                        break;
                    }

                    switch (msgType) {
                        case GameProtocol.MSG_TYPE_JOIN -> {
                            log(threadName + " 客户端 " + clientAddr + " 加入游戏");
                        }
                        case GameProtocol.MSG_TYPE_CHOICE -> {
                            try {
                                int clientChoice = in.readInt();

                                if (!GameProtocol.isValidChoice(clientChoice)) {
                                    synchronized (clientSocket) {
                                        out.writeInt(GameProtocol.MSG_TYPE_ERROR);
                                        out.writeUTF("无效的选择");
                                        out.flush();
                                    }
                                    break;
                                }

                                int serverChoice = GameLogic.getServerChoice();
                                int result = GameLogic.calculateResult(clientChoice, serverChoice);
                                String description = GameLogic.getResultDescription(clientChoice, serverChoice, result);

                                // 核心修复：整帧加锁，防止与 stopServer() 里的广播线程交错写流
                                synchronized (clientSocket) {
                                    out.writeInt(GameProtocol.MSG_TYPE_RESULT);
                                    out.writeInt(serverChoice);
                                    out.writeInt(result);
                                    out.writeUTF(description);
                                    out.flush();
                                }
                                log(threadName + " 处理结果: " + description);

                            } catch (EOFException e) {
                                log(threadName + " 读取客户端出拳选择时，连接意外断开");
                                break;
                            } catch (IOException e) {
                                log(threadName + " 处理出拳选择时发生IO异常: " + e.getMessage());
                                try {
                                    synchronized (clientSocket) {
                                        out.writeInt(GameProtocol.MSG_TYPE_ERROR);
                                        out.writeUTF("服务器处理出拳时发生网络错误");
                                        out.flush();
                                    }
                                } catch (IOException ignored) {}
                            } catch (Exception e) {
                                log(threadName + " 处理出拳选择时发生内部错误: " + e.getMessage());
                                try {
                                    synchronized (clientSocket) {
                                        out.writeInt(GameProtocol.MSG_TYPE_ERROR);
                                        out.writeUTF("服务器内部计算错误");
                                        out.flush();
                                    }
                                } catch (IOException ignored) {}
                            }
                        }
                        default -> {
                            log(threadName + " 收到未知的消息类型: " + msgType + " (来自 " + clientAddr + ")");
                            try {
                                synchronized (clientSocket) {
                                    out.writeInt(GameProtocol.MSG_TYPE_ERROR);
                                    out.writeUTF("未知的消息类型");
                                    out.flush();
                                }
                            } catch (IOException ignored) {}
                        }
                    }
                }
            } catch (Exception e) {
                log(threadName + " 处理客户端 " + clientAddr + " 发生严重异常: " + e.getMessage());
            } finally {
                clientSockets.remove(clientSocket); // 注销放在 finally 最前面
                try {
                    if (clientSocket != null && !clientSocket.isClosed()) {
                        clientSocket.close();
                    }
                } catch (IOException e) {
                    log(threadName + " 关闭 Socket 时发生异常: " + e.getMessage());
                }
                activeClients.decrementAndGet();
                updatePoolStatus();
                log(threadName + " 客户端处理完成: " + clientAddr);
            }
        }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new RPSServerGUI());
    }
}