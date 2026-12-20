import util.*;
import java.util.*;

/**
 * 房间/在线用户列表「推送（广播）」行为回归测试。
 *
 * 背景：曾出现"某用户建房/删房，其他在线用户收不到更新；新用户拿不到已有房间"的问题。
 * 修复：服务端在创建/删除房间后，把最新房间列表广播给除触发者外的在线用户
 * （触发者已收 ROOM_OK，GUI 据此自行 requestRoomList 刷新）。
 *
 * 验证：
 * 1. 用户登录后，其他在线用户收到含他的在线用户列表（USERLIST 广播）
 * 2. 用户建房时，其他在线用户收到含新房间的 ROOM_LIST 推送
 * 3. 用户删房时，其他在线用户收到更新后的 ROOM_LIST 推送
 * 4. 用户可主动请求房间列表并得到响应
 */
public class RoomBroadcastTest {

    static int passed = 0, failed = 0;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("[PASS] " + name); }
        else { failed++; System.out.println("[FAIL] " + name); }
    }

    /** 记录某客户端收到的 USERLIST / ROOM_LIST */
    static class Rec {
        final List<String> userLists = Collections.synchronizedList(new ArrayList<>());
        final List<String> roomLists = Collections.synchronizedList(new ArrayList<>());
        final ChatClient.MessageListener listener = new ChatClient.MessageListener() {
            public void onMessage(ChatMessage m) {}
            public void onUserList(List<String> users) { userLists.add(String.join(",", users)); }
            public void onControl(ChatMessage m) {
                if (m.getCommand() == ChatMessage.Command.ROOM_LIST) roomLists.add(m.getContent());
            }
        };
        boolean sawUser(String u) { return userLists.stream().anyMatch(s -> s.contains(u)); }
        boolean sawRoom(String r) { return roomLists.stream().anyMatch(s -> s.contains(r)); }
        void clearRooms() { roomLists.clear(); }
    }

    public static void main(String[] args) throws Exception {
        int port = 19967;
        ChatServer server = new ChatServer(port);
        Thread st = new Thread(server::start);
        st.setDaemon(true);
        st.start();
        server.awaitStarted(5000);

        Rec aliceRec = new Rec();
        ChatClient alice = new ChatClient("localhost", port, "alice");
        alice.setMessageListener(aliceRec.listener);
        alice.start("pwd");
        Thread.sleep(400);

        Rec bobRec = new Rec();
        ChatClient bob = new ChatClient("localhost", port, "bob");
        bob.setMessageListener(bobRec.listener);
        bob.start("pwd");
        Thread.sleep(700);

        // 1. Bob 登录后，Alice 收到含 bob 的在线用户列表
        check("[1] Bob登录 -> Alice收到含bob的在线列表", aliceRec.sawUser("bob"));

        // 2. Bob 在线时 Alice 建房 -> Bob 被推送含新房间的列表
        bobRec.clearRooms();
        alice.createRoom("general");
        Thread.sleep(700);
        check("[2] Alice建房 -> Bob收到含general的ROOM_LIST推送", bobRec.sawRoom("general"));

        // 3. Bob 在线时 Alice 删房 -> Bob 收到推送（此时已无房间，列表为空）
        bobRec.clearRooms();
        alice.deleteRoom("general");
        Thread.sleep(700);
        check("[3] Alice删房 -> Bob收到删房后的ROOM_LIST推送", !bobRec.roomLists.isEmpty());

        // 4. Bob 主动请求房间列表 -> 得到响应
        bobRec.clearRooms();
        bob.requestRoomList();
        Thread.sleep(700);
        check("[4] Bob主动请求 -> 收到房间列表响应", !bobRec.roomLists.isEmpty());

        alice.stop();
        bob.stop();
        server.stop();
        System.out.println("通过: " + passed + "  失败: " + failed);
        System.exit(failed == 0 ? 0 : 1);
    }
}
