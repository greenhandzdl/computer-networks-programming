import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 实验四：UDP 套接字编程
 * 聊天客户端 - 基于 UDP DatagramSocket 实现
 *
 * 功能：
 * 1. 用户注册、身份验证、注销
 * 2. 聊天室管理（/newroom /join /leave /delroom /rooms，全部通过服务器执行）
 * 3. 文字通信：群聊、私聊（/msg）、聊天室消息（/room 房间名 内容）
 * 4. 历史记录查询（/history 日期|好友名|room:房间名，由服务器端 ChatHistory 提供）
 *
 * 客户端使用两个线程：一个负责接收服务器广播，一个负责读取用户命令行输入。
 * handleCommand() 为公共命令入口，命令行界面与 GUI 界面共用。
 */
public class ChatClient {

    private static final int MAX_PACKET_SIZE = 8192;

    private final String serverHost;
    private final int serverPort;
    private DatagramSocket socket;
    private final String username;
    volatile boolean running;

    /** 登录超时（毫秒）：避免服务器无响应时 receive() 永久阻塞、卡死界面 */
    private static final int LOGIN_TIMEOUT_MS = 5000;

    /** 最近一次登录/连接失败的原因（供 GUI 展示） */
    private volatile String lastError;

    /** 已加入的聊天室（本地缓存，以服务器响应为准同步）。
     *  由接收线程写入，故使用并发集合：迭代弱一致，不会抛 ConcurrentModificationException。 */
    private final Set<String> joinedRooms = ConcurrentHashMap.newKeySet();

    /** 消息显示区域回调（可为 null，表示纯命令行） */
    private MessageListener listener;

    public interface MessageListener {
        /** 收到聊天消息（群聊/私聊/聊天室消息） */
        void onMessage(ChatMessage msg);
        /** 收到在线用户列表（用于更新联系人列表等） */
        default void onUserList(List<String> users) {}
        /** 收到控制/系统消息（聊天室管理结果、系统通知、历史查询结果、登录状态等），携带完整消息便于 GUI 路由与刷新列表 */
        default void onControl(ChatMessage msg) {}
    }

    public ChatClient(String serverHost, int serverPort, String username) {
        this.serverHost = serverHost;
        this.serverPort = serverPort;
        this.username = username;
    }

    public void setMessageListener(MessageListener listener) {
        this.listener = listener;
    }

    /**
     * 启动客户端：先完成登录，再开启接收线程
     */
    public boolean start(String password) {
        try {
            socket = new DatagramSocket();   // 客户端随机端口
            running = true;

            // 发送登录请求
            ChatMessage login = new ChatMessage(ChatMessage.CMD_LOGIN, username, null, password);
            send(login);

            // 等待登录响应。注意：服务器在回 LOGIN_OK 之前会先广播在线用户列表（USERLIST），
            // 因此第一个收到的包可能是 USERLIST 而非登录响应。必须忽略它并继续等待，
            // 直到收到 LOGIN_OK / LOGIN_FAIL 或总超时，避免把 USERLIST 误判为登录失败。
            socket.setSoTimeout(500); // 单次 receive 最多等 500ms，循环至总时限
            long deadline = System.currentTimeMillis() + LOGIN_TIMEOUT_MS;
            ChatMessage resp = null;
            while (System.currentTimeMillis() < deadline) {
                resp = receive();
                if (resp == null) {
                    continue; // 本次超时，继续等待
                }
                if (ChatMessage.CMD_LOGIN_OK.equals(resp.getCommand())
                        || ChatMessage.CMD_LOGIN_FAIL.equals(resp.getCommand())) {
                    break;
                }
                // 其他消息（如 USERLIST 广播）忽略，继续等待登录响应
            }

            if (resp == null || !ChatMessage.CMD_LOGIN_OK.equals(resp.getCommand())) {
                String reason = (resp == null)
                        ? "服务器无响应（请确认服务器已启动、地址与端口正确）"
                        : resp.getContent();
                lastError = reason;
                System.out.println("登录失败: " + reason);
                closeSocketQuietly();
                return false;
            }
            // 登录成功，取消登录超时，进入长期接收循环
            socket.setSoTimeout(0);
            lastError = null;
            System.out.println("登录成功，欢迎 " + username + "！");

            // 启动接收线程（接收服务器转发的消息）
            Thread receiver = new Thread(this::receiveLoop, "ChatClient-Receiver");
            receiver.setDaemon(true);
            receiver.start();

            // 查询在线用户
            requestUserList();
            return true;
        } catch (IOException e) {
            lastError = "启动客户端失败: " + e.getMessage();
            System.err.println(lastError);
            closeSocketQuietly();
            return false;
        }
    }

