import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.net.*;
import java.util.List;

/**
 * 实验二：TCP协议Socket编程（一客户一线程）
 * Echo客户端 - 带Swing图形界面
 * 使用SwingWorker在后台线程中处理网络通信
 * 界面包含：服务器地址、端口、消息条数输入框
 * 可以批量发送消息测试服务器性能
 */
public class EchoClient {
    // 界面组件
    private JFrame frame;
    private JTextField serverField;
    private JTextField portField;
    private JTextField countField;
    private JTextArea logArea;
    private JButton connectButton;
    private JButton sendButton;
    private JScrollPane scrollPane;

    // 网络组件
    private Socket socket;
    private ClientThread clientThread;

    public EchoClient() {
        initializeUI();
    }

    /**
     * 初始化界面
     */
    private void initializeUI() {
        frame = new JFrame("Echo客户端 - 一客户一线程模型");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setSize(600, 500);
        frame.setLocationRelativeTo(null);

        // 主面板
        JPanel mainPanel = new JPanel(new BorderLayout(5, 5));
        mainPanel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        // 顶部输入面板
        JPanel inputPanel = new JPanel(new GridLayout(3, 2, 5, 5));

        inputPanel.add(new JLabel("服务器地址:"));
        serverField = new JTextField("localhost", 20);
        inputPanel.add(serverField);

        inputPanel.add(new JLabel("端口:"));
        portField = new JTextField("8888", 20);
        inputPanel.add(portField);

        inputPanel.add(new JLabel("发送条数:"));
        countField = new JTextField("100", 20);
        inputPanel.add(countField);

        mainPanel.add(inputPanel, BorderLayout.NORTH);

        // 中间日志区域
        logArea = new JTextArea(15, 50);
        logArea.setEditable(false);
        logArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        scrollPane = new JScrollPane(logArea);
        mainPanel.add(scrollPane, BorderLayout.CENTER);

        // 底部按钮面板
        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 5));
        connectButton = new JButton("连接服务器");
        sendButton = new JButton("批量发送");
        sendButton.setEnabled(false);

        buttonPanel.add(connectButton);
        buttonPanel.add(sendButton);
        mainPanel.add(buttonPanel, BorderLayout.SOUTH);

        frame.add(mainPanel);

        // 连接按钮事件
        connectButton.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                connectToServer();
            }
        });

        // 发送按钮事件
        sendButton.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                startSending();
            }
        });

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
            // 关闭前确保旧的 worker 被清理
            if (clientThread != null) {
                clientThread.cancel(true);
            }
            log("连接服务器 " + server + ":" + port + " 成功");
            connectButton.setEnabled(false);
            sendButton.setEnabled(true);
        } catch (IOException e) {
            log("连接失败: " + e.getMessage());
            JOptionPane.showMessageDialog(frame, "连接失败: " + e.getMessage(), "错误", JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * 开始批量发送消息
     * 使用SwingWorker在后台线程中执行，避免阻塞界面
     */
    private void startSending() {
        int count;
        try {
            count = Integer.parseInt(countField.getText().trim());
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(frame, "消息条数格式不正确！", "错误", JOptionPane.ERROR_MESSAGE);
            return;
        }

        if (socket == null || socket.isClosed()) {
            log("请先连接到服务器！");
            return;
        }

        sendButton.setEnabled(false);
        log("开始批量发送 " + count + " 条消息...");

        // 创建SwingWorker任务线程，实现一客户一线程
        // 构造函数会抛出 IOException，用 try-catch 包裹
        final ClientThread worker;
        try {
            worker = new ClientThread(socket, count, logArea);
        } catch (IOException e) {
            log("创建发送任务失败: " + e.getMessage());
            sendButton.setEnabled(true);
            return;
        }
        clientThread = worker;

        // 启动任务线程
        worker.execute();

        // 任务完成后恢复按钮状态
        new Thread(() -> {
            try {
                worker.get(); // 等待任务完成
                SwingUtilities.invokeLater(() -> {
                    sendButton.setEnabled(true);
                    log("批量发送完成");
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> {
                    sendButton.setEnabled(true);
                    log("发送异常: " + e.getMessage());
                });
            }
        }).start();
    }

    /**
     * 在日志区域追加信息（线程安全）
     */
    private void log(String message) {
        SwingUtilities.invokeLater(() -> {
            logArea.append(message + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    public static void main(String[] args) {
        // 在EDT中创建界面
        SwingUtilities.invokeLater(() -> {
            new EchoClient();
        });
    }
}
