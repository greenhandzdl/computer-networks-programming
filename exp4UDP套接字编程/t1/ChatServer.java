import java.io.*;
import java.net.*;
import java.util.Arrays;

/**
 * 实验四：UDP 套接字编程
 * 聊天服务器 - 基于 UDP DatagramSocket 实现
 *
 * 负责：
 * 1. 用户管理（注册/身份验证/注销）
 * 2. 聊天室管理（建立/删除/加入）
 * 3. 文字通信（群聊/私聊转发）
 * 4. 聊天记录保存（委托 ChatHistory）
 *
 * 协议：客户端把 ChatMessage 对象序列化为字节数组，通过 DatagramPacket 发送；
 * 服务器处理后同样序列化响应返回。
 */
public class ChatServer {

    private static final int PORT = 9877;
    /** 单个 UDP 报文允许的最大长度（见思考题2：不超过 8KB） */
    private static final int MAX_PACKET_SIZE = 8192;

    private final int port;
    private DatagramSocket socket;
    private volatile boolean running;

    private final UserManager userManager = new UserManager();
    private final ChatRoomManager roomManager = new ChatRoomManager();
    private final ChatHistory chatHistory;

    /** 记录每个用户地址: username -> SocketAddress */
    private final java.util.Map<String, SocketAddress> userAddresses = new java.util.concurrent.ConcurrentHashMap<>();

    public ChatServer(int port) {
        this.port = port;
        this.chatHistory = new ChatHistory("chat_history");
    }

