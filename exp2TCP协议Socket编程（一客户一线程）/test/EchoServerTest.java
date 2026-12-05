import org.junit.jupiter.api.*;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 实验二 EchoServer 集成测试（基于 JUnit 5）
 *
 * 启动真实的 EchoServer（虚拟线程模式），用真实 Socket 客户端验证：
 * 1. ECHO 正确性
 * 2. 并发连接下 ECHO 不串包
 * 3. 客户端断开时服务器能正常清理、不崩溃
 * 4. 最大连接数限制生效（超限连接被立即关闭）
 * 5. 优雅关闭（awaitTermination）后端口不再接受连接
 * 6. 端口可配置
 * 7. 异常输入（非法端口、maxConnections<=0）被正确拒绝
 *
 * 运行方式见 run.py 的“测试”菜单项（JUnit Platform Console Standalone）。
 */
@DisplayName("EchoServer 虚拟线程服务器测试")
class EchoServerTest {

    /** 在指定端口启动服务器（后台守护线程），返回实例 */
    private EchoServer startServer(int port, int maxConn) throws Exception {
        EchoServer server = new EchoServer(port, maxConn);
        Thread t = new Thread(() -> {
            try {
                server.start();
            } catch (IOException ignored) {
            }
        }, "test-server-" + port);
        t.setDaemon(true);
        t.start();
        awaitListening(server);
        return server;
    }

