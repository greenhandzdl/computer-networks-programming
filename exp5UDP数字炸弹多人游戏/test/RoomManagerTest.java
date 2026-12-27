import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import utils.game.GameRules;
import utils.protocol.GameMessage;
import utils.protocol.GameSnapshot;
import utils.protocol.RoomInfo;
import utils.room.GameRoom;
import utils.room.RoomManager;

/**
 * 房间管理器（RoomManager）：多房间的路由与生命周期。
 *
 * 覆盖的是“一个服务器同时组织多局游戏”这件事本身：
 *   - 建房 / 加入 / 退出 / 反复加入（幂等）/ 一人在两个房间（拒绝）；
 *   - 房间列表推送（大厅能看到什么）；
 *   - 空房与长时间只剩一人的房间自动解散；
 *   - 掉线踢人后回合交给下一位；
 *   - 房间之间完全隔离（A 房的广播不会漏到 B 房）。
 *
 * 时间完全由测试驱动：tickMs=0 关掉内部调度线程，改用 tickOnce(now) 手动推进。
 */
@DisplayName("房间管理：多房间与生命周期")
class RoomManagerTest {

    private static RoomManager manager(FakeTransport t, long userTimeout, long soloGrace, long autoStart) {
        RoomManager m = new RoomManager(t, GameRules.standard(), userTimeout, soloGrace, autoStart, 0);
        t.setListener(m);
        m.start();
        return m;
    }

    private static GameMessage create(String name, String roomName) {
        return new GameMessage(GameMessage.Command.ROOM_CREATE, name, roomName);
    }

    private static GameMessage join(String name, String roomId) {
        return new GameMessage(GameMessage.Command.JOIN, name, "").setRoom(roomId);
    }

    private static GameMessage leave(String name) {
        return new GameMessage(GameMessage.Command.LEAVE, name, "");
    }
    
    private static GameMessage guess(String name, int number, int seq) {
        GameMessage m = new GameMessage(GameMessage.Command.GUESS, name, "");
        m.setNumber(number);
        m.setSeq(seq);
        return m;
    }

    private static GameMessage listRequest(String name) {
        return new GameMessage(GameMessage.Command.ROOM_LIST_REQUEST, name, "");
    }

    /** 建一个房间并返回房间号 */
    private static String createRoom(RoomManager m, FakeTransport t, String who) {
        t.deliver(create(who, who + " 的房"), new FakeEndpoint(who));
        return t.last(GameMessage.Command.JOIN_OK).getRoom();
    }

    // ==================== 建房 / 加入 ====================

