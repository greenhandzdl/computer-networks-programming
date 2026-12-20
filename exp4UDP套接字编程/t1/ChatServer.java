import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 实验四：UDP 套接字编程
 * 聊天服务器 - 基于 UDP DatagramSocket 实现
 *
 * 负责：
 * 1. 用户管理（注册/身份验证/注销）
 * 2. 聊天室管理（建立/删除/加入/退出/列表）—— 委托 ChatRoomManager
 * 3. 文字通信（群聊/私聊/聊天室消息转发）
 * 4. 聊天记录保存与查询（委托 ChatHistory，支持按日期/好友/房间查询）
 *
 * 协议：客户端把 ChatMessage 对象序列化为字节数组，通过 DatagramPacket 发送；
 * 服务器处理后同样序列化响应返回。
 */
public class ChatServer {

    private static final int PORT = 9877;
    /** 单个 UDP 报文允许的最大长度（不建议超过 8KB，避免 IP 分片） */
    private static final int MAX_PACKET_SIZE = 8192;

    private final int port;
    private DatagramSocket socket;
    private volatile boolean running;

    private final UserManager userManager = new UserManager();
    private final ChatRoomManager roomManager = new ChatRoomManager();
    private final ChatHistory chatHistory;

    /** 记录每个用户地址: username -> SocketAddress */
    private final Map<String, SocketAddress> userAddresses = new ConcurrentHashMap<>();

    /** 服务器就绪信号：socket 绑定成功、即将进入接收循环时释放 */
    private final CountDownLatch startedLatch = new CountDownLatch(1);

    public ChatServer(int port) {
        this.port = port;
        this.chatHistory = new ChatHistory("chat_history");
    }

    public void start() {
        try {
            socket = new DatagramSocket(port);
        } catch (SocketException e) {
            // 端口绑定失败必须明确报错，绝不能静默返回（否则进程以退出码0悄悄结束，难以排查）
            System.err.println("【启动失败】无法绑定端口 " + port + "（可能已被其他进程占用）");
            System.err.println("原因: " + e.getMessage());
            System.err.println("排查: lsof -i UDP:" + port + " 查找占用进程并停止它");
            System.err.println("或换端口启动: java ChatServer <其他端口>");
            throw new IllegalStateException("端口绑定失败: " + port, e);
        }
        running = true;
        System.out.println("UDP 聊天服务器已启动，监听端口 " + port);
        startedLatch.countDown(); // 通知等待方：服务器已就绪

        try {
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
        } finally {
            // 接收循环退出（正常停止或异常）后确保关闭 socket，避免资源泄漏。
            // stop() 幂等，与关闭钩子重复调用无副作用。
            stop();
        }
    }

    public void stop() {
        running = false;
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
    }

    /**
     * 阻塞等待服务器完成启动（socket 已绑定、进入接收循环）。
     * 供测试与健康检查使用，避免用固定 sleep 猜测启动时机导致的竞态。
     * @return true 表示在超时时间内已启动
     */
    public boolean awaitStarted(long timeoutMs) throws InterruptedException {
        return startedLatch.await(timeoutMs, TimeUnit.MILLISECONDS);
    }

