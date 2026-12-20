import util.*;
import java.io.*;
import java.net.*;
import java.util.*;

/**
 * 实验四：UDP 套接字编程
 * 聊天室管理与历史记录功能测试
 *
 * 在进程内启动 ChatServer（随机端口），然后模拟三个用户完成：
 * 1. 登录
 * 2. 创建聊天室 / 加入 / 退出 / 删除（含权限校验）
 * 3. 聊天室消息只发给成员
 * 4. 历史记录查询（room:房间名）
 *
 * 用法: java ChatRoomTest [服务器端口]（不传则自动在空闲端口启动服务器）
 */
public class ChatRoomTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        int port;
        ChatServer server = null;
        Thread serverThread = null;

        if (args.length > 0) {
            port = Integer.parseInt(args[0]);
        } else {
            // 自动找一个空闲端口并启动服务器
            try (ServerSocket ss = new ServerSocket(0)) {
                port = ss.getLocalPort();
            }
            server = new ChatServer(port);
            serverThread = new Thread(server::start, "test-chat-server");
            serverThread.setDaemon(true);
            serverThread.start();
            Thread.sleep(500);
        }

        System.out.println("测试服务器端口: " + port);
        System.out.println("========================================");

        // ---- 用户登录 ----
        TestUser alice = new TestUser("alice", port);
        TestUser bob = new TestUser("bob", port);
        TestUser carol = new TestUser("carol", port);
        alice.login("pwd1");
        bob.login("pwd2");
        carol.login("pwd3");
        check("三个用户登录成功",
                alice.lastLoginOk && bob.lastLoginOk && carol.lastLoginOk);

        // ---- 创建聊天室 ----
        alice.send(new ChatMessage(ChatMessage.Command.CREATE_ROOM, "alice", null, "general"));
        ChatMessage r = alice.waitFor(ChatMessage.Command.ROOM_OK, 2000);
        check("alice 创建聊天室 general 成功", r != null);

        // 重名创建应失败
        alice.send(new ChatMessage(ChatMessage.Command.CREATE_ROOM, "alice", null, "general"));
        ChatMessage r2 = alice.waitFor(ChatMessage.Command.ROOM_FAIL, 2000);
        check("重复创建同名聊天室被拒绝", r2 != null);

        // ---- 加入聊天室 ----
        bob.send(new ChatMessage(ChatMessage.Command.JOIN_ROOM, "bob", null, "general"));
        ChatMessage r3 = bob.waitFor(ChatMessage.Command.ROOM_OK, 2000);
        check("bob 加入聊天室成功", r3 != null);

        carol.send(new ChatMessage(ChatMessage.Command.JOIN_ROOM, "carol", null, "general"));
        ChatMessage r4 = carol.waitFor(ChatMessage.Command.ROOM_OK, 2000);
        check("carol 加入聊天室成功", r4 != null);

        // 加入不存在的房间应失败
        bob.send(new ChatMessage(ChatMessage.Command.JOIN_ROOM, "bob", null, "nonexistent"));
        ChatMessage r5 = bob.waitFor(ChatMessage.Command.ROOM_FAIL, 2000);
        check("加入不存在的聊天室被拒绝", r5 != null);

        // ---- 聊天室消息只发给成员 ----
        bob.drain();
        alice.send(new ChatMessage(ChatMessage.Command.ROOM_MSG, "alice", "general", "大家好，这是房间消息"));
        ChatMessage got = bob.waitFor(ChatMessage.Command.ROOM_MSG, 2000);
        check("bob 收到房间消息", got != null && "大家好，这是房间消息".equals(got.getContent()));

        ChatMessage gotCarol = carol.waitFor(ChatMessage.Command.ROOM_MSG, 2000);
        check("carol 收到房间消息", gotCarol != null);

        // 退出房间后不再收到消息
        bob.send(new ChatMessage(ChatMessage.Command.LEAVE_ROOM, "bob", null, "general"));
        ChatMessage leaveR = bob.waitFor(ChatMessage.Command.ROOM_OK, 2000);
        check("bob 退出聊天室成功", leaveR != null);

        bob.drain();
        alice.send(new ChatMessage(ChatMessage.Command.ROOM_MSG, "alice", "general", "bob 已退出后发送的消息"));
        ChatMessage shouldNotGet = bob.waitFor(ChatMessage.Command.ROOM_MSG, 1500);
        check("bob 退出后不再收到房间消息", shouldNotGet == null);

        // 非成员发言被拒绝
        bob.send(new ChatMessage(ChatMessage.Command.ROOM_MSG, "bob", "general", "我也在房间外发言"));
        ChatMessage denyR = bob.waitFor(ChatMessage.Command.ROOM_FAIL, 2000);
        check("非成员发言被拒绝", denyR != null);

        // ---- 删除权限校验 ----
        carol.send(new ChatMessage(ChatMessage.Command.DELETE_ROOM, "carol", null, "general"));
        ChatMessage delDeny = carol.waitFor(ChatMessage.Command.ROOM_FAIL, 2000);
        check("非房主删除聊天室被拒绝", delDeny != null);

        alice.send(new ChatMessage(ChatMessage.Command.DELETE_ROOM, "alice", null, "general"));
        ChatMessage delOk = alice.waitFor(ChatMessage.Command.ROOM_OK, 2000);
        check("房主删除聊天室成功", delOk != null);

        // ---- 历史记录查询 ----
        // 先造一些可查询的历史：重新建房间并发消息
        alice.send(new ChatMessage(ChatMessage.Command.CREATE_ROOM, "alice", null, "histroom"));
        alice.waitFor(ChatMessage.Command.ROOM_OK, 2000);
        carol.send(new ChatMessage(ChatMessage.Command.JOIN_ROOM, "carol", null, "histroom"));
        carol.waitFor(ChatMessage.Command.ROOM_OK, 2000);
        alice.send(new ChatMessage(ChatMessage.Command.ROOM_MSG, "alice", "histroom", "历史测试消息XYZ"));
        Thread.sleep(500);

        alice.send(new ChatMessage(ChatMessage.Command.HISTORY, "alice", null, "room:histroom"));
        ChatMessage hist = alice.waitFor(ChatMessage.Command.HISTORY, 2000);
        check("按房间查询历史记录包含刚发的消息",
                hist != null && hist.getContent() != null && hist.getContent().contains("历史测试消息XYZ"));

        // 按日期查询公共记录（今天）
        String today = new java.text.SimpleDateFormat("yyyy-MM-dd").format(new Date());
        alice.send(new ChatMessage(ChatMessage.Command.HISTORY, "alice", null, today));
        ChatMessage histDay = alice.waitFor(ChatMessage.Command.HISTORY, 2000);
        check("按日期查询历史记录有响应", histDay != null);

        // ---- 注销时自动退出所有房间 ----
        // carol 仍在 histroom 中，注销后查询房间成员应不含 carol
        carol.drain(); // 清空历史消息，避免旧消息干扰后续 waitFor
        carol.send(new ChatMessage(ChatMessage.Command.LOGOUT, "carol", null, null));
        Thread.sleep(500);
        alice.send(new ChatMessage(ChatMessage.Command.ROOM_MSG, "alice", "histroom", "注销后消息"));
        ChatMessage afterLogout = carol.waitFor(ChatMessage.Command.ROOM_MSG, 1500);
        check("注销后自动退出所有房间（收不到消息）", afterLogout == null);

        // ---- 房间列表 ----
        alice.send(new ChatMessage(ChatMessage.Command.ROOM_LIST, "alice", null, null));
        ChatMessage listR = alice.waitFor(ChatMessage.Command.ROOM_LIST, 2000);
        check("查询房间列表有响应且包含 histroom",
                listR != null && listR.getContent() != null && listR.getContent().contains("histroom"));

        // ---- 清理 ----
        alice.stop();
        bob.stop();
        carol.stop();
        if (server != null) {
            server.stop();
        }

        System.out.println("========================================");
        System.out.println("通过: " + passed + "  失败: " + failed);
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("[PASS] " + name);
        } else {
            failed++;
            System.out.println("[FAIL] " + name);
        }
    }

    /** 测试用最小客户端：独立 UDP socket，可等待指定类型消息 */
    static class TestUser {
        private final String name;
        private final DatagramSocket socket;
        private final List<ChatMessage> received = Collections.synchronizedList(new ArrayList<>());
        volatile boolean lastLoginOk = false;

        TestUser(String name, int port) throws Exception {
            this.name = name;
            this.socket = new DatagramSocket();
            this.socket.setSoTimeout(200);
            this.port = port;
            // 接收线程
            Thread t = new Thread(() -> {
                byte[] buf = new byte[8192];
                while (!socket.isClosed()) {
                    try {
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        socket.receive(p);
                        ObjectInputStream ois = new ObjectInputStream(
                                new ByteArrayInputStream(p.getData(), 0, p.getLength()));
                        Object o = ois.readObject();
                        if (o instanceof ChatMessage) {
                            ChatMessage m = (ChatMessage) o;
                            // 只接收发给自己的消息（receiver 为空或等于自己用户名）
                            // 房间消息的 receiver 是房间名，服务器只转发给成员，
                            // 因此 Command.ROOM_MSG 一律接收；其余按 receiver/发送者过滤
                            if (m.getReceiver() == null || m.getReceiver().equals("ALL")
                                    || m.getReceiver().equals(name) || "server".equals(m.getSender())
                                    || m.getCommand() == ChatMessage.Command.ROOM_MSG) {
                                received.add(m);
                            }
                        }
                    } catch (SocketTimeoutException e) {
                        continue;
                    } catch (IOException e) {
                        return;
                    } catch (ClassNotFoundException e) {
                        return;
                    }
                }
            }, "recv-" + name);
            t.setDaemon(true);
            t.start();
        }

        private final int port;

        void login(String pwd) throws Exception {
            send(new ChatMessage(ChatMessage.Command.LOGIN, name, null, pwd));
            ChatMessage resp = waitFor(ChatMessage.Command.LOGIN_OK, 2000);
            lastLoginOk = resp != null;
            Thread.sleep(200);
        }

        void send(ChatMessage msg) throws Exception {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ObjectOutputStream oos = new ObjectOutputStream(bos);
            oos.writeObject(msg);
            oos.flush();
            byte[] data = bos.toByteArray();
            socket.send(new DatagramPacket(data, data.length, InetAddress.getByName("localhost"), port));
        }

        /** 等待指定命令类型的消息（排除登录广播等干扰） */
        ChatMessage waitFor(ChatMessage.Command command, long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                synchronized (received) {
                    for (ChatMessage m : received) {
                        if (command == m.getCommand()) {
                            received.remove(m);
                            return m;
                        }
                    }
                }
                Thread.sleep(50);
            }
            return null;
        }

        void drain() {
            synchronized (received) {
                received.clear();
            }
        }

        void stop() throws Exception {
            send(new ChatMessage(ChatMessage.Command.LOGOUT, name, null, null));
            Thread.sleep(200);
            socket.close();
        }
    }
}
