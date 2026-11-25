import java.net.*;
import java.io.*;

/**
 * 实验一：TCP协议Socket编程（ECHO通信模型）
 * 客户端源程序 - 连接到远程服务器，接收服务器返回的数字并加1后发回
 */
public class SocketClient {
    Socket s = null;
    DataInputStream inStream = null;
    DataOutputStream outStream = null;

    public SocketClient() {
        try {
            init();
            waitData();
        } catch (Exception e) {
            System.out.println(e.toString());
        }
    }

    void init() throws Exception {
        // 连接到指定IP和端口的服务器
        s = new Socket(InetAddress.getLocalHost(), 7777);
        inStream = new DataInputStream(s.getInputStream());
        outStream = new DataOutputStream(s.getOutputStream());
        outStream.writeUTF("1");
        s.setSoTimeout(3000); // 设置3秒超时
    }

    void waitData() {
        while (true) {
            try {
                String str = inStream.readUTF();
                System.out.println("Client accept:" + str);
                // 将接收到的数字加1后发回服务器
                str = Integer.toString(Integer.parseInt(str) + 1);
                outStream.writeUTF(str);
            } catch (Exception e) {
                System.out.println(e.toString());
                break;
            }
        }
    }

    public static void main(String[] args) {
        new SocketClient();
    }
}
