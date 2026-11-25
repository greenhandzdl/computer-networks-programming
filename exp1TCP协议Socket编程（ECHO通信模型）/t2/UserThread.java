import java.io.*;
import java.net.*;

/**
 * 实验一：TCP协议Socket编程（ECHO通信模型）
 * 用户线程类 - 处理每个客户端的请求
 */
public class UserThread extends Thread {
    Socket s;
    MemoController memo;

    public UserThread(Socket s, MemoController memo) {
        this.s = s;
        this.memo = memo;
    }

    public void run() {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream()));
            PrintWriter pw = new PrintWriter(new OutputStreamWriter(s.getOutputStream()), true)) {
            String req = br.readLine();
            if (req == null) {
                System.out.println("客户端已断开连接");
                return;
            }
            if (req.equals("plain")) {
                pw.println("hello");
            } else {
                memo.append(req);
                pw.println("OK");
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
