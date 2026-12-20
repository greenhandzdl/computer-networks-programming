import javax.swing.*;
import javax.swing.text.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List; // 显式导入，消除与 java.awt.List 的歧义

/**
 * 实验四：UDP 套接字编程
 * 聊天客户端图形界面版（QQ 风格）- Swing GUI
 *
 * 无需输入任何命令，全部通过鼠标点击完成：
 * - 左侧边栏：群聊入口、在线用户列表（点击私聊）、聊天室列表（点击群聊）
 * - 聊天室管理按钮：创建 / 加入 / 退出 / 删除（弹窗输入，无需命令）
 * - 中间：当前会话的消息记录（不同发送者着色、时间戳），按会话分别保存历史
 * - 底部：消息输入框 + 发送按钮（回车发送）
 * - 顶部工具栏：刷新在线 / 刷新聊天室 / 查询历史 / 注销
 *
 * 消息路由：群聊→"群聊"会话；私聊→与对方的会话；聊天室消息→对应房间会话。
 */
public class ChatClientGUI {

    private static final String CONV_GROUP = "ALL";
    private static final String NL = System.lineSeparator();

    private volatile ChatClient chatClient;
    private volatile String username;

    /** 每个会话的消息历史：key 为会话 ID（ALL / P:用户 / R:房间） */
    private final Map<String, List<MsgRecord>> histories = new HashMap<>();
    private String currentConv = CONV_GROUP;

    // 侧栏
    private DefaultListModel<String> userModel;
    private DefaultListModel<String> roomModel;
    private JList<String> userList;
    private JList<String> roomList;
    private boolean suppressSelection = false;

    // 聊天区
    private JTextPane chatPane;
    private JTextField inputField;
    private JLabel targetLabel;
    private JFrame frame;

    // 文本样式
    private AttributeSet tsAttrs, contentAttrs, mySenderAttrs, sysAttrs;
    private final Map<String, AttributeSet> userSenderAttrs = new HashMap<>();

