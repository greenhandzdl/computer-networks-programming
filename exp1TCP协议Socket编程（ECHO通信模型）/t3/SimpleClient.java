import java.io.*;
import java.net.*;

/**
 * 实验一：TCP协议Socket编程（ECHO通信模型）
 * 第3题配套客户端 - 连接 SimpleServer 测试
 * 发送 hello 应收到 hello；发送其他内容服务器不响应
 */
public class SimpleClient {
    public static void main(String[] args) {
        String host = args.length > 0 ? args[0] : "localhost";
        int port = 8888;

        try (
                Socket socket = new Socket(host, port);
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream()));
                PrintWriter out = new PrintWriter(
                        new OutputStreamWriter(socket.getOutputStream()), true);
            ) {
            // 发送hello请求
            out.println("hello");
            String response = in.readLine();
            System.out.println("服务器响应: " + response);

        } catch (IOException e) {
            e.printStackTrace();
        }

        try (
                Socket socket = new Socket(host, port);
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream()));
                PrintWriter out = new PrintWriter(
                        new OutputStreamWriter(socket.getOutputStream()), true);
            ) {
            // 发送非hello请求
            out.println("world");
            socket.setSoTimeout(2000);

            try {
                String response = in.readLine();
                System.out.println("服务器响应: " + response);
            } catch (SocketTimeoutException e) {
                System.out.println("服务器对非hello请求无响应（符合预期）");
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}
