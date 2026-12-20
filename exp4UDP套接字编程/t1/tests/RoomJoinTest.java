import util.*;
import java.util.*;

/** 聊天室加入语义回归测试：重点覆盖"同一房间反复加入"应被拒绝 */
public class RoomJoinTest {
    static int passed = 0, failed = 0;
    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("[PASS] " + name); }
        else { failed++; System.out.println("[FAIL] " + name); }
    }

    static class Rec {
        final List<ChatMessage> controls = Collections.synchronizedList(new ArrayList<>());
        final ChatClient.MessageListener listener = new ChatClient.MessageListener() {
            public void onMessage(ChatMessage m) {}
            public void onControl(ChatMessage m) { controls.add(m); }
        };
        ChatMessage lastRoomResult() {
            ChatMessage last = null;
            for (ChatMessage m : controls) {
                if (m.getCommand() == ChatMessage.Command.ROOM_OK || m.getCommand() == ChatMessage.Command.ROOM_FAIL) last = m;
            }
            return last;
        }
    }

    public static void main(String[] args) throws Exception {
        int port = 19970;
        ChatServer server = new ChatServer(port);
        Thread st = new Thread(server::start); st.setDaemon(true); st.start();
        server.awaitStarted(5000);

        Rec ar = new Rec();
        ChatClient alice = new ChatClient("localhost", port, "alice");
        alice.setMessageListener(ar.listener);
        alice.start("pwd");

        Rec br = new Rec();
        ChatClient bob = new ChatClient("localhost", port, "bob");
        bob.setMessageListener(br.listener);
        bob.start("pwd");
        Thread.sleep(400);

        alice.createRoom("general");   // alice 自动成为房主/成员
        Thread.sleep(400);

        br.controls.clear();
        bob.joinRoom("general");       // 第一次加入
        Thread.sleep(500);
        ChatMessage j1 = br.lastRoomResult();
        check("[加入] 首次加入成功 ROOM_OK", j1 != null && j1.getCommand() == ChatMessage.Command.ROOM_OK);

        br.controls.clear();
        bob.joinRoom("general");       // 第二次加入（已是成员）
        Thread.sleep(500);
        ChatMessage j2 = br.lastRoomResult();
        boolean dupRejected = j2 != null && j2.getCommand() == ChatMessage.Command.ROOM_FAIL
                && j2.getContent() != null && j2.getContent().contains("已经在聊天室");
        check("[反复加入] 同房间第二次加入被拒绝并提示'已经在聊天室'", dupRejected);

        ar.controls.clear();
        alice.joinRoom("general");     // 房主重复加入自己的房间
        Thread.sleep(500);
        ChatMessage j3 = ar.lastRoomResult();
        check("[反复加入] 房主重复加入自己的房间也被拒绝", j3 != null && j3.getCommand() == ChatMessage.Command.ROOM_FAIL);

        alice.stop(); bob.stop(); server.stop();
        System.out.println("通过: " + passed + "  失败: " + failed);
        System.exit(failed == 0 ? 0 : 1);
    }
}
