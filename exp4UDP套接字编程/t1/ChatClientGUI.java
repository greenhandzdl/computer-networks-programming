import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.io.IOException;
import java.net.DatagramPacket;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * 实验四：UDP 套接字编程
 * 聊天客户端图形界面版 - Swing GUI
 *
 * 在命令行版 ChatClient 基础上，提供图形界面：
 * - 登录面板：用户名/密码/服务器地址端口
 * - 聊天区域：显示群聊/私聊/系统消息
 * - 输入区域：发送群聊；私聊通过下拉选择目标用户
 * - 功能按钮：查看在线用户、历史记录
 */
public class ChatClientGUI {

    private ChatClient chatClient;
    private String username;

    // 界面组件
    private JFrame frame;
    private JTextArea chatArea;
    private JTextField inputField;
    private JComboBox<String> targetUserBox;
    private JComboBox<String> historyBox;
    private JButton sendButton;
    private JButton usersButton;
    private JButton historyButton;

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            new ChatClientGUI().showLoginDialog();
        });
    }

    /**
     * 显示登录对话框
     */
    private void showLoginDialog() {
        JDialog dialog = new JDialog();
        dialog.setTitle("登录聊天室");
        dialog.setModal(true);
        dialog.setSize(320, 240);
        dialog.setLocationRelativeTo(null);
        dialog.setLayout(new GridLayout(5, 2, 8, 8));
        ((JComponent) dialog.getContentPane()).setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JTextField userField = new JTextField();
        JPasswordField pwdField = new JPasswordField();
        JTextField hostField = new JTextField("localhost");
        JTextField portField = new JTextField("9877");

        dialog.add(new JLabel("用户名:"));
        dialog.add(userField);
        dialog.add(new JLabel("密码:"));
        dialog.add(pwdField);
        dialog.add(new JLabel("服务器:"));
        dialog.add(hostField);
        dialog.add(new JLabel("端口:"));
        dialog.add(portField);

        JButton okButton = new JButton("登录");
        dialog.add(new JLabel());
        dialog.add(okButton);

        okButton.addActionListener(e -> {
            String user = userField.getText().trim();
            String pwd = new String(pwdField.getPassword());
            String host = hostField.getText().trim();
            int port = Integer.parseInt(portField.getText().trim());
            if (user.isEmpty() || pwd.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "用户名和密码不能为空", "提示", JOptionPane.WARNING_MESSAGE);
                return;
            }
            chatClient = new ChatClient(host, port, user);
            username = user;
            chatClient.setMessageListener(new ChatClient.MessageListener() {
                @Override
                public void onMessage(ChatMessage msg) {
                    SwingUtilities.invokeLater(() -> appendChat(msg.toString()));
                }
                @Override
                public void onSystem(String text) {
                    SwingUtilities.invokeLater(() -> appendChat("[系统] " + text));
                }
            });
            if (chatClient.start(pwd)) {
                dialog.dispose();
                showMainFrame();
            }
        });

        dialog.setVisible(true);
    }

    /**
     * 显示主聊天窗口
     */
    private void showMainFrame() {
        frame = new JFrame("聊天室 - " + username);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setSize(560, 460);
        frame.setLocationRelativeTo(null);
        frame.setLayout(new BorderLayout(5, 5));

        // 顶部工具条
        JToolBar toolBar = new JToolBar();
        toolBar.setFloatable(false);
        usersButton = new JButton("在线用户");
        historyButton = new JButton("历史记录");
        historyBox = new JComboBox<>(new String[]{"2026-11-24", "PUBLIC"});
        historyBox.setEditable(true);
        toolBar.add(usersButton);
        toolBar.addSeparator();
        toolBar.add(new JLabel(" 查询历史: "));
        toolBar.add(historyBox);
        toolBar.add(historyButton);
        frame.add(toolBar, BorderLayout.NORTH);

        // 聊天显示区
        chatArea = new JTextArea(18, 50);
        chatArea.setEditable(false);
        chatArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        frame.add(new JScrollPane(chatArea), BorderLayout.CENTER);

        // 底部输入区
        JPanel inputPanel = new JPanel(new BorderLayout(5, 5));
        ((JComponent) inputPanel).setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));

        JPanel targetPanel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        targetPanel.add(new JLabel("发送给:"));
        targetUserBox = new JComboBox<>(new String[]{"[群聊]"});
        targetPanel.add(targetUserBox);
        inputPanel.add(targetPanel, BorderLayout.NORTH);

        JPanel sendPanel = new JPanel(new BorderLayout(5, 0));
        inputField = new JTextField();
        sendButton = new JButton("发送");
        sendPanel.add(inputField, BorderLayout.CENTER);
        sendPanel.add(sendButton, BorderLayout.EAST);
        inputPanel.add(sendPanel, BorderLayout.CENTER);

        frame.add(inputPanel, BorderLayout.SOUTH);

        // 事件
        sendButton.addActionListener(e -> sendMessage());
        inputField.addActionListener(e -> sendMessage());
        usersButton.addActionListener(e -> chatClient.requestUserList());
        historyButton.addActionListener(e -> queryHistory());

        frame.setVisible(true);
    }

    /**
     * 发送消息：目标为[群聊]时走群聊，否则私聊
     */
    private void sendMessage() {
        String text = inputField.getText().trim();
        if (text.isEmpty()) return;
        String target = (String) targetUserBox.getSelectedItem();
        if ("[群聊]".equals(target)) {
            chatClient.sendPublic(text);
        } else {
            chatClient.sendPrivate(target, text);
        }
        inputField.setText("");
    }

    /**
     * 追加聊天内容
     */
    private void appendChat(String text) {
        chatArea.append(text + "\n");
        chatArea.setCaretPosition(chatArea.getDocument().getLength());
    }

    /**
     * 查询历史记录（客户端发起，本地简单展示说明）
     */
    private void queryHistory() {
        String q = (String) historyBox.getSelectedItem();
        appendChat("[提示] 服务器端已保存历史记录，查询请使用 /history " + q
                + "（命令行版支持）或查看 chat_history 目录。");
    }
}
