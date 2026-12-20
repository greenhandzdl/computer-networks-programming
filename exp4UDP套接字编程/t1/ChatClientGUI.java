import ui.ChatPanel;
import ui.LoginDialog;
import ui.SidebarPanel;
import util.*;

import javax.swing.*;
import java.awt.*;
import java.util.*;
import java.util.List; // 显式导入，消除与 java.awt.List 的歧义

/**
 * 聊天客户端入口（QQ 风格 GUI 的控制器）。
 * 界面组件拆分到 ui 包：ChatPanel（聊天显示+输入）、LoginDialog（登录）、SidebarPanel（侧栏）。
 * 本类只负责：装配界面、会话路由、消息监听回调、聊天室管理动作。
 * 会话历史直接存 util.ChatMessage，不再另定义消息结构体。
 */
public class ChatClientGUI {

    private static final String CONV_GROUP = "ALL";

    private volatile ChatClient chatClient;
    private volatile String username;

    /** 每个会话的消息历史：key 为会话 ID（ALL / P:用户 / R:房间） */
    private final Map<String, List<ChatMessage>> histories = new HashMap<>();
    private String currentConv = CONV_GROUP;

    private JFrame frame;
    private SidebarPanel sidebar;
    private ChatPanel chatPanel;

    public ChatClientGUI() {
        // JVM 关闭钩子：窗口用 EXIT_ON_CLOSE 直接关闭时，退出前仍会发送 LOGOUT、关闭 socket，
        // 避免服务器端把已离开的用户残留在在线列表/聊天室里。钩子对使用者无感，点 X 依旧是直接关闭。
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (chatClient != null) {
                chatClient.stop();
            }
        }));
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new ChatClientGUI().showLoginDialog());
    }

    private void showLoginDialog() {
        new LoginDialog(new LoginDialog.Callback() {
            @Override
            public String login(String user, String pwd, String host, int port) {
                chatClient = new ChatClient(host, port, user);
                username = user;
                chatClient.setMessageListener(makeListener());
                boolean ok = chatClient.start(pwd);
                return ok ? null : (chatClient.getLastError() != null ? chatClient.getLastError() : "未知错误");
            }

            @Override
            public void onSuccess() {
                showMainFrame();
                // 主界面就绪后再主动拉取房间与在线用户列表，
                // 避免登录过程中到达的广播早于侧栏创建而被丢弃（新用户首屏空列表）
                chatClient.requestRoomList();
                chatClient.requestUserList();
            }
        }).setVisible(true);
    }

    private void showMainFrame() {
        histories.clear();
        currentConv = CONV_GROUP;

        frame = new JFrame("聊天室 - " + username);
        // 直接关闭：点 X 即退出应用；退出前的 LOGOUT/资源清理由构造函数里的 JVM 关闭钩子负责
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setSize(860, 620);
        frame.setLocationRelativeTo(null);
        frame.setLayout(new BorderLayout());

        frame.add(buildToolbar(), BorderLayout.NORTH);

        sidebar = new SidebarPanel(new SidebarPanel.Listener() {
            @Override public void onGroupChat() { switchConversation(CONV_GROUP); }
            @Override public void onUserSelected(String user) { switchConversation("P:" + user); }
            @Override public void onRoomSelected(String room) { switchConversation("R:" + room); }
            @Override public void onCreateRoom() { createRoom(); }
            @Override public void onJoinRoom() { joinRoom(); }
            @Override public void onLeaveRoom() { leaveRoom(); }
            @Override public void onDeleteRoom() { deleteRoom(); }
        });
        frame.add(sidebar, BorderLayout.WEST);

        chatPanel = new ChatPanel(this::handleSend);
        frame.add(chatPanel, BorderLayout.CENTER);

        switchConversation(CONV_GROUP);
        addMessage(CONV_GROUP, new ChatMessage(ChatMessage.Command.SYSTEM, "系统", null,
                "欢迎 " + username + "！点击左侧联系人或聊天室开始聊天。"));

        frame.setVisible(true);
        chatPanel.focusInput();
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

    // ==================== 会话路由与历史 ====================

    private String convIdForIncoming(ChatMessage msg) {
        ChatMessage.Command cmd = msg.getCommand();
        if (cmd == ChatMessage.Command.PRIVATE) return "P:" + msg.getSender();
        if (cmd == ChatMessage.Command.ROOM_MSG) return "R:" + msg.getReceiver();
        return CONV_GROUP;
    }

    private void addMessage(String convId, ChatMessage msg) {
        histories.computeIfAbsent(convId, k -> new ArrayList<>()).add(msg);
        if (chatPanel != null && convId.equals(currentConv)) {
            chatPanel.appendMessage(msg, username);
        }
    }

    private void switchConversation(String convId) {
        currentConv = convId;
        chatPanel.setTarget(conversationTitle(convId));
        chatPanel.renderConversation(histories.get(convId), username);
    }

    private String conversationTitle(String convId) {
        if (CONV_GROUP.equals(convId)) return "群聊（所有人）";
        if (convId.startsWith("P:")) return "与 " + convId.substring(2) + " 私聊";
        if (convId.startsWith("R:")) return "聊天室：" + convId.substring(2);
        return convId;
    }

    private void handleSend(String text) {
        if (chatClient == null) return;
        if (CONV_GROUP.equals(currentConv)) {
            chatClient.sendPublic(text);
            addMessage(CONV_GROUP, new ChatMessage(ChatMessage.Command.PUBLIC, username, "ALL", text));
        } else if (currentConv.startsWith("P:")) {
            String target = currentConv.substring(2);
            chatClient.sendPrivate(target, text);
            addMessage(currentConv, new ChatMessage(ChatMessage.Command.PRIVATE, username, target, text));
        } else if (currentConv.startsWith("R:")) {
            String room = currentConv.substring(2);
            chatClient.sendRoom(room, text);
            addMessage(currentConv, new ChatMessage(ChatMessage.Command.ROOM_MSG, username, room, text));
        }
    }

    // ==================== 消息监听 ====================

    private ChatClient.MessageListener makeListener() {
        return new ChatClient.MessageListener() {
            @Override
            public void onMessage(ChatMessage msg) {
                SwingUtilities.invokeLater(() -> addMessage(convIdForIncoming(msg), msg));
            }

            @Override
            public void onUserList(List<String> users) {
                SwingUtilities.invokeLater(() -> { if (sidebar != null) sidebar.setUsers(users, username); });
            }

            @Override
            public void onControl(ChatMessage msg) {
                SwingUtilities.invokeLater(() -> handleControl(msg));
            }
        };
    }

    private void handleControl(ChatMessage msg) {
        ChatMessage.Command cmd = msg.getCommand();
        if (cmd == null) return;
        switch (cmd) {
            case ROOM_LIST:
                if (sidebar != null) sidebar.setRooms(splitComma(msg.getContent()));
                break;
            case ROOM_OK:
                addMessage(currentConv, msg);
                if (chatClient != null) chatClient.requestRoomList();
                break;
            case ROOM_FAIL:
                if (frame != null) {
                    JOptionPane.showMessageDialog(frame, msg.getContent(), "操作失败", JOptionPane.WARNING_MESSAGE);
                }
                break;
            case SYSTEM:
                addMessage(currentConv, msg);
                break;
            case HISTORY:
                showHistoryDialog(msg.getContent());
                break;
            default:
                break;
        }
    }

    // ==================== 聊天室管理与历史查询 ====================

    private void createRoom() {
        String name = JOptionPane.showInputDialog(frame, "输入新聊天室名称：", "创建聊天室", JOptionPane.QUESTION_MESSAGE);
        if (name == null) return;
        name = name.trim();
        if (name.isEmpty()) return;
        chatClient.createRoom(name);
    }

    private void joinRoom() {
        String room = sidebar.getSelectedRoom();
        if (room == null) {
            room = JOptionPane.showInputDialog(frame, "输入要加入的聊天室名称：", "加入聊天室", JOptionPane.QUESTION_MESSAGE);
            if (room == null) return;
            room = room.trim();
            if (room.isEmpty()) return;
        }
        chatClient.joinRoom(room);
    }

    private void leaveRoom() {
        String room = sidebar.getSelectedRoom();
        if (room == null) {
            JOptionPane.showMessageDialog(frame, "请先在左侧选择要退出的房间", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        chatClient.leaveRoom(room);
    }

    private void deleteRoom() {
        String room = sidebar.getSelectedRoom();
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

    private List<String> splitComma(String s) {
        List<String> out = new ArrayList<>();
        if (s == null || s.trim().isEmpty()) return out;
        for (String part : s.split(",")) {
            String t = part.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }
}
