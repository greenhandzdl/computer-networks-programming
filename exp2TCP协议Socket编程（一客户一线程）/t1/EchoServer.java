import java.io.*;
import java.net.*;
import java.util.concurrent.*;

/**
 * 实验二：TCP协议Socket编程（一客户一线程）
 * Echo服务器 - 基于虚拟线程（Virtual Thread）的并发模型
 *
 * 设计要点（提升鲁棒性）：
 * 1. 每个客户端连接由一个虚拟线程处理，实现"一客户一线程"的高并发模型；
 *    虚拟线程由 JVM 调度，创建/销毁成本极低，可支撑海量连接。
 * 2. 通过 Semaphore 限制最大并发连接数，防止无界创建虚拟线程耗尽资源；
 *    超限时向客户端回送明确的拒绝消息再关闭连接，
 *    使客户端能区分"服务器繁忙"与"网络故障"，而不是只能看到读超时。
 * 3. 真正的优雅关闭：shutdown() 会关闭 ServerSocket 以唤醒阻塞中的 accept()，
 *    否则 accept 循环永不退出，端口无法释放。
 * 4. 端口可配置；ClientHandler 实现 Runnable 而非继承 Thread，交由 ExecutorService 调度。
 * 5. 实现 AutoCloseable，便于在 try-with-resources 中管理生命周期。
 */
public class EchoServer implements AutoCloseable {

    private static final int DEFAULT_PORT = 8888;
    private static final int DEFAULT_MAX_CONNECTIONS = 1024;
    /** 客户端 socket 读超时（毫秒），0 表示永不超时；用于避免慢速客户端长期占用虚拟线程 */
    private static final int CLIENT_TIMEOUT_MS = 0;

    /** 连接数超限时回送给客户端的拒绝消息 */
    public static final String REJECT_MESSAGE = "SERVER_BUSY: 连接数已达上限，请稍后重试";

    private final int port;
    private final int maxConnections;
    private final ExecutorService executor;
    private final Semaphore connectionLimiter;
    private volatile boolean running = false;
    private volatile boolean listening = false;
    private volatile ServerSocket serverSocket;
    private final AtomicBooleanHolder closed = new AtomicBooleanHolder();

    /** 简单的幂等标志，保证 shutdown 只执行一次清理动作 */
    private static final class AtomicBooleanHolder {
        private final java.util.concurrent.atomic.AtomicBoolean value =
                new java.util.concurrent.atomic.AtomicBoolean(false);

        boolean compareAndSetFalseToTrue() {
            return value.compareAndSet(false, true);
        }
    }

    public EchoServer() {
        this(DEFAULT_PORT, DEFAULT_MAX_CONNECTIONS);
    }

    public EchoServer(int port) {
        this(port, DEFAULT_MAX_CONNECTIONS);
    }

    public EchoServer(int port, int maxConnections) {
        if (maxConnections <= 0) {
            throw new IllegalArgumentException("最大连接数必须大于 0: " + maxConnections);
        }
        this.port = port;
        this.maxConnections = maxConnections;
        // 为每个任务分配一个新虚拟线程（Java 21+）
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
        // 限制并发连接数，超过则拒绝，防止资源耗尽
        this.connectionLimiter = new Semaphore(maxConnections);
    }

    public void start() throws IOException {
        running = true;
        ServerSocket ss = new ServerSocket(port);
        this.serverSocket = ss;
        this.listening = true;
        System.out.println("Echo服务器启动（虚拟线程模式），监听端口 " + port
                + "，最大并发连接 " + maxConnections);

        try {
            while (running) {
                Socket clientSocket;
                try {
                    clientSocket = ss.accept();
                } catch (SocketException se) {
                    // shutdown() 关闭 ServerSocket 会让 accept 抛出 SocketException，属正常退出路径
                    if (running) {
                        System.err.println("接受连接时发生异常: " + se.getMessage());
                    }
                    break;
                }

                // 先 accept 再获取许可：若超限则回送拒绝消息并关闭连接，
                // 让客户端能立刻感知到拒绝，而不是让连接滞留在 backlog 中。
                if (!connectionLimiter.tryAcquire()) {
                    System.out.println("连接数已达上限 " + maxConnections + "，拒绝新连接");
                    reject(clientSocket);
                    continue;
                }

                executor.submit(new ClientHandler(clientSocket, connectionLimiter, CLIENT_TIMEOUT_MS));
            }
        } finally {
            shutdown();
        }
    }

