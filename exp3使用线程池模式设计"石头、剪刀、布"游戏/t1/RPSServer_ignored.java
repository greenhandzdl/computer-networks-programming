import java.io.*;
import java.net.*;
import java.util.concurrent.*;


public class RPSServer_ignored {
    private static final int PORT = 9999;
    private static final int POOL_SIZE = 10; // 线程池大小

    private ServerSocket serverSocket;
    private ExecutorService threadPool;
    private volatile boolean running;

    public RPSServer_ignored() {
        try {
            serverSocket = new ServerSocket(PORT);
            threadPool = Executors.newFixedThreadPool(POOL_SIZE);
            running = true;
            System.out.println("RPS服务器启动，端口: " + PORT);
            System.out.println("线程池大小: " + POOL_SIZE);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }


    public void start() {
        try {
            while (running) {
                Socket clientSocket = serverSocket.accept();
                System.out.println("客户端连接: " + clientSocket.getInetAddress()
                        + ":" + clientSocket.getPort());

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
        RPSServer_ignored server = new RPSServer_ignored();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("\n正在关闭服务器...");
            server.shutdown();
        }));

        server.start();
    }
}