    /** 获取最近一次登录/连接失败的原因（供 GUI 展示） */
    public String getLastError() {
        return lastError;
    }

    /** 静默关闭 socket（登录失败时清理资源）。DatagramSocket.close() 不抛受检异常 */
    private void closeSocketQuietly() {
        running = false;
        if (socket != null && !socket.isClosed()) {
            try {
                socket.close();
            } catch (RuntimeException ignored) {
                // 忽略关闭时的任何运行时异常
            }
        }
    }

    public synchronized void stop() {
        running = false;
        try {
            ChatMessage logout = new ChatMessage(ChatMessage.CMD_LOGOUT, username, null, null);
            send(logout);
        } catch (Exception ignored) {
        }
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
    }

    /**
     * 接收循环：持续接收服务器推送的消息并回调显示
     */
    private void receiveLoop() {
        while (running) {
            ChatMessage msg = receive();
            if (msg == null) {
                if (!running) break;
                continue;
            }
            handleIncoming(msg);
        }
    }

    /**
     * 处理收到的消息
     */
    private void handleIncoming(ChatMessage msg) {
        String cmd = msg.getCommand();
        if (listener != null) {
            // GUI 模式：按类型分发给监听器
            if (cmd == null) {
                return;
            }
            switch (cmd) {
                case ChatMessage.CMD_PUBLIC:
                case ChatMessage.CMD_PRIVATE:
                case ChatMessage.CMD_ROOM_MSG:
                    listener.onMessage(msg);
                    return;
                case ChatMessage.CMD_USERLIST:
                    listener.onUserList(parseUserList(msg.getContent()));
                    return;
                default:
                    if (ChatMessage.CMD_ROOM_OK.equals(cmd)) {
                        syncJoinedRoomsFromMessage(msg);
                    }
                    listener.onControl(msg);
                    return;
            }
        }
        // 命令行模式（无监听器）：直接打印
        if (cmd == null) {
            return;
        }
        switch (cmd) {
            case ChatMessage.CMD_PUBLIC:
            case ChatMessage.CMD_PRIVATE:
            case ChatMessage.CMD_ROOM_MSG:
                System.out.println(formatChat(msg));
                break;
            case ChatMessage.CMD_USERLIST:
                List<String> users = parseUserList(msg.getContent());
                System.out.println("[系统] 在线用户: " + (users.isEmpty() ? "无" : String.join(", ", users)));
                break;
            case ChatMessage.CMD_ROOM_OK:
                syncJoinedRoomsFromMessage(msg);
                System.out.println("[系统] " + msg.getContent());
                break;
            case ChatMessage.CMD_ROOM_FAIL:
            case ChatMessage.CMD_ROOM_LIST:
            case ChatMessage.CMD_SYSTEM:
            case ChatMessage.CMD_LOGIN_OK:
            case ChatMessage.CMD_LOGOUT:
            case ChatMessage.CMD_LOGIN_FAIL:
                System.out.println("[系统] " + msg.getContent());
                break;
            case ChatMessage.CMD_HISTORY:
                System.out.println("===== 历史记录 =====");
                System.out.println(msg.getContent());
                break;
            default:
                break;
        }
    }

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

    /** 解析逗号分隔的用户名列表 */
    private List<String> parseUserList(String content) {
        List<String> users = new ArrayList<>();
        if (content == null || content.trim().isEmpty()) {
            return users;
        }
        for (String s : content.split(",")) {
            String t = s.trim();
            if (!t.isEmpty()) users.add(t);
        }
        return users;
    }

