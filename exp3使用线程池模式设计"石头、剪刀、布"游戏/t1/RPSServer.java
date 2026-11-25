import java.io.*;
import java.net.*;
import java.util.concurrent.*;

/**
 * 实验三：使用线程池模式设计"石头、剪刀、布"游戏
 * 服务器端程序 - 使用线程池管理客户端连接
 *
 * 线程池工作原理：
 * 1. 预先创建固定大小的线程池
 * 2. 接受客户端连接
 * 3. 将客户端请求提交到线程池执行（超过池大小时排队等候）
 * 4. 根据游戏协议计算游戏结果
 * 5. 返回结果给客户端
 */
public class RPSServer {
    private static final int PORT = 9999;
    private static final int POOL_SIZE = 10; // 线程池大小

    private ServerSocket serverSocket;
    private ExecutorService threadPool;
    private volatile boolean running;

    public RPSServer() {
        try {
            serverSocket = new ServerSocket(PORT);
            // 创建固定大小的线程池
            threadPool = Executors.newFixedThreadPool(POOL_SIZE);
            running = true;
            System.out.println("RPS服务器启动，端口: " + PORT);
            System.out.println("线程池大小: " + POOL_SIZE);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    /**
     * 启动服务器 - 接受客户端连接并提交到线程池
     */
    public void start() {
        try {
            while (running) {
                // 接受客户端连接
                Socket clientSocket = serverSocket.accept();
                System.out.println("客户端连接: " + clientSocket.getInetAddress()
                        + ":" + clientSocket.getPort());

                // 创建任务并提交到线程池（线程池满则排队）
                ClientTask task = new ClientTask(clientSocket);
                threadPool.execute(task);
            }
        } catch (IOException e) {
            if (running) {
                e.printStackTrace();
            }
        } finally {
            shutdown();
        }
    }

    /**
     * 关闭服务器
     */
    public void shutdown() {
        running = false;
        if (threadPool != null && !threadPool.isShutdown()) {
            threadPool.shutdown();
            try {
                if (!threadPool.awaitTermination(5, TimeUnit.SECONDS)) {
                    threadPool.shutdownNow();
                }
            } catch (InterruptedException e) {
                threadPool.shutdownNow();
            }
        }
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
        System.out.println("服务器已关闭");
    }

    /**
     * 客户端任务类 - 在ThreadPool中执行
     * 处理客户端的游戏请求，计算游戏结果并返回
     */
    private static class ClientTask implements Runnable {
        private Socket clientSocket;

        public ClientTask(Socket socket) {
            this.clientSocket = socket;
        }

        @Override
        public void run() {
            String clientAddr = clientSocket.getInetAddress().toString();
            System.out.println(Thread.currentThread().getName() + " 开始处理客户端 " + clientAddr);

            try (
                    DataInputStream in = new DataInputStream(clientSocket.getInputStream());
                    DataOutputStream out = new DataOutputStream(clientSocket.getOutputStream())
            ) {
                // 读取客户端选择
                int clientChoice = in.readInt();

                if (!GameProtocol.isValidChoice(clientChoice)) {
                    out.writeInt(GameProtocol.MSG_TYPE_ERROR);
                    out.writeUTF("无效的选择");
                    return;
                }

                // 服务器随机选择
                int serverChoice = GameLogic.getServerChoice();

                // 计算游戏结果
                int result = GameLogic.calculateResult(clientChoice, serverChoice);

                // 发送结果类型
                out.writeInt(GameProtocol.MSG_TYPE_RESULT);
                // 发送服务器选择
                out.writeInt(serverChoice);
                // 发送游戏结果
                out.writeInt(result);
                // 发送结果描述
                String description = GameLogic.getResultDescription(clientChoice, serverChoice, result);
                out.writeUTF(description);
                out.flush();

                System.out.println(Thread.currentThread().getName() + " 处理完成: " + description);

            } catch (IOException e) {
                System.out.println(Thread.currentThread().getName() + " 处理客户端 " + clientAddr + " 异常: " + e.getMessage());
            } finally {
                try {
                    clientSocket.close();
                } catch (IOException e) {
                    e.printStackTrace();
                }
            }
        }
    }

    public static void main(String[] args) {
        RPSServer server = new RPSServer();

        // 添加关闭钩子
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("\n正在关闭服务器...");
            server.shutdown();
        }));

        server.start();
    }
}