    /**
     * 向被拒绝的客户端回送拒绝消息后关闭连接
     */
    private void reject(Socket socket) {
        try {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeUTF(REJECT_MESSAGE);
            out.flush();
        } catch (IOException ignored) {
            // 客户端可能已断开，忽略
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * 优雅关闭：
     * 1. 关闭 ServerSocket，唤醒阻塞中的 accept()，使接收循环真正退出并释放端口；
     * 2. 停止接受新任务，等待在途任务完成（超时则强制中断）。
     */
    public void shutdown() {
        if (!closed.compareAndSetFalseToTrue()) {
            return; // 已关闭过，幂等返回
        }
        running = false;

        // 关键：关闭监听 socket，accept() 才会从阻塞中返回，端口才会真正释放
        ServerSocket ss = this.serverSocket;
        if (ss != null && !ss.isClosed()) {
            try {
                ss.close();
            } catch (IOException e) {
                System.err.println("关闭 ServerSocket 失败: " + e.getMessage());
            }
        }
        this.listening = false;

        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        System.out.println("Echo服务器已关闭");
    }

    /** 支持 try-with-resources */
    @Override
    public void close() {
        shutdown();
    }

    /** 服务器是否已开始监听（供测试与健康检查使用，无需建立连接探测） */
    public boolean isListening() {
        return listening;
    }

    public int getPort() {
        return port;
    }

    public int getMaxConnections() {
        return maxConnections;
    }

    public static void main(String[] args) {
        int port = DEFAULT_PORT;
        if (args.length > 0) {
            try {
                port = Integer.parseInt(args[0]);
            } catch (NumberFormatException e) {
                System.err.println("端口参数无效，使用默认端口 " + DEFAULT_PORT);
            }
        }

        EchoServer server = new EchoServer(port);
        // JVM 关闭钩子，保证 Ctrl+C 时能优雅关闭
        Runtime.getRuntime().addShutdownHook(new Thread(server::shutdown));
        try {
            server.start();
        } catch (IOException e) {
            System.err.println("服务器启动失败: " + e.getMessage());
            System.exit(1);
        }
    }
}

/**
 * 客户端处理器 - 实现 Runnable，交由 ExecutorService 调度到虚拟线程
 */
class ClientHandler implements Runnable {
    private final Socket clientSocket;
    private final Semaphore connectionLimiter;
    private final int timeoutMs;

    public ClientHandler(Socket socket, Semaphore connectionLimiter, int timeoutMs) {
        this.clientSocket = socket;
        this.connectionLimiter = connectionLimiter;
        this.timeoutMs = timeoutMs;
    }

    @Override
    public void run() {
        String threadName = Thread.currentThread().toString();
        try {
            // 设置读超时，避免慢速/死连接长期占用虚拟线程
            if (timeoutMs > 0) {
                try {
                    clientSocket.setSoTimeout(timeoutMs);
                } catch (SocketException se) {
                    System.err.println(threadName + " 设置超时失败: " + se.getMessage());
                }
            }

            try (DataInputStream in = new DataInputStream(clientSocket.getInputStream());
                 DataOutputStream out = new DataOutputStream(clientSocket.getOutputStream())) {

                System.out.println(threadName + " 开始处理客户端");

                while (true) {
                    // 读取客户端发送的消息；客户端断开时 readUTF 抛 EOFException
                    String message = in.readUTF();
                    System.out.println(threadName + " 收到消息: " + message);
                    // ECHO：原样返回
                    out.writeUTF(message);
                    out.flush();
                }
            } catch (EOFException e) {
                System.out.println(threadName + " 客户端断开连接");
            } catch (SocketTimeoutException e) {
                System.out.println(threadName + " 读取超时，关闭连接");
            } catch (IOException e) {
                // 写出失败通常意味着客户端已断开，属正常现象
                System.out.println(threadName + " 连接异常（客户端可能已断开）: " + e.getMessage());
            }
        } finally {
            // 释放连接许可，并关闭 socket
            connectionLimiter.release();
            try {
                clientSocket.close();
            } catch (IOException e) {
                System.err.println(threadName + " 关闭 socket 失败: " + e.getMessage());
            }
        }
    }
}