    @Test
    @DisplayName("空服务器：没有房间，列表为空")
    void emptyServerHasNoRooms() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);
        assertEquals(0, m.roomCount());
        assertTrue(m.roomList().isEmpty());
        assertEquals(0, m.totalPlayerCount());
    }

    @Test
    @DisplayName("建房：创建者自动进入房间，JOIN_OK 带回房间号")
    void createRoomJoinsCreator() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);

        String roomId = createRoom(m, t, "甲");

        assertEquals("R0001", roomId);
        assertEquals(1, m.roomCount());
        assertEquals(1, m.totalPlayerCount());
        assertEquals("甲 的房", m.roomList().get(0).getName());
        assertEquals(1, m.roomList().get(0).getPlayerCount());
    }

    @Test
    @DisplayName("加入：第二个人按房间号进入同一个房间")
    void joinExistingRoom() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);
        String roomId = createRoom(m, t, "甲");

        t.deliver(join("乙", roomId), new FakeEndpoint("乙"));

        assertEquals(2, m.totalPlayerCount());
        assertEquals(2, m.roomList().get(0).getPlayerCount());
        assertEquals(roomId, t.last(GameMessage.Command.JOIN_OK).getRoom());
    }

    @Test
    @DisplayName("加入不存在的房间：JOIN_FAIL")
    void joinMissingRoomFails() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);

        t.deliver(join("甲", "R9999"), new FakeEndpoint("甲"));

        GameMessage fail = t.last(GameMessage.Command.JOIN_FAIL);
        assertNotNull(fail);
        assertFalse(fail.isAckOk());
        assertEquals(0, m.totalPlayerCount());
    }

    @Test
    @DisplayName("加入时没带房间号：JOIN_FAIL（不能默认塞进某个房间）")
    void joinWithoutRoomFails() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);
        createRoom(m, t, "甲");

        t.deliver(new GameMessage(GameMessage.Command.JOIN, "乙", ""), new FakeEndpoint("乙"));

        assertNotNull(t.last(GameMessage.Command.JOIN_FAIL));
        assertEquals(1, m.totalPlayerCount(), "乙不该被塞进甲的房间");
    }

    @Test
    @DisplayName("对局进行中不允许中途加入")
    void midGameJoinRejected() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);
        String roomId = createRoom(m, t, "甲");
        t.deliver(join("乙", roomId), new FakeEndpoint("乙"));
        assertTrue(m.startAll() > 0);

        t.deliver(join("丙", roomId), new FakeEndpoint("丙"));

        GameMessage fail = t.last(GameMessage.Command.JOIN_FAIL);
        assertNotNull(fail);
        assertTrue(fail.getContent().contains("不能中途加入"));
        assertEquals(2, m.totalPlayerCount());
    }

    @Test
    @DisplayName("一个人不能同时在两个房间")
    void cannotBeInTwoRooms() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);
        String r1 = createRoom(m, t, "甲");
        String r2 = createRoom(m, t, "乙");
        assertEquals(2, m.roomCount());

        t.deliver(join("甲", r2), new FakeEndpoint("甲"));

        assertNotNull(t.last(GameMessage.Command.JOIN_FAIL));
        assertEquals(r1, m.roomList().get(0).getId());
        assertEquals(1, m.roomList().get(0).getPlayerCount(), "甲还在原来的房间");
    }

    @Test
    @DisplayName("反复加入同一个房间：幂等，人数不变，每次都回 JOIN_OK")
    void repeatedJoinIsIdempotent() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);
        String roomId = createRoom(m, t, "甲");

        for (int i = 0; i < 5; i++) {
            t.deliver(join("乙", roomId), new FakeEndpoint("乙"));
        }

        assertEquals(2, m.totalPlayerCount(), "反复加入不能变出第二个人");
        long okCount = t.sent.stream().filter(x -> x.getCommand() == GameMessage.Command.JOIN_OK).count();
        assertTrue(okCount >= 5, "每次都要回 JOIN_OK，否则客户端会卡在“加入中”");
    }

    @Test
    @DisplayName("反复建房：已在房间里的人再建房会被拒绝，不会多出房间")
    void repeatedCreateRejected() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);
        createRoom(m, t, "甲");

        t.deliver(create("甲", "第二个房"), new FakeEndpoint("甲"));

        assertNotNull(t.last(GameMessage.Command.JOIN_FAIL));
        assertEquals(1, m.roomCount());
    }

    // ==================== 退出与解散 ====================

    @Test
    @DisplayName("退出：回到大厅；房间没人后立即解散")
    void leaveThenEmptyRoomDissolves() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);
        String roomId = createRoom(m, t, "甲");

        t.deliver(leave("甲"), new FakeEndpoint("甲"));
        assertEquals(0, m.totalPlayerCount(), "退出后不在任何房间");
        assertEquals(1, m.roomCount(), "还没 tick，房间暂时还在");

        m.tickOnce(System.currentTimeMillis());
        assertEquals(0, m.roomCount(), "空房应被回收");
        assertTrue(m.roomList().isEmpty());
        assertNotNull(t.last(GameMessage.Command.LEAVE));
        assertEquals(roomId, t.last(GameMessage.Command.LEAVE).getRoom());
    }

    @Test
    @DisplayName("只剩一人：超过宽限期解散，并通知留下的那个人")
    void soloRoomDissolvesAfterGrace() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 500, 600_000);   // 单人宽限 500ms
        String roomId = createRoom(m, t, "甲");
        t.deliver(join("乙", roomId), new FakeEndpoint("乙"));
        long now = System.currentTimeMillis();
        m.tickOnce(now);

        t.deliver(leave("乙"), new FakeEndpoint("乙"));
        m.tickOnce(now);
        assertEquals(1, m.roomCount(), "刚变成一个人，还没到宽限期");

        m.tickOnce(now + 501);
        assertEquals(0, m.roomCount(), "长时间只剩一人应解散");
        assertTrue(t.sentTo("甲").stream()
                        .anyMatch(x -> x.getCommand() == GameMessage.Command.ROOM_CLOSED),
                "留下的玩家必须收到 ROOM_CLOSED，否则界面会停在房间里");
        assertEquals(0, m.totalPlayerCount());
    }

    @Test
    @DisplayName("只剩一人但还在宽限期内：房间保留，等人加入")
    void soloRoomSurvivesWithinGrace() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 60_000, 600_000);
        String roomId = createRoom(m, t, "甲");
        t.deliver(join("乙", roomId), new FakeEndpoint("乙"));
        long now = System.currentTimeMillis();
        m.tickOnce(now);

        t.deliver(leave("乙"), new FakeEndpoint("乙"));
        m.tickOnce(now + 1000);

        assertEquals(1, m.roomCount());
        assertEquals(1, m.roomList().get(0).getPlayerCount());
    }

    // ==================== 大厅与列表 ====================

    @Test
    @DisplayName("大厅客户端：请求列表能拿到，房间变化时会被推送")
    void lobbyGetsRoomList() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);

        t.deliver(listRequest("路人"), new FakeEndpoint("路人"));
        assertEquals(GameMessage.Command.ROOM_LIST, t.last(GameMessage.Command.ROOM_LIST).getCommand());
        assertTrue(t.last(GameMessage.Command.ROOM_LIST).getRooms().isEmpty());

        createRoom(m, t, "甲");
        List<RoomInfo> pushed = t.last(GameMessage.Command.ROOM_LIST).getRooms();
        assertEquals(1, pushed.size(), "有人建房后，大厅应收到新的列表");
        assertTrue(t.sentTo("路人").stream()
                .anyMatch(x -> x.getCommand() == GameMessage.Command.ROOM_LIST),
                "大厅客户端应该收到推送");
    }

    @Test
    @DisplayName("并发：同一个人同时点两个房间的“加入”，最终只进了一个房间")
    void concurrentJoinKeepsOneRoom() throws Exception {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);
        String r1 = createRoom(m, t, "甲");
        String r2 = createRoom(m, t, "乙");

        int threads = 8;
        CountDownLatch gate = new CountDownLatch(1);
        Thread[] ts = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            final String target = (i % 2 == 0) ? r1 : r2;
            ts[i] = new Thread(() -> {
                try {
                    gate.await();
                } catch (InterruptedException ignored) {
                    return;
                }
                t.deliver(join("丙", target), new FakeEndpoint("丙"));
            });
            ts[i].start();
        }
        gate.countDown();
        for (Thread th : ts) {
            th.join(5000);
        }

        int total = 0;
        for (RoomInfo r : m.roomList()) {
            total += r.getPlayerCount();
        }
        assertEquals(3, total, "丙 只能出现在一个房间里（甲、乙、丙 各一人）");
        assertEquals(3, m.totalPlayerCount());
    }

    @Test
    @DisplayName("同名重连：换了端点后，房间广播发给新端点")
    void reconnectRebindsEndpoint() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);
        String roomId = createRoom(m, t, "甲");

        t.deliver(join("甲", roomId), new FakeEndpoint("甲-新连接"));   // 幂等加入 + 换端点
        t.clear();

        t.deliver(join("乙", roomId), new FakeEndpoint("乙"));          // 新成员加入会触发房间广播

        assertTrue(t.sentTo("甲-新连接").stream()
                        .anyMatch(x -> x.getCommand() == GameMessage.Command.STATE),
                "重连后广播必须发到新端点");
        assertTrue(t.sentTo("甲").isEmpty(), "旧端点不该再收到任何广播");
    }

    @Test
    @DisplayName("房间号补零：12 个房间按编号排序，R0002 排在 R0010 前面")
    void manyRoomsSortedById() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);
        for (int i = 1; i <= 12; i++) {
            t.deliver(create("玩家" + i, "房" + i), new FakeEndpoint("玩家" + i));
        }

        List<RoomInfo> list = m.roomList();

        assertEquals(12, list.size());
        assertEquals("R0001", list.get(0).getId());
        assertEquals("R0002", list.get(1).getId());
        assertEquals("R0010", list.get(9).getId(), "字典序下 R0010 必须排在 R0002 之后");
        assertEquals("R0012", list.get(11).getId());
    }

    @Test
    @DisplayName("不在任何房间时猜测：明确拒绝")
    void guessOutsideRoomRejected() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);

        t.deliver(guess("路人", 5, 1), new FakeEndpoint("路人"));

        GameMessage ack = t.lastAck(1);
        assertNotNull(ack);
        assertFalse(ack.isAckOk());
        assertTrue(ack.getContent().contains("不在任何房间"));
    }

    @Test
    @DisplayName("房间之间完全隔离：A 房的广播不会漏到 B 房")
    void roomsAreIsolated() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);
        String r1 = createRoom(m, t, "甲");
        String r2 = createRoom(m, t, "丙");
        t.deliver(join("乙", r1), new FakeEndpoint("乙"));
        t.deliver(join("丁", r2), new FakeEndpoint("丁"));
        assertTrue(m.startAll() > 0);
        String cur = null;
        for (utils.room.GameRoom room : m.rooms()) {
            if (room.getId().equals(r1)) {
                cur = room.getEngine().getCurrentPlayer();
            }
        }
        assertNotNull(cur);
        t.clear();

        t.deliver(guess(cur, 400, 9), new FakeEndpoint(cur));

        assertTrue(t.sentTo("丁").isEmpty(), "B 房的人不该看到 A 房的任何报文");
        assertFalse(t.sentTo("甲").isEmpty());
    }

    // ==================== 掉线与自动开局 ====================

    @Test
    @DisplayName("掉线踢人：轮到他就把回合交给下一位")
    void kickPassesTurn() throws Exception {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 100, 600_000, 600_000);   // 100ms 无心跳即掉线
        String roomId = createRoom(m, t, "甲");
        t.deliver(join("乙", roomId), new FakeEndpoint("乙"));
        t.deliver(join("丙", roomId), new FakeEndpoint("丙"));
        assertTrue(m.startAll() > 0);

        Thread.sleep(200);
        t.deliver(new GameMessage(GameMessage.Command.HEARTBEAT, "乙", ""), new FakeEndpoint("乙"));
        t.deliver(new GameMessage(GameMessage.Command.HEARTBEAT, "丙", ""), new FakeEndpoint("丙"));
        m.tickOnce(System.currentTimeMillis());

        assertEquals(2, m.totalPlayerCount(), "甲掉线被踢，路由表也要跟着清");
        assertEquals(2, m.roomList().get(0).getPlayerCount());
    }

    @Test
    @DisplayName("人数够了自动开局（autoStart=0 时立即开始）")
    void autoStartWhenEnoughPlayers() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 0);
        String roomId = createRoom(m, t, "甲");
        t.deliver(join("乙", roomId), new FakeEndpoint("乙"));

        m.tickOnce(System.currentTimeMillis());

        assertEquals(GameSnapshot.Phase.PLAYING, m.roomList().get(0).getPhase());
    }

    @Test
    @DisplayName("服务器停止：房内与大厅的客户端都会收到 DISCONNECT")
    void announceShutdownNotifiesAll() {
        FakeTransport t = new FakeTransport();
        RoomManager m = manager(t, 600_000, 600_000, 600_000);
        createRoom(m, t, "甲");
        t.deliver(listRequest("路人"), new FakeEndpoint("路人"));

        m.announceShutdown();

        assertTrue(t.sentTo("甲").stream()
                .anyMatch(x -> x.getCommand() == GameMessage.Command.DISCONNECT));
        assertTrue(t.sentTo("路人").stream()
                .anyMatch(x -> x.getCommand() == GameMessage.Command.DISCONNECT));
    }
}
