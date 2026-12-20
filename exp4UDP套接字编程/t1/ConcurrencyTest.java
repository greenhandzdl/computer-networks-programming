import util.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class ConcurrencyTest {
    private static int passed = 0, failed = 0;

    public static void main(String[] args) throws Exception {
        testSerializationRoundTrip();
        testCreateRoomIfAbsentAtomic();
        testRoomManagerConcurrentOps();
        testClientConcurrentSendAndStop();

        System.out.println("========================================");
        System.out.println("通过: " + passed + "  失败: " + failed);
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("[PASS] " + name); }
        else { failed++; System.out.println("[FAIL] " + name); }
    }

    private static void testSerializationRoundTrip() throws Exception {
        ChatMessage original = new ChatMessage(ChatMessage.Command.PUBLIC, "alice", "ALL", "你好🎉测试");
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.io.ObjectOutputStream oos = new java.io.ObjectOutputStream(bos)) {
            oos.writeObject(original);
        }
        byte[] data = bos.toByteArray();
        try (java.io.ObjectInputStream ois = new java.io.ObjectInputStream(
                new java.io.ByteArrayInputStream(data))) {
            ChatMessage back = (ChatMessage) ois.readObject();
            check("序列化往返：命令/发送者/内容/emoji 一致",
                    original.getCommand().equals(back.getCommand())
                    && original.getSender().equals(back.getSender())
                    && original.getContent().equals(back.getContent()));
        }
    }

    private static void testCreateRoomIfAbsentAtomic() throws Exception {
        ChatRoomManager mgr = new ChatRoomManager();
        int n = 64;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch gate = new CountDownLatch(1);
        AtomicInteger success = new AtomicInteger(0);
        List<Future<?>> fs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            final int id = i;
            fs.add(pool.submit(() -> {
                try { gate.await(); } catch (InterruptedException e) { return; }
                ChatRoomManager.ChatRoom r = mgr.createRoomIfAbsent("contended", "u" + id);
                if (r != null) success.incrementAndGet();
            }));
        }
        gate.countDown();
        for (Future<?> f : fs) f.get(10, TimeUnit.SECONDS);
        pool.shutdown();

        check("createRoomIfAbsent: 64 并发只有 1 个成功 (实际 " + success.get() + ")", success.get() == 1);
        long sameName = mgr.listRooms().stream()
                .filter(r -> "contended".equals(r.getRoomName())).count();
        check("同名房间只存在 1 个 (实际 " + sameName + ")", sameName == 1);
    }

    private static void testRoomManagerConcurrentOps() throws Exception {
        ChatRoomManager mgr = new ChatRoomManager();
        ChatRoomManager.ChatRoom room = mgr.createRoom("stress", "owner");
        int n = 32;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        AtomicInteger errors = new AtomicInteger(0);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<?>> fs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            final int id = i;
            fs.add(pool.submit(() -> {
                try { gate.await(); } catch (InterruptedException e) { return; }
                try {
                    String user = "u" + id;
                    for (int k = 0; k < 50; k++) {
                        mgr.joinRoom(room.getRoomId(), user);
                        mgr.isMember(room.getRoomId(), user);
                        mgr.getRoomMembers(room.getRoomId());
                        mgr.leaveRoom(room.getRoomId(), user);
                        if (k % 10 == 0) mgr.removeUserFromAllRooms(user);
                    }
                } catch (Throwable t) {
                    errors.incrementAndGet();
                    t.printStackTrace();
                }
            }));
        }
        gate.countDown();
        for (Future<?> f : fs) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();

        check("高并发 join/leave/批量退出无异常 (异常数 " + errors.get() + ")", errors.get() == 0);
        boolean consistent = true;
        try {
            mgr.listRooms();
            mgr.findRoomByName("stress");
            mgr.getRoomMembers(room.getRoomId());
        } catch (Throwable t) {
            consistent = false;
        }
        check("并发操作后管理器状态一致（查询不抛异常）", consistent);
    }

    private static void testClientConcurrentSendAndStop() throws Exception {
        int port = 19933;
        ChatServer server = new ChatServer(port);
        Thread st = new Thread(server::start);
        st.setDaemon(true);
        st.start();
        if (!server.awaitStarted(5000)) {
            System.err.println("警告：服务器启动超时");
        }

        ChatClient client = new ChatClient("localhost", port, "concurrent_user");
        boolean loginOk = client.start("pwd");
        check("客户端登录成功（验证 send/receive 序列化可用）", loginOk);
        if (!loginOk) {
            server.stop();
            return;
        }

        AtomicInteger sendCount = new AtomicInteger(0);
        AtomicBoolean sending = new AtomicBoolean(true);
        Thread sender = new Thread(() -> {
            while (sending.get()) {
                try {
                    client.sendPublic("msg-" + sendCount.incrementAndGet());
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    return;
                } catch (Throwable t) {
                }
            }
        });
        sender.setDaemon(true);
        sender.start();

        Thread.sleep(200);
        final AtomicBoolean stopped = new AtomicBoolean(false);
        Thread stopper = new Thread(() -> {
            client.stop();
            stopped.set(true);
        });
        stopper.setDaemon(true);
        stopper.start();
        stopper.join(5000);
        sending.set(false);
        sender.join(3000);

        check("stop() 与并发 send() 无死锁（5 秒内完成）", stopped.get());
        check("发送线程随 stop 正常结束", !sender.isAlive());

        server.stop();
    }
}
