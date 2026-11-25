import java.io.*;
import java.net.*;

/**
 * 实验一：TCP协议Socket编程（ECHO通信模型）
 * 第2题：多客户端服务器
 * 能够同时服务多个客户，客户的请求是一句话（一个String）。
 * 如果请求内容是"plain"，服务器仅将"hello"返回给用户。
 * 否则将用户的话追加到Memo.txt中，并向用户返回"OK"。
 */
public class Server {
    public static void main(String args[]) {
        
        try(MemoController memoController = new MemoController()){
            ServerSocket ss = new ServerSocket(1999);
            while (true) {
                Socket s = ss.accept();
                try {
                    UserThread t = new UserThread(s, memoController);
                    t.start();
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
