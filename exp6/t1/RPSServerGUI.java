import javax.swing.*;
import java.awt.*;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.util.Iterator;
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

    private ServerSocketChannel serverSocket;
    private Selector selector;
    private ExecutorService threadPool;
    private volatile boolean running;
    private Thread acceptThread;

    private final AtomicInteger activeClients = new AtomicInteger(0);
    private final AtomicInteger totalClients = new AtomicInteger(0);

    private final Set<Connection> clientSockets = ConcurrentHashMap.newKeySet();

    public RPSServerGUI() {
        initializeUI();
    }

    private void initializeUI() {
        frame = new JFrame("骰子比大小服务器");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setSize(600, 500);
        frame.setLocationRelativeTo(null);

        JPanel mainPanel = new JPanel(new BorderLayout(10, 10));
        mainPanel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel configPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 5));
        configPanel.add(new JLabel("端口:"));
        portField = new JTextField("10220", 6);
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
            serverSocket = ServerSocketChannel.open();
            serverSocket.bind(new InetSocketAddress(port));
            serverSocket.configureBlocking(false);
            selector = Selector.open();
            serverSocket.register(selector, SelectionKey.OP_ACCEPT);
            threadPool = Executors.newFixedThreadPool(poolSize);
            running = true;

            statusLabel.setText("服务器状态: 运行中 (端口 " + port + ")");
            startButton.setEnabled(false);
            stopButton.setEnabled(true);
            portField.setEnabled(false);
            poolSizeField.setEnabled(false);

            log("服务器启动，端口: " + port + "，线程池大小: " + poolSize);

            acceptThread = new Thread(this::eventLoop);
            acceptThread.setDaemon(true);
            acceptThread.start();

        } catch (IOException e) {
            log("启动失败: " + e.getMessage());
            JOptionPane.showMessageDialog(frame, "启动失败: " + e.getMessage(), "错误", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void eventLoop() {
        while (running) {
            try {
                selector.select(500);
            } catch (ClosedSelectorException e) {
                break;
            } catch (IOException e) {
                if (running) log("选择器异常: " + e.getMessage());
                continue;
            }
            Iterator<SelectionKey> it = selector.selectedKeys().iterator();
            while (it.hasNext()) {
                SelectionKey key = it.next();
                it.remove();
                try {
                    if (!key.isValid()) continue;
                    if (key.isAcceptable()) {
                        handleAccept(key);
                    } else if (key.isReadable()) {
                        handleRead(key);
                    } else if (key.isWritable()) {
                        handleWrite(key);
                    }
                } catch (Exception e) {
                    Object att = key.attachment();
                    if (att instanceof Connection conn) closeConnection(conn);
                }
            }
        }
        try { selector.close(); } catch (IOException ignored) {}
    }

    private void handleAccept(SelectionKey key) throws IOException {
        ServerSocketChannel ssc = (ServerSocketChannel) key.channel();
        SocketChannel sc = ssc.accept();
        if (sc == null) return;
        sc.configureBlocking(false);
        Connection conn = new Connection(sc);
        sc.register(selector, SelectionKey.OP_READ, conn);
        clientSockets.add(conn);
        totalClients.incrementAndGet();
        activeClients.incrementAndGet();
        updatePoolStatus();
        log("新客户端连接: " + conn.addr);
    }

    private void handleRead(SelectionKey key) {
        Connection conn = (Connection) key.attachment();
        try {
            int n = conn.channel.read(conn.readBuf);
            if (n == -1) {
                closeConnection(conn);
                return;
            }
            if (n == 0) return;
            conn.readBuf.flip();
            parseMessages(conn);
            if (!conn.closed) conn.readBuf.compact();
        } catch (IOException e) {
            closeConnection(conn);
        }
    }

    private void parseMessages(Connection conn) {
        ByteBuffer buf = conn.readBuf;
        while (buf.remaining() >= 4) {
            int start = buf.position();
            int msgType = buf.getInt(start);
            int need = (msgType == GameProtocol.MSG_TYPE_CHOICE) ? 8 : 4;
            if (buf.remaining() < need) break;
            buf.getInt();
            if (msgType == GameProtocol.MSG_TYPE_LEAVE) {
                log("客户端 " + conn.addr + " 正常请求退出");
                closeConnection(conn);
                return;
            } else if (msgType == GameProtocol.MSG_TYPE_JOIN) {
                log("客户端 " + conn.addr + " 加入游戏");
            } else if (msgType == GameProtocol.MSG_TYPE_CHOICE) {
                int clientChoice = buf.getInt();
                handleChoice(conn, clientChoice);
            } else {
                log("收到未知的消息类型: " + msgType + " (来自 " + conn.addr + ")");
                send(conn, buildError("未知的消息类型"));
            }
        }
    }

    private void handleChoice(Connection conn, int clientChoice) {
        if (conn.closed || conn.closeAfterWrite) return;
        if (!GameProtocol.isValidChoice(clientChoice)) {
            send(conn, buildError("无效的选择"));
            return;
        }
        int remaining = conn.remainingRounds.decrementAndGet();
        if (remaining < 0) {
            send(conn, buildGameOver());
            conn.closeAfterWrite = true;
            return;
        }
        try {
            threadPool.submit(() -> {
                GameProtocol.DICE_NUM clientChoiceNum = GameLogic.getClientChoice();
                GameProtocol.DICE_NUM serverChoice = GameLogic.getServerChoice();
                int result = GameLogic.calculateResult(clientChoiceNum, serverChoice);
                String description = GameLogic.getResultDescription(clientChoiceNum, serverChoice, result);
                send(conn, buildResult(clientChoiceNum, serverChoice, result, description));
                log(Thread.currentThread().getName() + " 处理结果: " + description);
            });
        } catch (RejectedExecutionException ignored) {}
    }

    private void send(Connection conn, ByteBuffer buf) {
        synchronized (conn) {
            if (conn.closed) return;
            conn.writeQueue.add(buf);
            flushWrites(conn);
        }
    }

    private void flushWrites(Connection conn) {
        try {
            while (true) {
                ByteBuffer buf = conn.writeQueue.peek();
                if (buf == null) break;
                conn.channel.write(buf);
                if (!buf.hasRemaining()) {
                    conn.writeQueue.poll();
                } else {
                    break;
                }
            }
            SelectionKey key = conn.channel.keyFor(selector);
            if (key != null && key.isValid()) {
                if (conn.writeQueue.isEmpty()) {
                    key.interestOps(key.interestOps() & ~SelectionKey.OP_WRITE);
                    if (conn.closeAfterWrite) closeConnection(conn);
                } else {
                    key.interestOps(key.interestOps() | SelectionKey.OP_WRITE);
                }
            } else if (conn.closeAfterWrite) {
                closeConnection(conn);
            }
        } catch (Exception e) {
            closeConnection(conn);
        }
    }

    private void handleWrite(SelectionKey key) {
        Connection conn = (Connection) key.attachment();
        synchronized (conn) {
            flushWrites(conn);
        }
    }

    private void closeConnection(Connection conn) {
        synchronized (conn) {
            if (conn.closed) return;
            conn.closed = true;
            clientSockets.remove(conn);
            try {
                SelectionKey key = conn.channel.keyFor(selector);
                if (key != null) key.cancel();
                conn.channel.close();
            } catch (Exception ignored) {}
        }
        activeClients.decrementAndGet();
        updatePoolStatus();
        log("客户端处理完成: " + conn.addr);
    }

    private ByteBuffer buildResult(GameProtocol.DICE_NUM clientChoice, GameProtocol.DICE_NUM serverChoice, int result, String description) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(GameProtocol.MSG_TYPE_RESULT);
            dos.writeInt(clientChoice.getValue());
            dos.writeInt(serverChoice.getValue());
            dos.writeInt(result);
            dos.writeUTF(description);
            dos.flush();
            return ByteBuffer.wrap(baos.toByteArray());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private ByteBuffer buildError(String msg) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(GameProtocol.MSG_TYPE_ERROR);
            dos.writeUTF(msg);
            dos.flush();
            return ByteBuffer.wrap(baos.toByteArray());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private ByteBuffer buildGameOver() {
        ByteBuffer buf = ByteBuffer.allocate(4);
        buf.putInt(GameProtocol.MSG_TYPE_GAME_OVER);
        buf.flip();
        return buf;
    }

    private ByteBuffer buildShutdown(String msg) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(GameProtocol.MSG_TYPE_SERVER_SHUTDOWN);
            dos.writeUTF(msg);
            dos.flush();
            return ByteBuffer.wrap(baos.toByteArray());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private void stopServer() {
        running = false;

        try {
            if (serverSocket != null && serverSocket.isOpen()) serverSocket.close();
        } catch (IOException ignored) {}

        threadPool.shutdown();

        ByteBuffer shutdownBase = buildShutdown("服务器正在关闭，连接即将断开");
        for (Connection conn : clientSockets) {
            conn.closeAfterWrite = true;
            send(conn, shutdownBase.duplicate());
        }
        try {
            if (selector != null) selector.wakeup();
        } catch (Exception ignored) {}

        try {
            if (acceptThread != null) acceptThread.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        for (Connection conn : clientSockets) closeConnection(conn);
        clientSockets.clear();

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

    private class Connection {
        final SocketChannel channel;
        final String addr;
        final ByteBuffer readBuf = ByteBuffer.allocate(8192);
        final ConcurrentLinkedQueue<ByteBuffer> writeQueue = new ConcurrentLinkedQueue<>();
        final AtomicInteger remainingRounds = new AtomicInteger(GameProtocol.Total_Rounds);
        volatile boolean closed;
        volatile boolean closeAfterWrite;

        Connection(SocketChannel channel) {
            this.channel = channel;
            String a;
            try { a = String.valueOf(channel.getRemoteAddress()); }
            catch (IOException e) { a = "unknown"; }
            this.addr = a;
        }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new RPSServerGUI());
    }
}