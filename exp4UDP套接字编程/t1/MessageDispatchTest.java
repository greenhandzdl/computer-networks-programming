import util.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

public class MessageDispatchTest {
    static int passed = 0, failed = 0;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("[PASS] " + name); }
        else { failed++; System.out.println("[FAIL] " + name); }
    }

    static boolean waitFor(BooleanSupplier cond, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (cond.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return cond.getAsBoolean();
    }

    public static void main(String[] args) throws Exception {
        int port = 19944;
        ChatServer server = new ChatServer(port);
        Thread st = new Thread(server::start);
        st.setDaemon(true);
        st.start();
        server.awaitStarted(5000);

        List<ChatMessage> aMsgs = Collections.synchronizedList(new ArrayList<>());
        List<String> aUsers = Collections.synchronizedList(new ArrayList<>());
        List<ChatMessage> aCtrl = Collections.synchronizedList(new ArrayList<>());
        ChatClient alice = new ChatClient("localhost", port, "guiAlice");
        alice.setMessageListener(new ChatClient.MessageListener() {
            public void onMessage(ChatMessage m) { aMsgs.add(m); }
            public void onUserList(List<String> u) { aUsers.add(String.join(",", u)); }
            public void onControl(ChatMessage m) { aCtrl.add(m); }
        });
        check("Alice 登录成功", alice.start("pwd"));

        List<ChatMessage> bMsgs = Collections.synchronizedList(new ArrayList<>());
        List<ChatMessage> bCtrl = Collections.synchronizedList(new ArrayList<>());
        ChatClient bob = new ChatClient("localhost", port, "guiBob");
        bob.setMessageListener(new ChatClient.MessageListener() {
            public void onMessage(ChatMessage m) { bMsgs.add(m); }
            public void onControl(ChatMessage m) { bCtrl.add(m); }
        });
        check("Bob 登录成功", bob.start("pwd"));

        check("Alice 经 onUserList 收到含两人的在线列表",
                waitFor(() -> aUsers.stream().anyMatch(s -> s.contains("guiAlice") && s.contains("guiBob")), 4000));

        alice.sendPublic("大家好");
        check("Bob 经 onMessage 收到群聊(PUBLIC)",
                waitFor(() -> bMsgs.stream().anyMatch(m ->
                        m.getCommand() == ChatMessage.Command.PUBLIC && "大家好".equals(m.getContent())), 4000));

        alice.sendPrivate("guiBob", "私聊你");
        check("Bob 经 onMessage 收到私聊(PRIVATE)",
                waitFor(() -> bMsgs.stream().anyMatch(m ->
                        m.getCommand() == ChatMessage.Command.PRIVATE && "guiAlice".equals(m.getSender())), 4000));

        alice.createRoom("测试房间");
        check("Alice 经 onControl 收到建房结果(ROOM_OK)",
                waitFor(() -> aCtrl.stream().anyMatch(m -> m.getCommand() == ChatMessage.Command.ROOM_OK), 4000));

        bob.joinRoom("测试房间");
        boolean bobJoined = waitFor(() -> bCtrl.stream().anyMatch(m -> m.getCommand() == ChatMessage.Command.ROOM_OK), 4000);
        check("Bob 加入房间成功(onControl ROOM_OK)", bobJoined);
        alice.sendRoom("测试房间", "房间消息");
        check("Bob 经 onMessage 收到聊天室消息(ROOM_MSG)",
                waitFor(() -> bMsgs.stream().anyMatch(m ->
                        m.getCommand() == ChatMessage.Command.ROOM_MSG && "房间消息".equals(m.getContent())), 4000));

        aCtrl.clear();
        alice.requestRoomList();
        check("Alice 经 onControl 收到 ROOM_LIST 且为逗号分隔含房间名",
                waitFor(() -> aCtrl.stream().anyMatch(m ->
                        m.getCommand() == ChatMessage.Command.ROOM_LIST && m.getContent().contains("测试房间")), 4000));

        aCtrl.clear();
        alice.requestHistory("room:测试房间");
        check("Alice 经 onControl 收到历史查询结果(HISTORY)",
                waitFor(() -> aCtrl.stream().anyMatch(m -> m.getCommand() == ChatMessage.Command.HISTORY), 4000));

        alice.stop();
        bob.stop();
        server.stop();

        System.out.println("通过: " + passed + "  失败: " + failed);
        System.exit(failed == 0 ? 0 : 1);
    }
}
