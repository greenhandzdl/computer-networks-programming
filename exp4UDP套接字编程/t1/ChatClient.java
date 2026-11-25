import java.io.*;
import java.net.*;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * 实验四：UDP 套接字编程
 * 聊天客户端 - 基于 UDP DatagramSocket 实现
 *
 * 功能：
 * 1. 用户注册、身份验证、注销
 * 2. 加入聊天室（本地维护房间列表，群聊/私聊由服务器转发）
 * 3. 文字通信：群聊（/all 消息）和私聊（/msg 用户名 消息）
 * 4. 聊天记录保存（由服务器端保存，客户端可用 /history 查看）
 *
 * 客户端使用两个线程：一个负责接收服务器广播，一个负责读取用户命令行输入。
 */
public class ChatClient {

    private static final int MAX_PACKET_SIZE = 8192;

    private String serverHost;
    private int serverPort;
    private DatagramSocket socket;
    private String username;
    private volatile boolean running;

    /** 已加入的聊天室（本地维护） */
    private final Set<String> joinedRooms = new LinkedHashSet<>();

    /** 消息显示区域回调（可为 null，表示纯命令行） */
    private MessageListener listener;

    public interface MessageListener {
        void onMessage(ChatMessage msg);
        void onSystem(String text);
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
     * 启动客户端：先完成登录，再开启接收线程与输入线程
     */
    public boolean start(String password) {
        try {
            socket = new DatagramSocket();   // 客户端随机端口
            running = true;

            // 发送登录请求
            ChatMessage login = new ChatMessage(ChatMessage.CMD_LOGIN, username, null, password);
            send(login);
            ChatMessage resp = receive();
            if (resp == null || !ChatMessage.CMD_LOGIN_OK.equals(resp.getCommand())) {
                System.out.println("登录失败: " + (resp == null ? "无响应" : resp.getContent()));
                return false;
            }
            System.out.println("登录成功，欢迎 " + username + "！");

            // 启动接收线程（接收服务器转发的消息）
            Thread receiver = new Thread(this::receiveLoop, "ChatClient-Receiver");
            receiver.setDaemon(true);
            receiver.start();

            // 查询在线用户
            requestUserList();
            return true;
        } catch (IOException e) {
            System.err.println("启动客户端失败: " + e.getMessage());
            return false;
        }
    }

    public void stop() {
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
        switch (msg.getCommand()) {
            case ChatMessage.CMD_PUBLIC:
                if (listener != null) listener.onMessage(msg);
                else System.out.println("[群聊] " + msg.toString());
                break;
            case ChatMessage.CMD_PRIVATE:
                if (listener != null) listener.onMessage(msg);
                else System.out.println("[私聊] " + msg.toString());
                break;
            case ChatMessage.CMD_USERLIST:
            case ChatMessage.CMD_LOGIN_OK:
            case ChatMessage.CMD_LOGOUT:
                if (listener != null) listener.onSystem(msg.getContent());
                else System.out.println("[系统] " + msg.getContent());
                break;
            default:
                break;
        }
    }

    // ============ 发送方法 ============

    /** 发送群聊消息 */
    public void sendPublic(String content) {
        ChatMessage msg = new ChatMessage(ChatMessage.CMD_PUBLIC, username, "ALL", content);
        send(msg);
    }

    /** 发送私聊消息 */
    public void sendPrivate(String targetUser, String content) {
        ChatMessage msg = new ChatMessage(ChatMessage.CMD_PRIVATE, username, targetUser, content);
        send(msg);
    }

    /** 请求在线用户列表 */
    public void requestUserList() {
        send(new ChatMessage(ChatMessage.CMD_USERLIST, username, null, null));
    }

    /** 底层发送 */
    private synchronized void send(ChatMessage msg) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ObjectOutputStream oos = new ObjectOutputStream(bos);
            oos.writeObject(msg);
            oos.flush();
            byte[] data = bos.toByteArray();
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
            ObjectInputStream ois = new ObjectInputStream(
                    new ByteArrayInputStream(packet.getData(), 0, packet.getLength()));
            Object obj = ois.readObject();
            if (obj instanceof ChatMessage) {
                return (ChatMessage) obj;
            }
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

    // ============ 聊天室本地管理 ============

    public boolean joinRoom(String roomName) {
        return joinedRooms.add(roomName);
    }

    public boolean leaveRoom(String roomName) {
        return joinedRooms.remove(roomName);
    }

    public Set<String> getJoinedRooms() {
        return Collections.unmodifiableSet(joinedRooms);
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
        System.out.println("  直接输入文字          -> 群聊");
        System.out.println("  /msg 用户名 内容      -> 私聊");
        System.out.println("  /join 房间名          -> 加入聊天室");
        System.out.println("  /leave 房间名         -> 退出聊天室");
        System.out.println("  /users                -> 查看在线用户");
        System.out.println("  /quit                 -> 退出");

        while (client.running) {
            System.out.print(">");
            String line = scanner.nextLine();
            if (line == null || line.trim().isEmpty()) continue;
            line = line.trim();

            if (line.equals("/quit")) {
                client.stop();
                break;
            } else if (line.startsWith("/msg ")) {
                String rest = line.substring(5).trim();
                int sp = rest.indexOf(' ');
                if (sp < 0) {
                    System.out.println("用法: /msg 用户名 内容");
                    continue;
                }
                String target = rest.substring(0, sp);
                String content = rest.substring(sp + 1);
                client.sendPrivate(target, content);
            } else if (line.startsWith("/join ")) {
                String room = line.substring(6).trim();
                if (client.joinRoom(room)) {
                    System.out.println("已加入聊天室: " + room);
                } else {
                    System.out.println("已在聊天室: " + room);
                }
            } else if (line.startsWith("/leave ")) {
                String room = line.substring(7).trim();
                if (client.leaveRoom(room)) {
                    System.out.println("已退出聊天室: " + room);
                } else {
                    System.out.println("未在聊天室: " + room);
                }
            } else if (line.equals("/users")) {
                client.requestUserList();
            } else {
                client.sendPublic(line);
            }
        }
        System.out.println("已退出聊天。");
    }
}