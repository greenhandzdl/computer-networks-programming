import util.*;
import java.util.*;

/** 心跳保活 + 服务端超时清理僵尸用户的集成测试（用短超时服务器，秒级完成，无需 -D 参数） */
public class HeartbeatTimeoutTest {
    static int passed = 0, failed = 0;
    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("[PASS] " + name); }
        else { failed++; System.out.println("[FAIL] " + name); }
    }

    static class Rec {
        final List<String> userLists = Collections.synchronizedList(new ArrayList<>());
        final ChatClient.MessageListener listener = new ChatClient.MessageListener() {
            public void onMessage(ChatMessage m) {}
            public void onUserList(List<String> users) { userLists.add(String.join(",", users)); }
        };
        String latest() { return userLists.isEmpty() ? "" : userLists.get(userLists.size()-1); }
    }

    public static void main(String[] args) throws Exception {
        int port = 19971;
        ChatServer server = new ChatServer(port, 2500, 500);   // 超时2.5s、清理间隔0.5s
        Thread st = new Thread(server::start); st.setDaemon(true); st.start();
        server.awaitStarted(5000);

        Rec ar = new Rec();
        ChatClient alice = new ChatClient("localhost", port, "alice");
        alice.setMessageListener(ar.listener);
        alice.setHeartbeatIntervalMs(1000);   // 活跃：心跳1s < 超时2.5s
        alice.start("pwd");

        Rec br = new Rec();
        ChatClient bob = new ChatClient("localhost", port, "bob");
        bob.setMessageListener(br.listener);
        // bob 默认心跳10s > 超时2.5s -> 应被超时清理
        bob.start("pwd");

        Thread.sleep(1200);
        check("[心跳] 双方上线后 Alice 列表含 Bob", ar.userLists.stream().anyMatch(s -> s.contains("bob")));

        Thread.sleep(2600);   // 等 bob 被超时清理

        ar.userLists.clear();
        alice.requestUserList();
        Thread.sleep(800);
        String latest = ar.latest();
        check("[超时] Bob 被清理后 Alice 列表不再含 Bob | latest=" + latest, !latest.contains("bob"));
        check("[心跳] Alice 靠心跳仍在线 | latest=" + latest, latest.contains("alice"));

        alice.stop(); bob.stop(); server.stop();
        System.out.println("通过: " + passed + "  失败: " + failed);
        System.exit(failed == 0 ? 0 : 1);
    }
}
