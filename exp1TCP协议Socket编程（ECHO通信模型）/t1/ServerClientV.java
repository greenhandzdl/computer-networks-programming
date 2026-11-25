import java.io.*;
import java.net.*;

/**
 * 实验一：TCP协议Socket编程（ECHO通信模型）- 虚拟线程终极修复版
 */
public class ServerClientV {
    public static void main(String[] args) {
        int port = 7777;
        
        // 使用 try-with-resources 确保 ServerSocket 最终能被关闭
        try (ServerSocket serverSocket = new ServerSocket(port)) {
            System.out.println("服务器启动，监听端口 " + port + "... (使用虚拟线程)");

            // 【修复点 1】：必须用 while(true) 循环，持续接受新连接！
            while (true) {
                // 阻塞等待，直到有新客户端连入
                Socket socket = serverSocket.accept();
                System.out.println("新客户端连接: " + socket.getInetAddress());

                // 【修复点 2】：为每个新连接启动一个【虚拟线程】去处理
                // 虚拟线程极其轻量，不会阻塞底层操作系统线程，完美解决高并发问题
                new Thread(() -> handleClient(socket));
            }
        } catch (IOException e) {
            System.err.println("服务器启动失败: " + e.getMessage());
            System.err.println("提示：请检查 " + port + " 端口是否被占用 (macOS可用: lsof -i :" + port + ")");
        }
    }

    // 处理单个客户端的具体逻辑（运行在独立的虚拟线程中）
    private static void handleClient(Socket socket) {
        // 使用 try-with-resources 确保当前客户端断开时，流和 Socket 被安全关闭
        try (
            DataInputStream inStream = new DataInputStream(socket.getInputStream());
            DataOutputStream outStream = new DataOutputStream(socket.getOutputStream())
        ) {
            // 每个客户端自己的循环，互不影响
            while (true) {
                String str = inStream.readUTF();
                System.out.println("The server receive String: " + str);
                
                // ECHO 原样返回
                outStream.writeUTF(str);
                outStream.flush();
            }
        } catch (EOFException e) {
            // 客户端正常关闭连接时会抛出此异常，属于正常现象
            System.out.println("客户端正常断开连接。");
        } catch (IOException e) {
            System.err.println("与客户端通信异常: " + e.getMessage());
        } finally {
            // 兜底确保 Socket 关闭
            try { socket.close(); } catch (IOException e) { e.printStackTrace(); }
        }
    }
}