    public void start() {
        try {
            socket = new DatagramSocket(port);
            running = true;
            System.out.println("UDP 聊天服务器已启动，监听端口 " + port);

            byte[] buffer = new byte[MAX_PACKET_SIZE];
            while (running) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);   // 阻塞接收
                handlePacket(packet);
            }
        } catch (IOException e) {
            if (running) {
                System.err.println("服务器异常: " + e.getMessage());
            }
        }
    }

    public void stop() {
        running = false;
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
    }

    /**
     * 处理一个收到的 UDP 数据包
     */
    private void handlePacket(DatagramPacket packet) {
        try {
            byte[] data = Arrays.copyOf(packet.getData(), packet.getLength());
            ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(data));
            Object obj = ois.readObject();
            if (!(obj instanceof ChatMessage)) {
                return;
            }
            ChatMessage msg = (ChatMessage) obj;
            msg.setTimestamp(System.currentTimeMillis());

            ChatMessage response = dispatch(msg, packet.getSocketAddress());
            if (response != null) {
                send(response, packet.getSocketAddress());
            }
        } catch (Exception e) {
            System.err.println("处理数据包失败: " + e.getMessage());
        }
    }

    /**
     * 业务分发：根据命令类型执行相应逻辑
     */
    private ChatMessage dispatch(ChatMessage msg, SocketAddress from) {
        String cmd = msg.getCommand();
        if (cmd == null) {
            return null;
        }
        switch (cmd) {
            case ChatMessage.CMD_LOGIN:
                return handleLogin(msg, from);
            case ChatMessage.CMD_LOGOUT:
                return handleLogout(msg, from);
            case ChatMessage.CMD_PUBLIC:
                return handlePublic(msg, from);
            case ChatMessage.CMD_PRIVATE:
                return handlePrivate(msg, from);
            case ChatMessage.CMD_USERLIST:
                return handleUserList(msg, from);
            default:
                return null;
        }
    }

    /**
     * 登录/注册：用户名不存在则自动注册，再验证身份
     */
    private ChatMessage handleLogin(ChatMessage msg, SocketAddress from) {
        String username = msg.getSender();
        String password = msg.getContent();

        // 注册（若用户名不存在）
        userManager.register(username, password);
        // 身份验证
        UserManager.User user = userManager.login(username, password);
        if (user == null) {
            return new ChatMessage(ChatMessage.CMD_LOGIN_FAIL, "server", username,
                    "登录失败：用户名已在线或密码错误");
        }
        // 记录用户地址
        userAddresses.put(username, from);
        System.out.println("用户上线: " + username);

        ChatMessage ok = new ChatMessage(ChatMessage.CMD_LOGIN_OK, "server", username, "登录成功");
        // 同时广播在线用户列表
        broadcastUserList();
        return ok;
    }

    /**
     * 注销
     */
    private ChatMessage handleLogout(ChatMessage msg, SocketAddress from) {
        String username = msg.getSender();
        userManager.logout(username);
        userAddresses.remove(username);
        System.out.println("用户下线: " + username);
        broadcastUserList();
        return new ChatMessage(ChatMessage.CMD_LOGOUT, "server", username, "已注销");
    }

    /**
     * 群聊：转发给所有在线用户（除发送者外）
     */
    private ChatMessage handlePublic(ChatMessage msg, SocketAddress from) {
        // 刷新心跳
        userManager.touch(msg.getSender());
        // 保存历史
        chatHistory.save(msg);
        System.out.println(msg);

        String content = msg.getContent();
        for (java.util.Map.Entry<String, SocketAddress> e : userAddresses.entrySet()) {
            if (!e.getKey().equals(msg.getSender())) {
                ChatMessage forward = new ChatMessage(ChatMessage.CMD_PUBLIC, msg.getSender(), "ALL", content);
                send(forward, e.getValue());
            }
        }
        return null; // 群聊无需单独回给发送者（已广播）
    }

    /**
     * 私聊：仅转发给指定接收者
     */
    private ChatMessage handlePrivate(ChatMessage msg, SocketAddress from) {
        userManager.touch(msg.getSender());
        chatHistory.save(msg);
        System.out.println(msg);

        SocketAddress target = userAddresses.get(msg.getReceiver());
        if (target == null) {
            return new ChatMessage(ChatMessage.CMD_PRIVATE, "server", msg.getSender(),
                    "用户 [" + msg.getReceiver() + "] 不在线");
        }
        ChatMessage forward = new ChatMessage(ChatMessage.CMD_PRIVATE, msg.getSender(),
                msg.getReceiver(), msg.getContent());
        send(forward, target);
        return null;
    }

    /**
     * 查询在线用户列表
     */
    private ChatMessage handleUserList(ChatMessage msg, SocketAddress from) {
        StringBuilder sb = new StringBuilder();
        for (String u : userManager.getOnlineUserList()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(u);
        }
        return new ChatMessage(ChatMessage.CMD_USERLIST, "server", msg.getSender(),
                "在线用户: " + (sb.length() == 0 ? "无" : sb.toString()));
    }

    /**
     * 向在线用户广播用户列表变化
     */
    private void broadcastUserList() {
        if (userAddresses.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (String u : userManager.getOnlineUserList()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(u);
        }
        ChatMessage update = new ChatMessage(ChatMessage.CMD_USERLIST, "server", "ALL",
                "在线用户: " + (sb.length() == 0 ? "无" : sb.toString()));
        for (SocketAddress addr : userAddresses.values()) {
            send(update, addr);
        }
    }

    /**
     * 发送一个聊天消息到指定地址
     */
    private synchronized void send(ChatMessage msg, SocketAddress addr) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ObjectOutputStream oos = new ObjectOutputStream(bos);
            oos.writeObject(msg);
            oos.flush();
            byte[] data = bos.toByteArray();
            if (data.length > MAX_PACKET_SIZE) {
                System.err.println("报文过大 (" + data.length + " 字节)，已丢弃");
                return;
            }
            DatagramPacket packet = new DatagramPacket(data, data.length, addr);
            socket.send(packet);
        } catch (IOException e) {
            System.err.println("发送消息失败: " + e.getMessage());
        }
    }

    public static void main(String[] args) {
        int port = PORT;
        if (args.length > 0) {
            port = Integer.parseInt(args[0]);
        }
        ChatServer server = new ChatServer(port);
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
        server.start();
    }
}