    /**
     * 处理一个收到的 UDP 数据包
     */
    private void handlePacket(DatagramPacket packet) {
        try {
            byte[] data = Arrays.copyOf(packet.getData(), packet.getLength());
            // try-with-resources 确保 ObjectInputStream 使用后即关闭
            try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(data))) {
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
            // ---- 聊天室管理 ----
            case ChatMessage.CMD_CREATE_ROOM:
                return handleCreateRoom(msg, from);
            case ChatMessage.CMD_JOIN_ROOM:
                return handleJoinRoom(msg, from);
            case ChatMessage.CMD_LEAVE_ROOM:
                return handleLeaveRoom(msg, from);
            case ChatMessage.CMD_DELETE_ROOM:
                return handleDeleteRoom(msg, from);
            case ChatMessage.CMD_ROOM_LIST:
                return handleRoomList(msg, from);
            case ChatMessage.CMD_ROOM_MSG:
                return handleRoomMsg(msg, from);
            // ---- 历史记录查询 ----
            case ChatMessage.CMD_HISTORY:
                return handleHistory(msg, from);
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
     * 注销：同时从所有聊天室中移除
     */
    private ChatMessage handleLogout(ChatMessage msg, SocketAddress from) {
        String username = msg.getSender();
        int rooms = roomManager.removeUserFromAllRooms(username);
        userManager.logout(username);
        userAddresses.remove(username);
        System.out.println("用户下线: " + username + "（退出 " + rooms + " 个聊天室）");
        broadcastUserList();
        return new ChatMessage(ChatMessage.CMD_LOGOUT, "server", username, "已注销");
    }

    /**
     * 群聊：转发给所有在线用户（除发送者外）
     */
    private ChatMessage handlePublic(ChatMessage msg, SocketAddress from) {
        userManager.touch(msg.getSender());
        chatHistory.save(msg);
        System.out.println(msg);

        String content = msg.getContent();
        for (Map.Entry<String, SocketAddress> e : userAddresses.entrySet()) {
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
     * 查询在线用户列表（内容为逗号分隔的用户名，便于客户端解析填充界面）
     */
    private ChatMessage handleUserList(ChatMessage msg, SocketAddress from) {
        return new ChatMessage(ChatMessage.CMD_USERLIST, "server", msg.getSender(),
                String.join(", ", userManager.getOnlineUserList()));
    }

    /**
     * 向在线用户广播用户列表变化
     */
    private void broadcastUserList() {
        if (userAddresses.isEmpty()) {
            return;
        }
        String names = String.join(", ", userManager.getOnlineUserList());
        ChatMessage update = new ChatMessage(ChatMessage.CMD_USERLIST, "server", "ALL", names);
        for (SocketAddress addr : userAddresses.values()) {
            send(update, addr);
        }
    }

    // ==================== 聊天室管理 ====================

    /**
     * 创建聊天室
     */
    private ChatMessage handleCreateRoom(ChatMessage msg, SocketAddress from) {
        String roomName = msg.getContent();
        if (roomName == null || roomName.trim().isEmpty()) {
            return roomFail(msg.getSender(), "聊天室名不能为空");
        }
        roomName = roomName.trim();
        // 原子"查重+创建"：同名房间已存在时 createRoomIfAbsent 返回 null
        ChatRoomManager.ChatRoom room = roomManager.createRoomIfAbsent(roomName, msg.getSender());
        if (room == null) {
            return roomFail(msg.getSender(), "聊天室已存在: " + roomName);
        }
        System.out.println("创建聊天室: " + roomName + "（房主: " + msg.getSender() + "）");
        return new ChatMessage(ChatMessage.CMD_ROOM_OK, "server", msg.getSender(),
                "已创建聊天室: " + room.getRoomName());
    }

    /**
     * 加入聊天室
     */
    private ChatMessage handleJoinRoom(ChatMessage msg, SocketAddress from) {
        String roomName = msg.getContent();
        ChatRoomManager.ChatRoom room = roomName == null ? null : roomManager.findRoomByName(roomName.trim());
        if (room == null) {
            return roomFail(msg.getSender(), "聊天室不存在: " + roomName);
        }
        roomManager.joinRoom(room.getRoomId(), msg.getSender());
        System.out.println(msg.getSender() + " 加入聊天室: " + room.getRoomName());
        // 通知房间内其他成员
        notifyRoomMembers(room, "用户 " + msg.getSender() + " 加入了聊天室");
        return new ChatMessage(ChatMessage.CMD_ROOM_OK, "server", msg.getSender(),
                "已加入聊天室: " + room.getRoomName());
    }

    /**
     * 退出聊天室
     */
    private ChatMessage handleLeaveRoom(ChatMessage msg, SocketAddress from) {
        String roomName = msg.getContent();
        ChatRoomManager.ChatRoom room = roomName == null ? null : roomManager.findRoomByName(roomName.trim());
        if (room == null) {
            return roomFail(msg.getSender(), "聊天室不存在: " + roomName);
        }
        if (!roomManager.isMember(room.getRoomId(), msg.getSender())) {
            return roomFail(msg.getSender(), "你不在聊天室 [" + room.getRoomName() + "] 中");
        }
        roomManager.leaveRoom(room.getRoomId(), msg.getSender());
        System.out.println(msg.getSender() + " 退出聊天室: " + room.getRoomName());
        notifyRoomMembers(room, "用户 " + msg.getSender() + " 退出了聊天室");
        return new ChatMessage(ChatMessage.CMD_ROOM_OK, "server", msg.getSender(),
                "已退出聊天室: " + room.getRoomName());
    }

    /**
     * 删除聊天室（仅房主）
     */
    private ChatMessage handleDeleteRoom(ChatMessage msg, SocketAddress from) {
        String roomName = msg.getContent();
        ChatRoomManager.ChatRoom room = roomName == null ? null : roomManager.findRoomByName(roomName.trim());
        if (room == null) {
            return roomFail(msg.getSender(), "聊天室不存在: " + roomName);
        }
        if (!roomManager.deleteRoom(room.getRoomId(), msg.getSender())) {
            return roomFail(msg.getSender(), "删除失败：只有房主 [" + room.getOwner() + "] 才能删除");
        }
        System.out.println("删除聊天室: " + roomName + "（操作者: " + msg.getSender() + "）");
        return new ChatMessage(ChatMessage.CMD_ROOM_OK, "server", msg.getSender(),
                "已删除聊天室: " + roomName);
    }

    /**
     * 查询聊天室列表
     */
    private ChatMessage handleRoomList(ChatMessage msg, SocketAddress from) {
        List<ChatRoomManager.ChatRoom> rooms = roomManager.listRooms();
        if (rooms.isEmpty()) {
            return new ChatMessage(ChatMessage.CMD_ROOM_LIST, "server", msg.getSender(), "（暂无聊天室）");
        }
        StringBuilder sb = new StringBuilder();
        for (ChatRoomManager.ChatRoom room : rooms) {
            if (sb.length() > 0) sb.append(" | ");
            sb.append(room.getRoomName())
              .append("（房主: ").append(room.getOwner())
              .append("，成员: ").append(room.size()).append(" 人）");
        }
        return new ChatMessage(ChatMessage.CMD_ROOM_LIST, "server", msg.getSender(), sb.toString());
    }

    /**
     * 聊天室消息：仅转发给房间成员（除发送者外），并保存历史
     */
    private ChatMessage handleRoomMsg(ChatMessage msg, SocketAddress from) {
        String roomName = msg.getReceiver();
        ChatRoomManager.ChatRoom room = roomName == null ? null : roomManager.findRoomByName(roomName.trim());
        if (room == null) {
            return roomFail(msg.getSender(), "聊天室不存在: " + roomName);
        }
        if (!roomManager.isMember(room.getRoomId(), msg.getSender())) {
            return roomFail(msg.getSender(), "你不在聊天室 [" + room.getRoomName() + "] 中，无法发言");
        }
        userManager.touch(msg.getSender());

        // 保存历史（复用 PUBLIC + receiver=房间名 的归档规则 -> ROOM:房间名/日期.log）
        chatHistory.save(new ChatMessage(ChatMessage.CMD_PUBLIC, msg.getSender(), room.getRoomName(), msg.getContent()));
        System.out.println("[房间:" + room.getRoomName() + "] " + msg);

        // 转发给房间内其他成员
        for (String member : roomManager.getRoomMembers(room.getRoomId())) {
            if (member.equals(msg.getSender())) continue;
            SocketAddress addr = userAddresses.get(member);
            if (addr != null) {
                ChatMessage forward = new ChatMessage(ChatMessage.CMD_ROOM_MSG,
                        msg.getSender(), room.getRoomName(), msg.getContent());
                send(forward, addr);
            }
        }
        return null;
    }

    private ChatMessage roomFail(String toUser, String reason) {
        return new ChatMessage(ChatMessage.CMD_ROOM_FAIL, "server", toUser, reason);
    }

    /**
     * 向房间成员广播系统通知（如有人加入/退出）
     */
    private void notifyRoomMembers(ChatRoomManager.ChatRoom room, String text) {
        for (String member : roomManager.getRoomMembers(room.getRoomId())) {
            SocketAddress addr = userAddresses.get(member);
            if (addr != null) {
                send(new ChatMessage(ChatMessage.CMD_SYSTEM, "server", member, text), addr);
            }
        }
    }

    // ==================== 历史记录 ====================

    /**
     * 历史记录查询：支持 日期（2026-12-20）、好友名、room:房间名
     */
    private ChatMessage handleHistory(ChatMessage msg, SocketAddress from) {
        String query = msg.getContent();
        String result = chatHistory.query(query);
        System.out.println("用户 " + msg.getSender() + " 查询历史: " + query);
        return new ChatMessage(ChatMessage.CMD_HISTORY, "server", msg.getSender(), result);
    }

    /**
     * 发送一个聊天消息到指定地址
     */
    private synchronized void send(ChatMessage msg, SocketAddress addr) {
        // 序列化与发送分离；ObjectOutputStream 用 try-with-resources 确保关闭
        // （关闭时会 flush，保证数据完整写入底层流），不再依赖易错的手动 flush。
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(bos)) {
            oos.writeObject(msg);
        } catch (IOException e) {
            System.err.println("消息序列化失败: " + e.getMessage());
            return;
        }
        byte[] data = bos.toByteArray();
        if (data.length > MAX_PACKET_SIZE) {
            System.err.println("报文过大 (" + data.length + " 字节)，已丢弃");
            return;
        }
        try {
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
        try {
            server.start();
        } catch (IllegalStateException e) {
            // 绑定失败时 start() 已打印详细原因，这里以非零码退出
            System.exit(1);
        }
    }
}