    /**
     * 等待服务器进入监听状态。
     * 刻意不使用"建立探测连接"的方式：探测连接会占用一个连接许可，
     * 与后续测试用例（尤其是最大连接数限制）产生竞态。
     */
    private void awaitListening(EchoServer server) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (server.isListening()) {
                return;
            }
            Thread.sleep(50);
        }
        fail("服务器未在预期时间内开始监听");
    }

    /** 建立一条已连接的 ECHO 客户端通道 */
    private Socket connect(int port) throws IOException {
        return new Socket("localhost", port);
    }

    @Test
    @DisplayName("单连接 ECHO 正确性：发送什么收到什么")
    void testSingleEcho() throws Exception {
        try (EchoServer server = startServer(19101, 16);
             Socket socket = connect(19101);
             DataOutputStream out = new DataOutputStream(socket.getOutputStream());
             DataInputStream in = new DataInputStream(socket.getInputStream())) {

            for (int i = 0; i < 10; i++) {
                String msg = "hello-" + i;
                out.writeUTF(msg);
                out.flush();
                String echo = in.readUTF();
                assertEquals(msg, echo, "第 " + i + " 条消息 ECHO 不一致");
            }
        }
    }

    @Test
    @DisplayName("空消息与超长消息均能正确 ECHO")
    void testEdgeCasePayloads() throws Exception {
        try (EchoServer server = startServer(19102, 16);
             Socket socket = connect(19102);
             DataOutputStream out = new DataOutputStream(socket.getOutputStream());
             DataInputStream in = new DataInputStream(socket.getInputStream())) {

            String[] payloads = {
                    "",                             // 空串
                    "中文与emoji🎉混合",              // UTF-8 多字节
                    "x".repeat(60000)               // 超长（接近 writeUTF 上限）
            };

            for (String payload : payloads) {
                out.writeUTF(payload);
                out.flush();
                String echo = in.readUTF();
                assertEquals(payload, echo, "payload 长度 " + payload.length() + " ECHO 不一致");
            }
        }
    }

    @Test
    @DisplayName("并发连接：多个客户端同时 ECHO 不串包")
    void testConcurrentEcho() throws Exception {
        int port = 19103;
        int clientCount = 20;
        int msgsPerClient = 30;
        try (EchoServer server = startServer(port, 64)) {
            // 客户端侧也用虚拟线程，模拟高并发客户端
            try (ExecutorService clients = Executors.newVirtualThreadPerTaskExecutor()) {
                CountDownLatch done = new CountDownLatch(clientCount);
                AtomicInteger success = new AtomicInteger(0);
                AtomicReference<Throwable> failure = new AtomicReference<>();

                for (int c = 0; c < clientCount; c++) {
                    final int cid = c;
                    clients.submit(() -> {
                        try (Socket socket = connect(port);
                             DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                             DataInputStream in = new DataInputStream(socket.getInputStream())) {
                            for (int i = 0; i < msgsPerClient; i++) {
                                String msg = "c" + cid + "-m" + i;
                                out.writeUTF(msg);
                                out.flush();
                                String echo = in.readUTF();
                                if (!msg.equals(echo)) {
                                    throw new AssertionError("串包！期望 " + msg + " 实际 " + echo);
                                }
                                success.incrementAndGet();
                            }
                        } catch (Throwable t) {
                            failure.compareAndSet(null, t);
                        } finally {
                            done.countDown();
                        }
                    });
                }

                assertTrue(done.await(60, TimeUnit.SECONDS), "并发客户端未在 60s 内完成");
                if (failure.get() != null) {
                    fail("并发测试失败: " + failure.get());
                }
                assertEquals(clientCount * msgsPerClient, success.get(), "并发 ECHO 总数不匹配");
            }
        }
    }

    @Test
    @DisplayName("客户端断开：服务器能正常清理并继续服务其他客户端")
    void testClientDisconnect() throws Exception {
        int port = 19104;
        try (EchoServer server = startServer(port, 16)) {
            // 第一个客户端：连上后立即断开
            Socket dropper = connect(port);
            dropper.close();
            Thread.sleep(300); // 给服务器清理时间

            // 第二个客户端：验证服务器仍正常工作
            try (Socket socket = connect(port);
                 DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                 DataInputStream in = new DataInputStream(socket.getInputStream())) {
                out.writeUTF("after-disconnect");
                out.flush();
                assertEquals("after-disconnect", in.readUTF());
            }
        }
    }

    @Test
    @DisplayName("最大连接数限制：超限的新连接被立即关闭")
    void testMaxConnectionsLimit() throws Exception {
        int port = 19105;
        int maxConn = 3;
        try (EchoServer server = startServer(port, maxConn)) {
            // 占满 maxConn 个连接（只连不发，保持不关）
            Socket[] holders = new Socket[maxConn];
            for (int i = 0; i < maxConn; i++) {
                holders[i] = connect(port);
            }
            Thread.sleep(400); // 确保许可被占满

            // 第 maxConn+1 个连接：服务器应回送明确的拒绝消息再关闭连接，
            // 使客户端能区分"服务器繁忙"与"网络故障"
            try (Socket extra = connect(port)) {
                extra.setSoTimeout(5000);
                DataInputStream in = new DataInputStream(extra.getInputStream());
                String response = in.readUTF();
                assertEquals(EchoServer.REJECT_MESSAGE, response,
                        "超限连接应收到明确的拒绝消息");
                // 服务器随后关闭连接，客户端应读到 EOF
                assertThrows(EOFException.class, () -> in.readUTF(),
                        "服务器回送拒绝消息后应关闭连接");
            }

            // 释放占用的连接后，服务器应能继续接受新连接
            for (Socket h : holders) {
                h.close();
            }
            Thread.sleep(500);
            try (Socket socket = connect(port);
                 DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                 DataInputStream in = new DataInputStream(socket.getInputStream())) {
                out.writeUTF("after-limit-release");
                out.flush();
                assertEquals("after-limit-release", in.readUTF());
            }
        }
    }

    @Test
    @DisplayName("优雅关闭：shutdown 后端口不再接受连接")
    void testGracefulShutdown() throws Exception {
        int port = 19106;
        EchoServer server = new EchoServer(port, 16);
        Thread t = new Thread(() -> {
            try {
                server.start();
            } catch (IOException ignored) {
            }
        }, "test-server-shutdown");
        t.setDaemon(true);
        t.start();
        awaitListening(server);

        // 验证可正常服务
        try (Socket socket = connect(port);
             DataOutputStream out = new DataOutputStream(socket.getOutputStream());
             DataInputStream in = new DataInputStream(socket.getInputStream())) {
            out.writeUTF("before-shutdown");
            out.flush();
            assertEquals("before-shutdown", in.readUTF());
        }

        // 触发优雅关闭
        server.shutdown();

        // 关闭后端口应不可再连接
        assertThrows(IOException.class, () -> {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("localhost", port), 1500);
            }
        }, "shutdown 后端口不应再接受连接");
    }

    @Test
    @DisplayName("端口可配置：自定义端口生效")
    void testCustomPort() throws Exception {
        int port = 19107;
        try (EchoServer server = startServer(port, 8);
             Socket socket = connect(port);
             DataOutputStream out = new DataOutputStream(socket.getOutputStream());
             DataInputStream in = new DataInputStream(socket.getInputStream())) {
            out.writeUTF("custom-port-test");
            out.flush();
            assertEquals("custom-port-test", in.readUTF());
        }
    }

    @Test
    @DisplayName("非法参数校验：maxConnections 必须大于 0")
    void testInvalidMaxConnections() {
        assertThrows(IllegalArgumentException.class,
                () -> new EchoServer(19108, 0),
                "maxConnections=0 应抛出 IllegalArgumentException");
        assertThrows(IllegalArgumentException.class,
                () -> new EchoServer(19108, -1),
                "maxConnections=-1 应抛出 IllegalArgumentException");
    }
}
