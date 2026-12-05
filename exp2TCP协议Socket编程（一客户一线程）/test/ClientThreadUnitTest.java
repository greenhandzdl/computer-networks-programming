import org.junit.jupiter.api.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 实验二 ClientThread 单元测试（基于 JUnit 5）
 *
 * 覆盖：
 * 1. 正常批量发送：消息条数与 ECHO 结果一致
 * 2. 条数为 0 时应立即完成，返回空列表
 * 3. 服务端提前断开：任务不应抛出未捕获异常，而应返回已成功条数
 * 4. 构造失败：传入已关闭的 socket 时构造函数应抛出 IOException（不再静默吞异常）
 * 5. 取消任务：cancel(true) 后任务应停止，且 get() 抛 CancellationException
 *
 * 注意：测试内的回显服务器使用独立的守护线程（而非 ExecutorService），
 * 避免 ExecutorService.close() 等待永不结束的 accept 循环而造成死锁。
 */
@DisplayName("ClientThread (SwingWorker) 单元测试")
class ClientThreadUnitTest {

    /** 需要在测试结束后关闭的服务器 socket */
    private final List<ServerSocket> serversToClose = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (ServerSocket ss : serversToClose) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
        }
        serversToClose.clear();
    }

    /** 启动一个回显服务器（独立守护线程），返回端口 */
    private int startEchoServer() throws IOException {
        ServerSocket ss = new ServerSocket(0);
        serversToClose.add(ss);
        int port = ss.getLocalPort();
        Thread acceptor = new Thread(() -> {
            while (!ss.isClosed()) {
                try {
                    Socket client = ss.accept();
                    Thread worker = new Thread(() -> {
                        try (DataInputStream in = new DataInputStream(client.getInputStream());
                             DataOutputStream out = new DataOutputStream(client.getOutputStream())) {
                            while (true) {
                                String msg = in.readUTF();
                                out.writeUTF(msg);
                                out.flush();
                            }
                        } catch (IOException ignored) {
                            // 客户端断开
                        } finally {
                            try { client.close(); } catch (IOException ignored) { }
                        }
                    });
                    worker.setDaemon(true);
                    worker.start();
                } catch (IOException e) {
                    return;
                }
            }
        }, "unit-test-echo-acceptor");
        acceptor.setDaemon(true);
        acceptor.start();
        return port;
    }

    @Test
    @DisplayName("正常批量发送：条数与 ECHO 结果一致")
    void testBatchSend() throws Exception {
        int port = startEchoServer();
        try (Socket socket = new Socket("localhost", port)) {
            ClientThread worker = new ClientThread(socket, 20);
            worker.execute();
            List<String> results = worker.get(20, TimeUnit.SECONDS);
            assertEquals(20, results.size(), "应完成 20 条消息");
            assertTrue(results.get(0).startsWith("Message-0-"), "首条消息格式不符: " + results.get(0));
            assertTrue(results.get(19).startsWith("Message-19-"), "末条消息格式不符: " + results.get(19));
        }
    }

    @Test
    @DisplayName("条数为 0：立即完成并返回空列表")
    void testZeroCount() throws Exception {
        int port = startEchoServer();
        try (Socket socket = new Socket("localhost", port)) {
            ClientThread worker = new ClientThread(socket, 0);
            worker.execute();
            List<String> results = worker.get(10, TimeUnit.SECONDS);
            assertTrue(results.isEmpty(), "0 条消息应返回空列表");
        }
    }

    @Test
    @DisplayName("服务端提前断开：任务不抛未捕获异常，返回已成功条数")
    void testServerDisconnectMidway() throws Exception {
        // 启动一个"回一条就关闭"的服务器
        ServerSocket ss = new ServerSocket(0);
        serversToClose.add(ss);
        int port = ss.getLocalPort();
        Thread server = new Thread(() -> {
            try {
                Socket client = ss.accept();
                try (DataInputStream in = new DataInputStream(client.getInputStream());
                     DataOutputStream out = new DataOutputStream(client.getOutputStream())) {
                    String msg = in.readUTF();
                    out.writeUTF(msg);
                    out.flush();
                } catch (IOException ignored) {
                } finally {
                    try { client.close(); } catch (IOException ignored) { }
                }
            } catch (IOException ignored) {
            }
        }, "unit-test-one-shot-server");
        server.setDaemon(true);
        server.start();

        try (Socket socket = new Socket("localhost", port)) {
            ClientThread worker = new ClientThread(socket, 100);
            worker.execute();
            // 关键：不应抛 ExecutionException（通信中断已被内部捕获并降级处理）
            List<String> results = worker.get(20, TimeUnit.SECONDS);
            assertTrue(results.size() < 100,
                    "服务端断开后应提前结束，实际完成 " + results.size() + " 条");
        }
    }

    @Test
    @DisplayName("构造失败：socket 已关闭时构造函数抛出 IOException")
    void testConstructorThrowsOnClosedSocket() throws Exception {
        Socket socket = new Socket();
        socket.close(); // 已关闭的 socket
        assertThrows(IOException.class, () -> new ClientThread(socket, 1),
                "构造函数应抛出 IOException，而不是静默吞掉异常");
    }

    @Test
    @DisplayName("取消任务：cancel 后任务停止，get 抛 CancellationException")
    void testCancel() throws Exception {
        int port = startEchoServer();
        try (Socket socket = new Socket("localhost", port)) {
            ClientThread worker = new ClientThread(socket, 1000000);
            worker.execute();
            Thread.sleep(200);
            boolean cancelled = worker.cancel(true);
            assertTrue(cancelled || worker.isDone(), "任务应已取消或完成");
            assertThrows(CancellationException.class, () -> worker.get(5, TimeUnit.SECONDS),
                    "取消后 get() 应抛 CancellationException");
        }
    }
}
