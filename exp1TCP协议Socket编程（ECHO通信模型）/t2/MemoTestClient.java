import java.io.*;
import java.net.*;

/**
 * 实验一：TCP协议Socket编程（ECHO通信模型）
 * 第2题配套测试客户端 - 验证多客户端并发写入 Memo.txt 不会出错
 * 用法: java MemoTestClient [消息条数] [线程数]
 */
public class MemoTestClient {
    public static void main(String[] args) throws Exception {
        int messages = args.length > 0 ? Integer.parseInt(args[0]) : 5;
        int threads = args.length > 1 ? Integer.parseInt(args[1]) : 3;
        final String host = "localhost";
        final int port = 1999;

        Thread[] ts = new Thread[threads];
        for (int t = 0; t < threads; t++) {
            final int tid = t;
            ts[t] = new Thread(() -> {
                for (int i = 0; i < messages; i++) {
                    try (Socket s = new Socket(host, port);
                         PrintWriter pw = new PrintWriter(
                                 new OutputStreamWriter(s.getOutputStream()), true);
                         BufferedReader br = new BufferedReader(
                                 new InputStreamReader(s.getInputStream()))) {
                        String req;
                        if (i == 0) {
                            req = "plain";              // 第一句固定测试 plain 分支
                        } else {
                            req = "thread-" + tid + "-msg-" + i;
                        }
                        pw.println(req);
                        System.out.println("[" + tid + "] 发送: " + req + " -> 响应: " + br.readLine());
                    } catch (IOException e) {
                        System.out.println("[" + tid + "] 异常: " + e.getMessage());
                    }
                }
            });
            ts[t].start();
        }
        for (Thread t : ts) {
            t.join();
        }
        System.out.println("全部完成");
    }
}