    /** 一条消息记录 */
    private static class MsgRecord {
        final String sender, content, time;
        final boolean mine, system;
        MsgRecord(String sender, String content, String time, boolean mine, boolean system) {
            this.sender = sender;
            this.content = content;
            this.time = time;
            this.mine = mine;
            this.system = system;
        }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new ChatClientGUI().showLoginDialog());
    }

    // ==================== 登录 ====================

    private void showLoginDialog() {
        JDialog dialog = new JDialog();
        dialog.setTitle("登录聊天室");
        dialog.setModal(true);
        dialog.setSize(340, 250);
        dialog.setLocationRelativeTo(null);
        dialog.setLayout(new GridLayout(5, 2, 8, 8));
        ((JComponent) dialog.getContentPane()).setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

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
            // 在 EDT 上创建客户端并设置监听器，再交由后台线程登录（避免卡死界面）
            chatClient = new ChatClient(host, port, user);
            username = user;
            chatClient.setMessageListener(makeListener());
            okButton.setEnabled(false);
            okButton.setText("登录中...");
            new Thread(() -> {
                boolean ok = chatClient.start(pwd);
                SwingUtilities.invokeLater(() -> {
                    okButton.setEnabled(true);
                    okButton.setText("登录");
                    if (ok) {
                        dialog.dispose();
                        showMainFrame();
                        chatClient.requestRoomList(); // 拉取聊天室列表填充侧栏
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

    // ==================== 主界面 ====================

    private void showMainFrame() {
        histories.clear();
        currentConv = CONV_GROUP;
        initStyles();

        frame = new JFrame("聊天室 - " + username);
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
        frame.setSize(860, 620);
        frame.setLocationRelativeTo(null);
        frame.setLayout(new BorderLayout());

        frame.add(buildToolbar(), BorderLayout.NORTH);
        frame.add(buildSidebar(), BorderLayout.WEST);
        frame.add(buildChatArea(), BorderLayout.CENTER);

        renderConversation();
        addMessage(CONV_GROUP, new MsgRecord("系统", "欢迎 " + username + "！点击左侧联系人或聊天室开始聊天。", nowTime(), false, true));

        frame.setVisible(true);
        inputField.requestFocusInWindow();
    }

    private JComponent buildToolbar() {
        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        toolbar.add(new JLabel("已登录: " + username));
        JButton refreshUsers = new JButton("刷新在线");
        refreshUsers.addActionListener(e -> { if (chatClient != null) chatClient.requestUserList(); });
        JButton refreshRooms = new JButton("刷新聊天室");
        refreshRooms.addActionListener(e -> { if (chatClient != null) chatClient.requestRoomList(); });
        JButton history = new JButton("查询历史");
        history.addActionListener(e -> queryHistory());
        JButton logout = new JButton("注销");
        logout.addActionListener(e -> doLogout());
        toolbar.add(refreshUsers);
        toolbar.add(refreshRooms);
        toolbar.add(history);
        toolbar.add(logout);
        return toolbar;
    }

    private JComponent buildSidebar() {
        JPanel sidebar = new JPanel(new BorderLayout(0, 6));
        sidebar.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        sidebar.setPreferredSize(new Dimension(220, 0));

        JButton groupBtn = new JButton("群聊（所有人）");
        groupBtn.addActionListener(e -> switchConversation(CONV_GROUP));
        sidebar.add(groupBtn, BorderLayout.NORTH);

        userModel = new DefaultListModel<>();
        userList = makeList(userModel, "👤");
        userList.setVisibleRowCount(10);
        JPanel usersPanel = new JPanel(new BorderLayout(0, 4));
        usersPanel.add(new JLabel("  在线用户"), BorderLayout.NORTH);
        usersPanel.add(new JScrollPane(userList), BorderLayout.CENTER);

        roomModel = new DefaultListModel<>();
        roomList = makeList(roomModel, "💬");
        roomList.setVisibleRowCount(6);
        JScrollPane roomsScroll = new JScrollPane(roomList);

        JPanel roomButtons = new JPanel(new GridLayout(2, 2, 4, 4));
        roomButtons.add(makeButton("创建聊天室", e -> createRoom()));
        roomButtons.add(makeButton("加入聊天室", e -> joinRoom()));
        roomButtons.add(makeButton("退出房间", e -> leaveRoom()));
        roomButtons.add(makeButton("删除房间", e -> deleteRoom()));

        JPanel roomsPanel = new JPanel(new BorderLayout(0, 4));
        roomsPanel.add(new JLabel("  聊天室"), BorderLayout.NORTH);
        roomsPanel.add(roomsScroll, BorderLayout.CENTER);
        roomsPanel.add(roomButtons, BorderLayout.SOUTH);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, usersPanel, roomsPanel);
        split.setResizeWeight(0.55);
        split.setDividerLocation(240);
        sidebar.add(split, BorderLayout.CENTER);

        // 选择监听（程序化更新列表时用 suppressSelection 避免误切会话）
        userList.addListSelectionListener(e -> {
            if (suppressSelection || e.getValueIsAdjusting()) return;
            String u = userList.getSelectedValue();
            if (u != null) switchConversation("P:" + u);
        });
        roomList.addListSelectionListener(e -> {
            if (suppressSelection || e.getValueIsAdjusting()) return;
            String r = roomList.getSelectedValue();
            if (r != null) switchConversation("R:" + r);
        });

        return sidebar;
    }

    private JList<String> makeList(DefaultListModel<String> model, String icon) {
        JList<String> list = new JList<>(model);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> l, Object value, int index, boolean sel, boolean focus) {
                JLabel lb = (JLabel) super.getListCellRendererComponent(l, value, index, sel, focus);
                lb.setBorder(BorderFactory.createEmptyBorder(5, 10, 5, 8));
                if (value != null) {
                    lb.setText(icon + " " + value);
                }
                return lb;
            }
        });
        return list;
    }

    private JButton makeButton(String text, java.awt.event.ActionListener listener) {
        JButton b = new JButton(text);
        b.addActionListener(listener);
        return b;
    }

    private JComponent buildChatArea() {
        JPanel center = new JPanel(new BorderLayout(0, 6));
        center.setBorder(BorderFactory.createEmptyBorder(6, 0, 6, 6));

        targetLabel = new JLabel(" ", SwingConstants.LEFT);
        targetLabel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Color.LIGHT_GRAY),
                BorderFactory.createEmptyBorder(4, 4, 4, 4)));
        center.add(targetLabel, BorderLayout.NORTH);

        chatPane = new JTextPane();
        chatPane.setEditable(false);
        center.add(new JScrollPane(chatPane), BorderLayout.CENTER);

        JPanel inputPanel = new JPanel(new BorderLayout(6, 0));
        inputField = new JTextField();
        inputField.addActionListener(e -> sendCurrent());
        JButton sendBtn = new JButton("发送");
        sendBtn.addActionListener(e -> sendCurrent());
        inputPanel.add(inputField, BorderLayout.CENTER);
        inputPanel.add(sendBtn, BorderLayout.EAST);
        center.add(inputPanel, BorderLayout.SOUTH);

        return center;
    }

    // ==================== 会话与消息 ====================

    private String convIdForIncoming(ChatMessage msg) {
        String cmd = msg.getCommand();
        if (ChatMessage.CMD_PRIVATE.equals(cmd)) return "P:" + msg.getSender();
        if (ChatMessage.CMD_ROOM_MSG.equals(cmd)) return "R:" + msg.getReceiver();
        return CONV_GROUP;
    }

    private void addMessage(String convId, MsgRecord rec) {
        histories.computeIfAbsent(convId, k -> new ArrayList<>()).add(rec);
        if (convId.equals(currentConv)) {
            appendRecordToPane(rec);
        }
    }

    private void switchConversation(String convId) {
        currentConv = convId;
        renderConversation();
    }

    private void renderConversation() {
        StyledDocument d = chatPane.getStyledDocument();
        try {
            d.remove(0, d.getLength());
        } catch (BadLocationException e) {
            // 忽略
        }
        List<MsgRecord> records = histories.get(currentConv);
        if (records != null) {
            for (MsgRecord r : records) {
                appendRecordToDoc(r);
            }
        }
        targetLabel.setText(conversationTitle(currentConv));
        chatPane.setCaretPosition(d.getLength());
    }

    private void appendRecordToPane(MsgRecord r) {
        appendRecordToDoc(r);
        chatPane.setCaretPosition(chatPane.getStyledDocument().getLength());
    }

    private void appendRecordToDoc(MsgRecord r) {
        try {
            StyledDocument d = chatPane.getStyledDocument();
            int len = d.getLength();
            d.insertString(len, "[" + r.time + "] ", tsAttrs);
            if (r.system) {
                d.insertString(len, "-- " + r.content + " --" + NL, sysAttrs);
            } else {
                AttributeSet sa = r.mine ? mySenderAttrs : senderAttrsFor(r.sender);
                d.insertString(len, r.sender + ": ", sa);
                d.insertString(len, r.content + NL, contentAttrs);
            }
        } catch (BadLocationException e) {
            // 忽略
        }
    }

    private String conversationTitle(String convId) {
        if (CONV_GROUP.equals(convId)) return "群聊（所有人）";
        if (convId.startsWith("P:")) return "与 " + convId.substring(2) + " 私聊";
        if (convId.startsWith("R:")) return "聊天室：" + convId.substring(2);
        return convId;
    }

    private void sendCurrent() {
        if (chatClient == null) return;
        String text = inputField.getText().trim();
        if (text.isEmpty()) return;
        inputField.setText("");
        String time = nowTime();
        if (CONV_GROUP.equals(currentConv)) {
            chatClient.sendPublic(text);
            addMessage(CONV_GROUP, new MsgRecord("我", text, time, true, false));
        } else if (currentConv.startsWith("P:")) {
            chatClient.sendPrivate(currentConv.substring(2), text);
            addMessage(currentConv, new MsgRecord("我", text, time, true, false));
        } else if (currentConv.startsWith("R:")) {
            chatClient.sendRoom(currentConv.substring(2), text);
            addMessage(currentConv, new MsgRecord("我", text, time, true, false));
        }
    }

    // ==================== 监听器 ====================

    private ChatClient.MessageListener makeListener() {
        return new ChatClient.MessageListener() {
            @Override
            public void onMessage(ChatMessage msg) {
                SwingUtilities.invokeLater(() -> {
                    String convId = convIdForIncoming(msg);
                    addMessage(convId, new MsgRecord(msg.getSender(), msg.getContent(), msg.timeString(), false, false));
                });
            }

            @Override
            public void onUserList(List<String> users) {
                SwingUtilities.invokeLater(() -> updateUserList(users));
            }

            @Override
            public void onControl(ChatMessage msg) {
                SwingUtilities.invokeLater(() -> handleControl(msg));
            }
        };
    }

    private void handleControl(ChatMessage msg) {
        String cmd = msg.getCommand();
        if (cmd == null) return;
        switch (cmd) {
            case ChatMessage.CMD_ROOM_LIST:
                updateRoomList(splitComma(msg.getContent()));
                break;
            case ChatMessage.CMD_ROOM_OK:
                addMessage(currentConv, new MsgRecord("系统", msg.getContent(), nowTime(), false, true));
                if (chatClient != null) chatClient.requestRoomList(); // 操作成功后刷新房间列表
                break;
            case ChatMessage.CMD_ROOM_FAIL:
                JOptionPane.showMessageDialog(frame, msg.getContent(), "操作失败", JOptionPane.WARNING_MESSAGE);
                break;
            case ChatMessage.CMD_SYSTEM:
                addMessage(currentConv, new MsgRecord("系统", msg.getContent(), nowTime(), false, true));
                break;
            case ChatMessage.CMD_HISTORY:
                showHistoryDialog(msg.getContent());
                break;
            default:
                break;
        }
    }

    private void updateUserList(List<String> users) {
        Object selected = userList.getSelectedValue();
        suppressSelection = true;
        userModel.clear();
        for (String u : users) {
            if (!u.equals(username)) userModel.addElement(u);
        }
        if (selected != null) {
            for (int i = 0; i < userModel.size(); i++) {
                if (selected.equals(userModel.getElementAt(i))) {
                    userList.setSelectedIndex(i);
                    break;
                }
            }
        }
        suppressSelection = false;
    }

    private void updateRoomList(List<String> names) {
        Object selected = roomList.getSelectedValue();
        suppressSelection = true;
        roomModel.clear();
        for (String n : names) roomModel.addElement(n);
        if (selected != null && names.contains(selected)) {
            roomList.setSelectedValue(selected, true);
        }
        suppressSelection = false;
    }

    // ==================== 聊天室管理（弹窗，无需命令） ====================

    private void createRoom() {
        String name = JOptionPane.showInputDialog(frame, "输入新聊天室名称：", "创建聊天室", JOptionPane.QUESTION_MESSAGE);
        if (name == null) return;
        name = name.trim();
        if (name.isEmpty()) return;
        chatClient.createRoom(name);
    }

    private void joinRoom() {
        String room = roomList.getSelectedValue();
        if (room == null) {
            room = JOptionPane.showInputDialog(frame, "输入要加入的聊天室名称：", "加入聊天室", JOptionPane.QUESTION_MESSAGE);
            if (room == null) return;
            room = room.trim();
            if (room.isEmpty()) return;
        }
        chatClient.joinRoom(room);
    }

    private void leaveRoom() {
        String room = roomList.getSelectedValue();
        if (room == null) {
            JOptionPane.showMessageDialog(frame, "请先在左侧选择要退出的房间", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        chatClient.leaveRoom(room);
    }

    private void deleteRoom() {
        String room = roomList.getSelectedValue();
        if (room == null) {
            JOptionPane.showMessageDialog(frame, "请先在左侧选择要删除的房间", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        int confirm = JOptionPane.showConfirmDialog(frame,
                "确定要删除房间「" + room + "」吗？（仅房主可删除）",
                "删除聊天室", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (confirm == JOptionPane.YES_OPTION) {
            chatClient.deleteRoom(room);
        }
    }

    private void queryHistory() {
        String q = JOptionPane.showInputDialog(frame,
                "输入查询条件：日期(如 2026-12-20) / 好友名 / room:房间名",
                "查询历史", JOptionPane.QUESTION_MESSAGE);
        if (q == null) return;
        q = q.trim();
        if (q.isEmpty()) return;
        chatClient.requestHistory(q);
    }

    private void showHistoryDialog(String content) {
        JTextArea ta = new JTextArea(content);
        ta.setEditable(false);
        ta.setCaretPosition(0);
        JScrollPane sp = new JScrollPane(ta);
        sp.setPreferredSize(new Dimension(540, 400));
        JOptionPane.showMessageDialog(frame, sp, "历史查询结果", JOptionPane.INFORMATION_MESSAGE);
    }

    private void doLogout() {
        if (chatClient != null) {
            chatClient.stop();
        }
        frame.dispose();
        showLoginDialog();
    }

    // ==================== 工具 ====================

    private List<String> splitComma(String s) {
        List<String> out = new ArrayList<>();
        if (s == null || s.trim().isEmpty()) return out;
        for (String part : s.split(",")) {
            String t = part.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private String nowTime() {
        return new SimpleDateFormat("HH:mm:ss").format(new Date());
    }

    // ==================== 文本样式 ====================

    private void initStyles() {
        tsAttrs = makeAttrs(Color.GRAY, false, false, 11);
        contentAttrs = makeAttrs(Color.DARK_GRAY, false, false, 13);
        mySenderAttrs = makeAttrs(new Color(0x18, 0x90, 0xFF), true, false, 13);
        sysAttrs = makeAttrs(Color.GRAY, false, true, 12);
    }

    private AttributeSet makeAttrs(Color fg, boolean bold, boolean italic, int size) {
        StyleContext sc = StyleContext.getDefaultStyleContext();
        AttributeSet as = sc.addAttribute(SimpleAttributeSet.EMPTY, StyleConstants.Foreground, fg);
        if (bold) as = sc.addAttribute(as, StyleConstants.Bold, true);
        if (italic) as = sc.addAttribute(as, StyleConstants.Italic, true);
        if (size > 0) as = sc.addAttribute(as, StyleConstants.FontSize, size);
        return as;
    }

    private AttributeSet senderAttrsFor(String user) {
        return userSenderAttrs.computeIfAbsent(user, u -> {
            int h = Math.abs(u.hashCode()) % 360;
            Color c = Color.getHSBColor(h / 360f, 0.62f, 0.62f);
            return makeAttrs(c, true, false, 13);
        });
    }
}
