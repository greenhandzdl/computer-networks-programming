import util.*;
import java.io.*;
import java.net.*;

/**
 * 实验四：UDP 套接字编程
 * 客户端并发测试工具 - 模拟多个用户同时登录、群聊、私聊
 *
 * 用法: java ChatStressTest [服务器地址] [端口] [用户数]
 */
public class ChatStressTest {

    public static void main(String[] args) throws Exception {
        String host = args.length > 0 ? args[0] : "localhost";
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 9877;
        int userCount = args.length > 2 ? Integer.parseInt(args[2]) : 3;

        System.out.println("启动 " + userCount + " 个并发用户...");
        Thread[] users = new Thread[userCount];

        for (int i = 0; i < userCount; i++) {
            final int uid = i;
            users[i] = new Thread(() -> {
                try {
                    DatagramSocket sock = new DatagramSocket();
                    String uname = "testuser" + uid;

                    // 登录
                    send(sock, host, port, new ChatMessage(ChatMessage.Command.LOGIN, uname, null, "pwd" + uid));
                    ChatMessage resp = receive(sock);
                    System.out.println("[" + uname + "] 登录: " + (resp == null ? "无响应" : resp.getContent()));

                    // 等待其他用户登录
                    Thread.sleep(500);

                    // 群聊
                    send(sock, host, port, new ChatMessage(ChatMessage.Command.PUBLIC, uname, "ALL",
                            "你好，这是 " + uname + " 的群聊消息"));
                    receive(sock);

                    // 私聊给下一个用户
                    String target = "testuser" + ((uid + 1) % userCount);
                    send(sock, host, port, new ChatMessage(ChatMessage.Command.PRIVATE, uname, target,
                            "这是 " + uname + " 发给 " + target + " 的私聊"));
                    ChatMessage pm = receive(sock);
                    System.out.println("[" + uname + "] 私聊响应: " + (pm == null ? "无" : pm.getContent()));

                    // 查询用户列表
                    send(sock, host, port, new ChatMessage(ChatMessage.Command.USERLIST, uname, null, null));
                    ChatMessage ul = receive(sock);
                    System.out.println("[" + uname + "] " + (ul == null ? "无" : ul.getContent()));

                    // 注销
                    send(sock, host, port, new ChatMessage(ChatMessage.Command.LOGOUT, uname, null, null));
                    sock.close();
                } catch (Exception e) {
                    System.out.println("用户" + uid + " 异常: " + e.getMessage());
                }
            });
            users[i].start();
        }

        for (Thread t : users) {
            t.join();
        }
        System.out.println("所有用户操作完成");
    }

    private static void send(DatagramSocket sock, String host, int port, ChatMessage msg) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ObjectOutputStream oos = new ObjectOutputStream(bos);
        oos.writeObject(msg);
        oos.flush();
        byte[] data = bos.toByteArray();
        sock.send(new DatagramPacket(data, data.length, InetAddress.getByName(host), port));
    }

    private static ChatMessage receive(DatagramSocket sock) throws IOException, ClassNotFoundException {
        byte[] buf = new byte[8192];
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        sock.setSoTimeout(2000);
        try {
            sock.receive(p);
            ObjectInputStream ois = new ObjectInputStream(
                    new ByteArrayInputStream(p.getData(), 0, p.getLength()));
            return (ChatMessage) ois.readObject();
        } catch (SocketTimeoutException e) {
            return null;
        }
    }
}