    /** 根据服务器响应同步本地已加入房间缓存（简单起见以服务器 ROOM_OK 文本为准） */
    private void syncJoinedRoomsFromMessage(ChatMessage msg) {
        String content = msg.getContent();
        if (content == null) return;
        if (content.startsWith("已加入聊天室: ")) {
            joinedRooms.add(content.substring("已加入聊天室: ".length()));
        } else if (content.startsWith("已退出聊天室: ")) {
            joinedRooms.remove(content.substring("已退出聊天室: ".length()));
        } else if (content.startsWith("已创建聊天室: ")) {
            joinedRooms.add(content.substring("已创建聊天室: ".length()));
        }
    }

    // ============ 发送方法 ============

    /** 发送群聊消息 */
    public void sendPublic(String content) {
        send(new ChatMessage(ChatMessage.CMD_PUBLIC, username, "ALL", content));
    }

    /** 发送私聊消息 */
    public void sendPrivate(String targetUser, String content) {
        send(new ChatMessage(ChatMessage.CMD_PRIVATE, username, targetUser, content));
    }

    /** 发送聊天室消息 */
    public void sendRoom(String roomName, String content) {
        send(new ChatMessage(ChatMessage.CMD_ROOM_MSG, username, roomName, content));
    }

    /** 请求在线用户列表 */
    public void requestUserList() {
        send(new ChatMessage(ChatMessage.CMD_USERLIST, username, null, null));
    }

    /** 创建聊天室 */
    public void createRoom(String roomName) {
        send(new ChatMessage(ChatMessage.CMD_CREATE_ROOM, username, null, roomName));
    }

    /** 加入聊天室 */
    public void joinRoom(String roomName) {
        send(new ChatMessage(ChatMessage.CMD_JOIN_ROOM, username, null, roomName));
    }

    /** 退出聊天室 */
    public void leaveRoom(String roomName) {
        send(new ChatMessage(ChatMessage.CMD_LEAVE_ROOM, username, null, roomName));
    }

    /** 删除聊天室（仅房主） */
    public void deleteRoom(String roomName) {
        send(new ChatMessage(ChatMessage.CMD_DELETE_ROOM, username, null, roomName));
    }

    /** 查询聊天室列表 */
    public void requestRoomList() {
        send(new ChatMessage(ChatMessage.CMD_ROOM_LIST, username, null, null));
    }

    /** 查询历史记录（query: 日期 2026-12-20 / 好友名 / room:房间名） */
    public void requestHistory(String query) {
        send(new ChatMessage(ChatMessage.CMD_HISTORY, username, null, query));
    }

