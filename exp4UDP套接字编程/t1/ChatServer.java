import util.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class ChatServer {
    private static final int PORT = 9877;

    private static final int MAX_PACKET_SIZE = 8192;

    private final int port;
    private DatagramSocket socket;
    private volatile boolean running;

    private final UserManager userManager = new UserManager();
    private final ChatRoomManager roomManager = new ChatRoomManager();
    private final ChatHistory chatHistory;

    private final Map<String, SocketAddress> userAddresses = new ConcurrentHashMap<>();

    private final CountDownLatch startedLatch = new CountDownLatch(1);

    public ChatServer(int port) {
        this.port = port;
        this.chatHistory = new ChatHistory("chat_history");
    }

    public void start() {
        try {
            socket = new DatagramSocket(port);
        } catch (SocketException e) {
            System.err.println("【启动失败】无法绑定端口 " + port + "（可能已被其他进程占用）");
            System.err.println("原因: " + e.getMessage());
            System.err.println("排查: lsof -i UDP:" + port + " 查找占用进程并停止它");
            System.err.println("或换端口启动: java ChatServer <其他端口>");
            throw new IllegalStateException("端口绑定失败: " + port, e);
        }
        running = true;
        System.out.println("UDP 聊天服务器已启动，监听端口 " + port);
        startedLatch.countDown();

        try {
            byte[] buffer = new byte[MAX_PACKET_SIZE];
            while (running) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                handlePacket(packet);
            }
        } catch (IOException e) {
            if (running) {
                System.err.println("服务器异常: " + e.getMessage());
            }
        } finally {
            stop();
        }
    }

    public void stop() {
        running = false;
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
    }

    public boolean awaitStarted(long timeoutMs) throws InterruptedException {
        return startedLatch.await(timeoutMs, TimeUnit.MILLISECONDS);
    }

    private void handlePacket(DatagramPacket packet) {
        try {
            byte[] data = Arrays.copyOf(packet.getData(), packet.getLength());

            Object obj = Translate.fromBytes(data);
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

    private ChatMessage dispatch(ChatMessage msg, SocketAddress from) {
        ChatMessage.Command cmd = msg.getCommand();
        if (cmd == null) {
            return null;
        }
        switch (cmd) {
            case LOGIN:
                return handleLogin(msg, from);
            case LOGOUT:
                return handleLogout(msg, from);
            case PUBLIC:
                return handlePublic(msg, from);
            case PRIVATE:
                return handlePrivate(msg, from);
            case USERLIST:
                return handleUserList(msg, from);

            case CREATE_ROOM:
                return handleCreateRoom(msg, from);
            case JOIN_ROOM:
                return handleJoinRoom(msg, from);
            case LEAVE_ROOM:
                return handleLeaveRoom(msg, from);
            case DELETE_ROOM:
                return handleDeleteRoom(msg, from);
            case ROOM_LIST:
                return handleRoomList(msg, from);
            case ROOM_MSG:
                return handleRoomMsg(msg, from);

            case HISTORY:
                return handleHistory(msg, from);
            default:
                return null;
        }
    }

    private ChatMessage handleLogin(ChatMessage msg, SocketAddress from) {
        String username = msg.getSender();
        String password = msg.getContent();

        userManager.register(username, password);

        UserManager.User user = userManager.login(username, password);
        if (user == null) {
            return new ChatMessage(ChatMessage.Command.LOGIN_FAIL, "server", username,
                    "登录失败：用户名已在线或密码错误");
        }

        userAddresses.put(username, from);
        System.out.println("用户上线: " + username);

        ChatMessage ok = new ChatMessage(ChatMessage.Command.LOGIN_OK, "server", username, "登录成功");

        broadcastUserList();
        return ok;
    }

    private ChatMessage handleLogout(ChatMessage msg, SocketAddress from) {
        String username = msg.getSender();
        int rooms = roomManager.removeUserFromAllRooms(username);
        userManager.logout(username);
        userAddresses.remove(username);
        System.out.println("用户下线: " + username + "（退出 " + rooms + " 个聊天室）");
        broadcastUserList();
        return new ChatMessage(ChatMessage.Command.LOGOUT, "server", username, "已注销");
    }

    private ChatMessage handlePublic(ChatMessage msg, SocketAddress from) {
        userManager.touch(msg.getSender());
        chatHistory.save(msg);
        System.out.println(msg);

        String content = msg.getContent();
        for (Map.Entry<String, SocketAddress> e : userAddresses.entrySet()) {
            if (!e.getKey().equals(msg.getSender())) {
                ChatMessage forward = new ChatMessage(ChatMessage.Command.PUBLIC, msg.getSender(), "ALL", content);
                send(forward, e.getValue());
            }
        }
        return null;
    }

    private ChatMessage handlePrivate(ChatMessage msg, SocketAddress from) {
        userManager.touch(msg.getSender());
        chatHistory.save(msg);
        System.out.println(msg);

        SocketAddress target = userAddresses.get(msg.getReceiver());
        if (target == null) {
            return new ChatMessage(ChatMessage.Command.PRIVATE, "server", msg.getSender(),
                    "用户 [" + msg.getReceiver() + "] 不在线");
        }
        ChatMessage forward = new ChatMessage(ChatMessage.Command.PRIVATE, msg.getSender(),
                msg.getReceiver(), msg.getContent());
        send(forward, target);
        return null;
    }

    private ChatMessage handleUserList(ChatMessage msg, SocketAddress from) {
        return new ChatMessage(ChatMessage.Command.USERLIST, "server", msg.getSender(),
                String.join(", ", userManager.getOnlineUserList()));
    }

    private void broadcastUserList() {
        if (userAddresses.isEmpty()) {
            return;
        }
        String names = String.join(", ", userManager.getOnlineUserList());
        ChatMessage update = new ChatMessage(ChatMessage.Command.USERLIST, "server", "ALL", names);
        for (SocketAddress addr : userAddresses.values()) {
            send(update, addr);
        }
    }

    private ChatMessage handleCreateRoom(ChatMessage msg, SocketAddress from) {
        String roomName = msg.getContent();
        if (roomName == null || roomName.trim().isEmpty()) {
            return roomFail(msg.getSender(), "聊天室名不能为空");
        }
        roomName = roomName.trim();

        ChatRoomManager.ChatRoom room = roomManager.createRoomIfAbsent(roomName, msg.getSender());
        if (room == null) {
            return roomFail(msg.getSender(), "聊天室已存在: " + roomName);
        }
        System.out.println("创建聊天室: " + roomName + "（房主: " + msg.getSender() + "）");
        broadcastRoomList(msg.getSender()); // 推送给除触发者外的在线用户（触发者凭 ROOM_OK 自行刷新）
        return new ChatMessage(ChatMessage.Command.ROOM_OK, "server", msg.getSender(),
                "已创建聊天室: " + room.getRoomName());
    }

    private ChatMessage handleJoinRoom(ChatMessage msg, SocketAddress from) {
        String roomName = msg.getContent();
        ChatRoomManager.ChatRoom room = roomName == null ? null : roomManager.findRoomByName(roomName.trim());
        if (room == null) {
            return roomFail(msg.getSender(), "聊天室不存在: " + roomName);
        }
        roomManager.joinRoom(room.getRoomId(), msg.getSender());
        System.out.println(msg.getSender() + " 加入聊天室: " + room.getRoomName());

        notifyRoomMembers(room, "用户 " + msg.getSender() + " 加入了聊天室");
        return new ChatMessage(ChatMessage.Command.ROOM_OK, "server", msg.getSender(),
                "已加入聊天室: " + room.getRoomName());
    }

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
        return new ChatMessage(ChatMessage.Command.ROOM_OK, "server", msg.getSender(),
                "已退出聊天室: " + room.getRoomName());
    }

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
        broadcastRoomList(msg.getSender()); // 推送给除触发者外的在线用户
        return new ChatMessage(ChatMessage.Command.ROOM_OK, "server", msg.getSender(),
                "已删除聊天室: " + roomName);
    }

    private ChatMessage handleRoomList(ChatMessage msg, SocketAddress from) {
        return new ChatMessage(ChatMessage.Command.ROOM_LIST, "server", msg.getSender(), buildRoomListContent());
    }

    /** 房间列表内容：逗号分隔的房间名（无房间时为空串） */
    private String buildRoomListContent() {
        List<String> names = new ArrayList<>();
        for (ChatRoomManager.ChatRoom room : roomManager.listRooms()) {
            names.add(room.getRoomName());
        }
        return String.join(", ", names);
    }

    /**
     * 把最新房间列表广播给在线用户，使各端房间列表在创建/删除后保持同步。
     * excludeUser（触发本次变更的用户）除外：他已收到 ROOM_OK，GUI 会据此主动 requestRoomList 刷新，无需重复推送。
     */
    private void broadcastRoomList(String excludeUser) {
        if (userAddresses.isEmpty()) {
            return;
        }
        ChatMessage update = new ChatMessage(ChatMessage.Command.ROOM_LIST, "server", "ALL", buildRoomListContent());
        for (Map.Entry<String, SocketAddress> e : userAddresses.entrySet()) {
            if (e.getKey().equals(excludeUser)) {
                continue;
            }
            send(update, e.getValue());
        }
    }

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

        chatHistory.save(new ChatMessage(ChatMessage.Command.PUBLIC, msg.getSender(), room.getRoomName(), msg.getContent()));
        System.out.println("[房间:" + room.getRoomName() + "] " + msg);

        for (String member : roomManager.getRoomMembers(room.getRoomId())) {
            if (member.equals(msg.getSender())) continue;
            SocketAddress addr = userAddresses.get(member);
            if (addr != null) {
                ChatMessage forward = new ChatMessage(ChatMessage.Command.ROOM_MSG,
                        msg.getSender(), room.getRoomName(), msg.getContent());
                send(forward, addr);
            }
        }
        return null;
    }

    private ChatMessage roomFail(String toUser, String reason) {
        return new ChatMessage(ChatMessage.Command.ROOM_FAIL, "server", toUser, reason);
    }

    private void notifyRoomMembers(ChatRoomManager.ChatRoom room, String text) {
        for (String member : roomManager.getRoomMembers(room.getRoomId())) {
            SocketAddress addr = userAddresses.get(member);
            if (addr != null) {
                send(new ChatMessage(ChatMessage.Command.SYSTEM, "server", member, text), addr);
            }
        }
    }

    private ChatMessage handleHistory(ChatMessage msg, SocketAddress from) {
        String query = msg.getContent();
        String result = chatHistory.query(query);
        System.out.println("用户 " + msg.getSender() + " 查询历史: " + query);
        return new ChatMessage(ChatMessage.Command.HISTORY, "server", msg.getSender(), result);
    }

    private synchronized void send(ChatMessage msg, SocketAddress addr) {
        byte[] data;
        try {
            data = Translate.toBytes(msg);
        } catch (IOException e) {
            System.err.println("消息序列化失败: " + e.getMessage());
            return;
        }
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
            System.exit(1);
        }
    }
}
