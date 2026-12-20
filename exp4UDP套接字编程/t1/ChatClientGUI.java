import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.util.List;

/**
 * 实验四：UDP 套接字编程
 * 聊天客户端图形界面版 - Swing GUI
 *
 * 在命令行版 ChatClient 基础上，提供图形界面：
 * - 登录面板：用户名/密码/服务器地址端口
 * - 聊天区域：显示群聊/私聊/聊天室/系统消息
 * - 私聊下拉框：根据服务器推送的在线用户列表自动填充
 * - 输入区域：直接输入为群聊；"/" 开头为命令（与命令行客户端一致），
 *   支持 /msg /newroom /join /leave /delroom /rooms /room /history /users
 * - 历史记录按钮：向服务器发起查询（按日期/好友/room:房间名）
 */
public class ChatClientGUI {

    private ChatClient chatClient;
    private String username;

    /** 最近一次在线用户列表缓存（主界面创建后应用，避免响应早于界面到达） */
    private List<String> lastKnownUsers = null;

    // 界面组件
    private JFrame frame;
    private JTextArea chatArea;
    private JTextField inputField;
    private JComboBox<String> targetUserBox;
    private JTextField historyField;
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
            int port;
            try {
                port = Integer.parseInt(portField.getText().trim());
            } catch (NumberFormatException ex) {
                JOptionPane.showMessageDialog(dialog, "端口必须是数字", "输入错误", JOptionPane.ERROR_MESSAGE);
                return;
            }
            if (user.isEmpty() || pwd.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "用户名和密码不能为空", "提示", JOptionPane.WARNING_MESSAGE);
                return;
            }
            chatClient = new ChatClient(host, port, user);
            username = user;
            chatClient.setMessageListener(new ChatClient.MessageListener() {
                @Override
                public void onMessage(ChatMessage msg) {
                    SwingUtilities.invokeLater(() -> appendChat(formatChat(msg)));
                }

                @Override
                public void onSystem(String text) {
                    SwingUtilities.invokeLater(() -> appendChat("[系统] " + text + "\n"));
                }

                @Override
                public void onUserList(List<String> users) {
                    SwingUtilities.invokeLater(() -> updateUserBox(users));
                }
            });
            // 登录是网络阻塞操作，放到后台线程执行，避免卡死界面（EDT）
            okButton.setEnabled(false);
            okButton.setText("登录中...");
            new Thread(() -> {
                final boolean ok = chatClient.start(pwd);
                SwingUtilities.invokeLater(() -> {
                    okButton.setEnabled(true);
                    okButton.setText("登录");
                    if (ok) {
                        dialog.dispose();
                        showMainFrame();
                    } else {
                        String reason = chatClient.getLastError() != null ? chatClient.getLastError() : "未知错误";
                        JOptionPane.showMessageDialog(dialog,
                                "登录失败：" + reason + "（请确认服务器已启动、地址与端口正确、用户名未被其他客户端占用）",
                                "登录失败", JOptionPane.ERROR_MESSAGE);
                    }
                });
            }, "login-thread").start();
        });

        dialog.setVisible(true);
    }

    /** 聊天消息加前缀显示 */
    private String formatChat(ChatMessage msg) {
        String prefix;
        switch (msg.getCommand()) {
            case ChatMessage.CMD_PRIVATE:
                prefix = "[私聊] ";
                break;
            case ChatMessage.CMD_ROOM_MSG:
                prefix = "[房间:" + msg.getReceiver() + "] ";
                break;
            default:
                prefix = "[群聊] ";
                break;
        }
        return prefix + msg.toString();
    }

    /**
     * 根据在线用户列表更新私聊下拉框（保留当前选择）
     */
    private void updateUserBox(List<String> users) {
        lastKnownUsers = users; // 缓存，供主界面创建后应用
        if (targetUserBox == null) {
            return; // 登录响应早于主界面创建，等 showMainFrame 应用缓存
        }
        String current = (String) targetUserBox.getSelectedItem();
        targetUserBox.removeAllItems();
        targetUserBox.addItem("[群聊]");
        for (String u : users) {
            if (!u.equals(username)) {
                targetUserBox.addItem(u);
            }
        }
        // 恢复之前的选择（若该用户仍在线）
        if (current != null) {
            for (int i = 0; i < targetUserBox.getItemCount(); i++) {
                if (current.equals(targetUserBox.getItemAt(i))) {
                    targetUserBox.setSelectedIndex(i);
                    break;
                }
            }
        }
    }

    /**
     * 显示主聊天窗口
     */
    private void showMainFrame() {
        frame = new JFrame("聊天室 - " + username);
        // 关闭时先调用 stop() 发送 LOGOUT 并关闭 socket，再退出 JVM。
        // 若直接用 EXIT_ON_CLOSE，socket 不会被关闭、服务器端该用户也会一直残留在线。
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (chatClient != null) {
                    chatClient.stop();
                }
                frame.dispose();
                System.exit(0);
            }
        });
        frame.setSize(620, 520);
        frame.setLocationRelativeTo(null);
        frame.setLayout(new BorderLayout(5, 5));

        // 顶部工具条
        JToolBar toolBar = new JToolBar();
        toolBar.setFloatable(false);
        usersButton = new JButton("在线用户");
        historyButton = new JButton("查询历史");
        historyField = new JTextField(14);
        historyField.setToolTipText("日期(2026-12-20) / 好友名 / room:房间名");
        toolBar.add(usersButton);
        toolBar.addSeparator();
        toolBar.add(new JLabel(" 历史: "));
        toolBar.add(historyField);
        toolBar.add(historyButton);
        frame.add(toolBar, BorderLayout.NORTH);

        // 聊天显示区
        chatArea = new JTextArea(20, 60);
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
        if (lastKnownUsers != null) {
            updateUserBox(lastKnownUsers); // 应用登录期间已到达的在线用户列表
        }
        targetPanel.add(new JLabel("（/ 开头为命令，如 /join 房间名）"));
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
        appendChat("欢迎 " + username + "！直接输入为群聊；/ 开头为命令。\n");
        appendChat("命令: /msg 用户 内容 | /newroom 房间 | /join 房间 | /leave 房间 | "
                + "/delroom 房间 | /rooms | /room 房间 内容 | /history 查询 | /users\n");
    }

    /**
     * 发送消息："/" 开头走命令解析；否则按下拉框选择群聊或私聊
     */
    private void sendMessage() {
        String text = inputField.getText().trim();
        if (text.isEmpty()) return;
        inputField.setText("");

        if (text.startsWith("/")) {
            // 命令交给 ChatClient 统一处理（与命令行客户端一致）
            chatClient.handleCommand(text);
            return;
        }

        String target = (String) targetUserBox.getSelectedItem();
        if (target == null || "[群聊]".equals(target)) {
            chatClient.sendPublic(text);
        } else {
            chatClient.sendPrivate(target, text);
        }
    }

    /**
     * 追加聊天内容
     */
    private void appendChat(String text) {
        chatArea.append(text + "\n");
        chatArea.setCaretPosition(chatArea.getDocument().getLength());
    }

    /**
     * 查询历史记录：向服务器发起 HISTORY 查询，结果通过 onSystem 回调显示
     */
    private void queryHistory() {
        String q = historyField.getText().trim();
        if (q.isEmpty()) {
            JOptionPane.showMessageDialog(frame,
                    "请输入查询条件：日期(如 2026-12-20)、好友名 或 room:房间名",
                    "查询历史", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        chatClient.requestHistory(q);
    }
}
