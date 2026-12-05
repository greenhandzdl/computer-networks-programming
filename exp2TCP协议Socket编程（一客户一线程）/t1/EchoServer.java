import java.io.*;
import java.net.*;

/**
 * 实验二：TCP协议Socket编程（一客户一线程）
 * Echo服务器 - 一客户一线程模型
 * 每个客户端连接由一个独立的线程处理
 */
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

public class EchoServer {
    private static final int PORT = 8888;

    // 创建一个为每个任务分配一个新虚拟线程的 ExecutorService
    private static final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public static void main(String[] args) {
        try (ServerSocket serverSocket = new ServerSocket(PORT)) {
            System.out.println("Echo服务器启动，监听端口 " + PORT);

            while (true) {
                Socket clientSocket = serverSocket.accept();
                // 提交给虚拟线程池执行
                executor.submit(new ClientHandler(clientSocket));
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}

/**
 * 客户端处理线程 - 每个连接对应一个线程
 */
class ClientHandler extends Thread {
    private final Socket clientSocket;

    public ClientHandler(Socket socket) {
        this.clientSocket = socket;
    }

    @Override
    public void run() {
        try (
                DataInputStream in = new DataInputStream(clientSocket.getInputStream());
                DataOutputStream out = new DataOutputStream(clientSocket.getOutputStream())
        ) {
            System.out.println("线程 " + Thread.currentThread().getName() + " 开始处理客户端");

            while (true) {
                try {
                    // 读取客户端发送的消息
                    String message = in.readUTF();
                    System.out.println("线程 " + Thread.currentThread().getName()
                            + " 收到消息: " + message);

                    // ECHO：将消息原样返回
                    out.writeUTF(message);
                    out.flush();
                } catch (EOFException e) {
                    // 客户端断开连接
                    System.out.println("线程 " + Thread.currentThread().getName()
                            + " 客户端断开连接");
                    break;
                }
            }
        } catch (IOException e) {
            System.out.println("线程 " + Thread.currentThread().getName()
                    + " 发生异常: " + e.getMessage());
        } finally {
            try {
                clientSocket.close();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }
}