    /** 底层发送 */
    private synchronized void send(ChatMessage msg) {
        // ObjectOutputStream 用 try-with-resources 确保关闭（关闭即 flush，数据完整写入底层流）
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(bos)) {
            oos.writeObject(msg);
        } catch (IOException e) {
            System.err.println("消息序列化失败: " + e.getMessage());
            return;
        }
        byte[] data = bos.toByteArray();
        if (data.length > MAX_PACKET_SIZE) {
            System.err.println("报文过大 (" + data.length + " 字节)，请缩短内容");
            return;
        }
        try {
            DatagramPacket packet = new DatagramPacket(data, data.length,
                    InetAddress.getByName(serverHost), serverPort);
            socket.send(packet);
        } catch (IOException e) {
            System.err.println("发送失败: " + e.getMessage());
        }
    }

    /** 底层接收 */
    private ChatMessage receive() {
        try {
            byte[] buffer = new byte[MAX_PACKET_SIZE];
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            socket.receive(packet);
            // try-with-resources 确保 ObjectInputStream 使用后即关闭
            try (ObjectInputStream ois = new ObjectInputStream(
                    new ByteArrayInputStream(packet.getData(), 0, packet.getLength()))) {
                Object obj = ois.readObject();
                if (obj instanceof ChatMessage) {
                    return (ChatMessage) obj;
                }
            }
        } catch (SocketTimeoutException e) {
            // 超时：视为暂未收到消息，返回 null（登录阶段表示服务器无响应）
            return null;
        } catch (SocketException e) {
            // socket 关闭导致的异常，属于正常退出
            if (running) {
                System.err.println("接收异常: " + e.getMessage());
            }
        } catch (Exception e) {
            System.err.println("接收失败: " + e.getMessage());
        }
        return null;
    }

    // ============ 聊天室本地状态 ============

    public Set<String> getJoinedRooms() {
        return Collections.unmodifiableSet(joinedRooms);
    }

    // ============ 公共命令入口（命令行与 GUI 共用） ============

    /**
     * 解析并执行一行命令。
     * 以 "/" 开头为命令，否则视为群聊消息。
     * @return true 表示已退出
     */
    public boolean handleCommand(String line) {
        if (line == null) return false;
        line = line.trim();
        if (line.isEmpty()) return false;

        if (line.equals("/quit")) {
            stop();
            return true;
        } else if (line.startsWith("/msg ")) {
            String rest = line.substring(5).trim();
            int sp = rest.indexOf(' ');
            if (sp < 0) {
                emit("用法: /msg 用户名 内容");
                return false;
            }
            sendPrivate(rest.substring(0, sp), rest.substring(sp + 1));
        } else if (line.startsWith("/newroom ")) {
            createRoom(line.substring(9).trim());
        } else if (line.startsWith("/join ")) {
            joinRoom(line.substring(6).trim());
        } else if (line.startsWith("/leave ")) {
            leaveRoom(line.substring(7).trim());
        } else if (line.startsWith("/delroom ")) {
            deleteRoom(line.substring(9).trim());
        } else if (line.equals("/rooms")) {
            requestRoomList();
        } else if (line.startsWith("/room ")) {
            String rest = line.substring(6).trim();
            int sp = rest.indexOf(' ');
            if (sp < 0) {
                emit("用法: /room 房间名 内容");
                return false;
            }
            sendRoom(rest.substring(0, sp), rest.substring(sp + 1));
        } else if (line.startsWith("/history")) {
            String query = line.substring("/history".length()).trim();
            if (query.isEmpty()) {
                emit("用法: /history 日期(如2026-12-20) | 好友名 | room:房间名");
                return false;
            }
            requestHistory(query);
        } else if (line.equals("/users")) {
            requestUserList();
        } else if (line.startsWith("/")) {
            emit("未知命令: " + line);
        } else {
            sendPublic(line);
        }
        return false;
    }

    private void emit(String text) {
        if (listener != null) {
            // 本地提示包装为系统消息，交由 GUI 的 onControl 显示在当前会话
            listener.onControl(new ChatMessage(ChatMessage.CMD_SYSTEM, "系统", null, text));
        } else {
            System.out.println("[提示] " + text);
        }
    }

    // ============ 主程序入口：纯命令行交互 ============

    public static void main(String[] args) {
        Scanner scanner = new Scanner(System.in);
        System.out.print("请输入用户名: ");
        String username = scanner.nextLine().trim();
        System.out.print("请输入密码: ");
        String password = scanner.nextLine().trim();
        System.out.print("请输入服务器地址 (默认 localhost): ");
        String host = scanner.nextLine().trim();
        if (host.isEmpty()) host = "localhost";
        System.out.print("请输入服务器端口 (默认 9877): ");
        String portStr = scanner.nextLine().trim();
        int port = portStr.isEmpty() ? 9877 : Integer.parseInt(portStr);

        ChatClient client = new ChatClient(host, port, username);
        if (!client.start(password)) {
            return;
        }

        System.out.println("命令说明：");
        System.out.println("  直接输入文字            -> 群聊");
        System.out.println("  /msg 用户名 内容        -> 私聊");
        System.out.println("  /newroom 房间名         -> 创建聊天室");
        System.out.println("  /join 房间名            -> 加入聊天室");
        System.out.println("  /leave 房间名           -> 退出聊天室");
        System.out.println("  /delroom 房间名         -> 删除聊天室（仅房主）");
        System.out.println("  /rooms                  -> 查看聊天室列表");
        System.out.println("  /room 房间名 内容       -> 向聊天室发言");
        System.out.println("  /history 日期|好友|room:房间 -> 查询历史记录");
        System.out.println("  /users                  -> 查看在线用户");
        System.out.println("  /quit                   -> 退出");

        while (client.running) {
            System.out.print(">");
            String line;
            try {
                line = scanner.nextLine();
            } catch (NoSuchElementException e) {
                break;
            }
            if (client.handleCommand(line)) {
                break;
            }
        }
        System.out.println("已退出聊天。");
    }
}
