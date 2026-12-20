import util.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * 实验四：并发与资源安全测试
 *
 * 验证本轮并发/资源修复：
 * 1. ChatRoomManager.createRoomIfAbsent 并发同名创建只允许一个成功（原子 check-then-create）
 * 2. ChatRoomManager 高并发 join/leave/批量退出：无异常、状态一致（锁 + 并发集合）
 * 3. ChatClient 多线程并发 send 与并发 stop()：无死锁、干净关闭（send/stop 互斥）
 * 4. 序列化往返正确性（try-with-resources 关闭 ObjectOutputStream 后数据完整）
 */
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

    /** 测试0：序列化往返（验证 try-with-resources 关闭流后数据仍完整） */
    private static void testSerializationRoundTrip() throws Exception {
        ChatMessage original = new ChatMessage(ChatMessage.Command.PUBLIC, "alice", "ALL", "你好🎉测试");
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.io.ObjectOutputStream oos = new java.io.ObjectOutputStream(bos)) {
            oos.writeObject(original);
        } // close 即 flush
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

    /** 测试1：并发同名建房，只允许一个成功 */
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

    /** 测试2：高并发 join/leave/批量退出，无异常且状态一致 */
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

    /** 测试3：客户端并发 send 与并发 stop()，无死锁、干净关闭 */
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

        // 一个线程持续发送，另一个线程并发调用 stop()，验证无死锁
        AtomicInteger sendCount = new AtomicInteger(0);
        AtomicBoolean sending = new AtomicBoolean(true);
        Thread sender = new Thread(() -> {
            while (sending.get()) {
                try {
                    client.sendPublic("msg-" + sendCount.incrementAndGet());
                    Thread.sleep(1); // 降低 stop 后的日志噪音
                } catch (InterruptedException e) {
                    return;
                } catch (Throwable t) {
                    // stop 之后的异常属预期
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
        stopper.join(5000); // 最多等 5 秒，若死锁则超时
        sending.set(false);
        sender.join(3000);

        check("stop() 与并发 send() 无死锁（5 秒内完成）", stopped.get());
        check("发送线程随 stop 正常结束", !sender.isAlive());

        server.stop();
    }
}
