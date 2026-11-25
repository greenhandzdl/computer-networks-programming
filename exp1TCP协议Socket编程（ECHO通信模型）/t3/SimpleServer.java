import java.io.*;
import java.net.*;

/**
 * 实验一：TCP协议Socket编程（ECHO通信模型）
 * 第3题：使用socket编写服务器端程序 (虚拟线程版)
 * 在端口8888监听，如果接到客户端发来的"hello"请求时回应一个"hello"
 * 对客户端的其他请求不响应
 */
public class SimpleServer {
    public static void main(String[] args) {
        // try-with-resources 确保 ServerSocket 在程序结束或异常时正确关闭
        try (ServerSocket serverSocket = new ServerSocket(8888)) {
            System.out.println("服务器启动，监听端口8888... (使用虚拟线程)");

            while (true) {
                // accept() 会阻塞等待客户端连接，这不会阻塞虚拟线程的调度器
                Socket socket = serverSocket.accept();
                System.out.println("客户端连接: " + socket.getInetAddress());

                // 【核心改动】：使用虚拟线程处理客户端请求，替代 new Thread().start()
                new Thread(() -> handleClient(socket));
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private static void handleClient(Socket socket) {
        // 【优化】：Java 9+ 允许在 try-with-resources 中直接管理已存在的 AutoCloseable 变量 (如 socket)
        // 这样就不需要再写繁琐的 finally { socket.close(); } 块了
        try (socket;
             BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
             PrintWriter out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream()), true)) {
            
            String request = in.readLine();
            
            if (request != null && request.equals("hello")) {
                out.println("hello");
                System.out.println("收到hello请求，已响应hello");
            } else {
                System.out.println("收到非hello请求: " + request + "，不响应");
            }
        } catch (IOException e) {
            // 客户端异常断开时可能会抛出异常，生产环境中可降级为日志记录
            System.err.println("处理客户端请求时发生IO异常: " + e.getMessage());
        }
        // 离开 try 块时，out, in, socket 会按照声明的逆序自动、安全地关闭
    }
}