import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import utils.client.ClientSession;
import utils.game.GameRules;
import utils.protocol.GameMessage;
import utils.protocol.GameSnapshot;
import utils.protocol.RoomInfo;

/**
 * 客户端逻辑（无界面）ClientSession 的行为测试。
 *
 * 用 FakeClientTransport 代替真实 socket：客户端发出的每条报文、每当状态变化都能
 * 同步断言；“服务器沉默 → 看门狗”用 120ms 的超时真等一次。GUI（BombGameClient）
 * 只是把这些状态画出来，因此这里覆盖到了选房、对局、退出、掉线的全部判断分支。
 */
@DisplayName("客户端逻辑 ClientSession（无界面）")
class ClientSessionTest {

    private final GameRules rules = GameRules.standard();
    private RecordingListener listener;
    private final List<FakeClientTransport> created = new CopyOnWriteArrayList<>();
    private ClientSession session;

    @BeforeEach
    void setUp() {
        listener = new RecordingListener();
        created.clear();
        session = new ClientSession((host, port) -> {
            FakeClientTransport t = new FakeClientTransport();
            created.add(t);
            return t;
        }, "UDP", rules, listener, 400);
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.shutdown();
        }
    }

    // ==================== 连接 / 大厅 ====================

    @Test
    @DisplayName("连接成功后进入大厅，并立刻替用户请求房间列表")
    void connectEntersLobbyAndRequestsRooms() {
        FakeClientTransport t = connectOk();
        assertEquals("张三", t.myName(), "传输层要被告知昵称，心跳/重发靠它标识自己");
        assertEquals(1, t.count(GameMessage.Command.ROOM_LIST_REQUEST));
        assertTrue(listener.notices.isEmpty(), "正常连接不该弹任何提示");
        assertFalse(session.isInRoomControlsEnabled(), "大厅里不能猜也不能同步");
    }

    @Test
    @DisplayName("昵称/地址/端口不合法：不建传输层，只提示")
    void connectRejectsInvalidInput() {
        session.connect("   ", "127.0.0.1", "9900");
        session.connect("张三", "", "9900");
        session.connect("张三", "127.0.0.1", "abc");
        session.connect("张三", "127.0.0.1", "0");
        session.connect("张三", "127.0.0.1", "70000");
        assertEquals(ClientSession.Status.IDLE, session.status());
        assertTrue(created.isEmpty(), "输入不合法时不应去建传输层");
        assertEquals(5, listener.notices.size());
        assertTrue(listener.logs.stream().allMatch(s -> s.contains("有效端口")));
    }

    @Test
    @DisplayName("传输层创建失败：状态变 FAILED 并提示，不把异常抛给界面线程")
    void connectFailureIsReported() {
        RecordingListener l = new RecordingListener();
        ClientSession failing = new ClientSession((h, p) -> {
            throw new java.io.IOException("Connection refused");
        }, "TCP", rules, l, 400);
        try {
            failing.connect("张三", "127.0.0.1", "9900");
            assertEquals(ClientSession.Status.FAILED, failing.status());
            assertEquals(1, l.notices.size());
            assertEquals("连接失败", l.notices.get(0));
            assertTrue(l.logs.get(l.logs.size() - 1).contains("Connection refused"));
            assertNull(failing.snapshot());
        } finally {
            failing.shutdown();
        }
    }

    @Test
    @DisplayName("房间列表：收到就缓存并通知界面；后来者同样能看到先前已有的房间")
    void roomListIsCachedAndDelivered() {
        FakeClientTransport t = connectOk();
        List<RoomInfo> rooms = List.of(
                new RoomInfo("R0001", "先开的房间", 1, rules.minPlayers, GameSnapshot.Phase.LOBBY, 0, null),
                new RoomInfo("R0002", "正在打的房间", 2, rules.minPlayers, GameSnapshot.Phase.PLAYING, 1, null));
        t.deliver(new GameMessage(GameMessage.Command.ROOM_LIST, "server", "").setRooms(rooms));

        assertEquals(1, listener.roomsEvents.size(), "界面应收到一次列表更新");
        assertEquals(2, listener.roomsEvents.get(0).size());
        assertEquals(2, session.rooms().size());
        assertEquals("R0001", session.rooms().get(0).getId());
        assertTrue(session.rooms().get(0).isJoinable());
        assertFalse(session.rooms().get(1).isJoinable(), "对局中的房间不能中途加入");
        assertEquals(ClientSession.Status.LOBBY, session.status(), "大厅里收列表不改变阶段");
    }

    @Test
    @DisplayName("刷新房间列表：重复请求仍在大厅，ROOM_LIST 到达后列表变空也照常更新")
    void requestRoomsRefreshesList() {
        FakeClientTransport t = connectOk();
        session.requestRooms();
        session.requestRooms();
        assertEquals(3, t.count(GameMessage.Command.ROOM_LIST_REQUEST));
        t.deliver(new GameMessage(GameMessage.Command.ROOM_LIST, "server", "").setRooms(List.of()));
        assertEquals(1, listener.roomsEvents.size());
        assertTrue(session.rooms().isEmpty());
    }

    // ==================== 开房 / 加入 ====================

    @Test
    @DisplayName("新建房间：发 ROOM_CREATE 并带上房间名；名字留空用默认名")
    void createRoomSendsRequest() {
        FakeClientTransport t = connectOk();
        session.createRoom("  我的小屋  ");
        GameMessage m = t.last(GameMessage.Command.ROOM_CREATE);
        assertNotNull(m);
        assertEquals("我的小屋", m.getContent());
        assertEquals("张三", m.getSender());
        session.createRoom("   ");
        assertEquals("我的房间", t.last(GameMessage.Command.ROOM_CREATE).getContent());
        assertEquals(ClientSession.Status.LOBBY, session.status(), "真正进房要等 JOIN_OK");
    }

    @Test
    @DisplayName("加入已有房间：发 JOIN(房间号)；JOIN_OK 后进入房间并应用快照")
    void joinRoomAndJoinOk() {
        FakeClientTransport t = connectOk();
        session.joinRoom(" R0002 ");
        GameMessage join = t.last(GameMessage.Command.JOIN);
        assertNotNull(join);
        assertEquals("R0002", join.getRoom());
        assertEquals("张三", join.getSender());
        session.joinRoom("   ");
        assertEquals(1, t.count(GameMessage.Command.JOIN), "空房间号不发报文");

        GameSnapshot snap = playing("张三", "张三", "李四");
        t.deliver(joinOkMsg("R0002", snap, "欢迎 张三 加入数字炸弹！"));
        assertEquals(ClientSession.Status.IN_ROOM, session.status());
        assertEquals("R0002", session.roomId());
        assertSame(snap, session.snapshot());
        assertEquals(ClientSession.LogKind.JOIN, listener.logKinds.get(listener.logKinds.size() - 1));
        assertTrue(listener.logs.get(listener.logs.size() - 1).contains("欢迎 张三"));
        assertTrue(session.isInRoomControlsEnabled());
        assertTrue(session.isGuessInputEnabled());
        assertTrue(session.isGuessButtonEnabled(), "轮到张三且没有未确认猜测");
    }

    @Test
    @DisplayName("加入失败：仍在大厅，错误写进日志并回给选房窗口")
    void joinFailKeepsLobby() {
        FakeClientTransport t = connectOk();
        session.joinRoom("R9999");
        t.deliver(new GameMessage(GameMessage.Command.JOIN_FAIL, "server", "房间 R9999 不存在或已解散").setRoom("R9999"));
        assertEquals(ClientSession.Status.LOBBY, session.status());
        assertNull(session.snapshot());
        assertEquals(ClientSession.LogKind.ERROR, listener.logKinds.get(listener.logKinds.size() - 1));
        assertTrue(listener.logs.get(listener.logs.size() - 1).contains("R9999 不存在"));
        assertEquals(1, listener.roomActions.size());
        assertTrue(listener.roomActions.get(0).contains("不存在"));
        assertEquals(Boolean.TRUE, listener.roomActionErrors.get(0));
    }

    // ==================== 对局：快照 / 猜测 / 回执 ====================

    @Test
    @DisplayName("STATE 驱动控件：大厅里忽略；对局中存活可输入，只有轮到自己才能点")
    void stateDrivesGuessControls() {
        FakeClientTransport t = connectOk();
        t.deliver(state(playing("张三", "张三", "李四")));
        assertNull(session.snapshot(), "不在房间里时收到的快照必须忽略");

        joinOk(t, "R0001", playing("李四", "张三", "李四"));
        assertTrue(session.isGuessInputEnabled(), "对局中存活就可以先输入");
        assertFalse(session.isGuessButtonEnabled(), "没轮到张三不能点【猜！】");

        GameSnapshot myTurn = playing("张三", "张三", "李四");
        t.deliver(state(myTurn));
        assertSame(myTurn, session.snapshot());
        assertTrue(session.isGuessButtonEnabled());

        GameSnapshot dead = new GameSnapshot();
        dead.setPhase(GameSnapshot.Phase.PLAYING);
        dead.setCurrentPlayer("李四");
        dead.setPlayers(List.of(
                new GameSnapshot.PlayerView("张三", 0, 1, false),
                new GameSnapshot.PlayerView("李四", 1, 0, true)));
        t.deliver(state(dead));
        assertFalse(session.isGuessInputEnabled(), "被淘汰后只能观战");
        assertFalse(session.isGuessButtonEnabled());
    }

    @Test
    @DisplayName("猜测：本地先校验（非数字/超规则/超出当前范围都不发），合法才发并等回执")
    void guessValidatesLocally() {
        FakeClientTransport t = connectOk();
        GameSnapshot snap = playing("张三", "张三", "李四");
        snap.setLowHint(30);
        snap.setHighHint(800);
        joinOk(t, "R0001", snap);

        int logStart = listener.logs.size();
        assertFalse(session.submitGuess("abc"));
        assertFalse(session.submitGuess(""));
        assertFalse(session.submitGuess(String.valueOf(rules.maxNumber + 1)));
        assertFalse(session.submitGuess("20"), "小于当前下界 30");
        assertFalse(session.submitGuess("801"), "大于当前上界 800");
        assertEquals(0, t.count(GameMessage.Command.GUESS), "不合法的猜测一条都不能发出去");
        assertEquals(logStart + 5, listener.logs.size(), "每次非法输入都写一行错误日志");
        assertTrue(listener.logKinds.get(listener.logKinds.size() - 1) == ClientSession.LogKind.ERROR);
        assertTrue(session.isGuessButtonEnabled(), "输入错了不影响按钮状态");

        assertTrue(session.submitGuess(" 500 "));
        GameMessage guess = t.last(GameMessage.Command.GUESS);
        assertNotNull(guess);
        assertEquals(500, guess.getNumber());
        assertTrue(guess.getSeq() > 0);
        assertSame(ClientSession.LogKind.MY_GUESS, listener.logKinds.get(listener.logKinds.size() - 1));
        assertFalse(session.isGuessButtonEnabled(), "等回执期间不能再次提交");
        assertFalse(session.submitGuess("501"), "有未确认猜测时忽略新提交");
        assertEquals(1, t.count(GameMessage.Command.GUESS));
    }

    @Test
    @DisplayName("GUESS_ACK：ok 清掉待确认；ackOk=false 写原因并恢复；旧 seq 的回执不影响新提交")
    void guessAckClearsPending() {
        FakeClientTransport t = connectOk();
        joinOk(t, "R0001", playing("张三", "张三", "李四"));

        assertTrue(session.submitGuess("500"));
        int seq = t.last(GameMessage.Command.GUESS).getSeq();
        t.deliver(ack(seq, true, ""));
        assertTrue(session.isGuessButtonEnabled());

        assertTrue(session.submitGuess("600"));
        int seq2 = t.last(GameMessage.Command.GUESS).getSeq();
        assertTrue(seq2 != seq, "每次猜测分配新序号");
        t.deliver(ack(seq2, false, "还没轮到你猜测"));
        assertEquals(ClientSession.LogKind.ERROR, listener.logKinds.get(listener.logKinds.size() - 1));
        assertTrue(listener.logs.get(listener.logs.size() - 1).contains("还没轮到你猜测"));
        assertTrue(session.isGuessButtonEnabled());

        assertTrue(session.submitGuess("700"));
        t.deliver(ack(seq, true, ""));
        assertFalse(session.isGuessButtonEnabled(), "过时 seq 的回执不应清除新的待确认");
        int seq3 = t.last(GameMessage.Command.GUESS).getSeq();
        t.deliver(ack(seq3, true, ""));
        assertTrue(session.isGuessButtonEnabled());
    }

    @Test
    @DisplayName("RESULT 按 verdict 上色；其他玩家的反馈用昵称、自己的用“我”")
    void resultLogsWithVerdictKind() {
        FakeClientTransport t = connectOk();
        joinOk(t, "R0001", playing("张三", "张三", "李四"));

        GameMessage other = new GameMessage(GameMessage.Command.RESULT, "李四", "");
        other.setNumber(300);
        other.setVerdict(GameSnapshot.Verdict.TOO_HIGH);
        t.deliver(other);
        assertEquals(ClientSession.LogKind.TOO_HIGH, listener.logKinds.get(listener.logKinds.size() - 1));
        assertEquals("李四 猜 300 → 太大了", listener.logs.get(listener.logs.size() - 1));

        GameMessage mine = new GameMessage(GameMessage.Command.RESULT, "张三", "");
        mine.setNumber(200);
        mine.setVerdict(GameSnapshot.Verdict.TOO_LOW);
        t.deliver(mine);
        assertEquals(ClientSession.LogKind.TOO_LOW, listener.logKinds.get(listener.logKinds.size() - 1));
        assertEquals("我 猜 200 → 太小了", listener.logs.get(listener.logs.size() - 1));
    }

    @Test
    @DisplayName("GAME_OVER：赢家看到恭喜；淘汰后控件锁住，但仍在房间里")
    void gameOverAnnouncesWinner() {
        FakeClientTransport t = connectOk();
        GameSnapshot over = new GameSnapshot();
        over.setPhase(GameSnapshot.Phase.OVER);
        over.setWinner("张三");
        over.setBomb(500);
        over.setPlayers(List.of(
                new GameSnapshot.PlayerView("张三", 0, 1, true),
                new GameSnapshot.PlayerView("李四", 1, 2, false)));
        joinOk(t, "R0001", over);
        int mark = listener.logs.size();
        t.deliver(gameOver(over));
        assertEquals(ClientSession.LogKind.WIN, listener.logKinds.get(mark));
        assertTrue(listener.logs.get(mark).contains("你是本局赢家"));
        assertSame(over, session.snapshot());
        assertEquals(ClientSession.Status.IN_ROOM, session.status());
        assertFalse(session.isGuessInputEnabled(), "结算阶段不能猜");
        assertTrue(session.isInRoomControlsEnabled(), "还能主动离开房间");
    }

    @Test
    @DisplayName("手动同步：发 STATE_REQUEST，下一份 STATE 到达后写回执日志")
    void syncLogsReceiptOnNextState() {
        FakeClientTransport t = connectOk();
        joinOk(t, "R0001", playing("李四", "张三", "李四"));
        int before = listener.logs.size();
        session.sync();
        assertEquals(1, t.count(GameMessage.Command.STATE_REQUEST));
        assertEquals(before, listener.logs.size(), "还没收到 STATE 时不应有回执");
        t.deliver(state(playing("李四", "张三", "李四")));
        assertTrue(listener.logs.get(listener.logs.size() - 1).contains("已同步到最新状态（第 1 局"), "回执要写清第几局什么阶段");
        assertTrue(listener.logKinds.get(listener.logKinds.size() - 1) == ClientSession.LogKind.SYSTEM);
    }

    // ==================== 退出 / 解散 / 断线 / 超时 ====================

    @Test
    @DisplayName("房间解散（ROOM_CLOSED）：回到大厅、清空快照、重新拉列表")
    void roomClosedReturnsToLobby() {
        FakeClientTransport t = connectOk();
        joinOk(t, "R0001", playing("张三", "张三"));
        int before = t.count(GameMessage.Command.ROOM_LIST_REQUEST);
        t.deliver(new GameMessage(GameMessage.Command.ROOM_CLOSED, "server", "房间里没有玩家了").setRoom("R0001"));
        assertEquals(ClientSession.Status.LOBBY, session.status());
        assertNull(session.snapshot());
        assertNull(session.roomId());
        assertFalse(session.isGuessInputEnabled());
        assertFalse(session.isGuessButtonEnabled());
        assertTrue(t.count(GameMessage.Command.ROOM_LIST_REQUEST) > before, "回到大厅后应重新请求列表");
        assertTrue(listener.logs.get(listener.logs.size() - 1).contains("已解散"));
    }

    @Test
    @DisplayName("退出对局：发 LEAVE → 关闭传输层 → 界面回到全新的未连接状态")
    void leaveRoomClosesTransportAndResets() {
        FakeClientTransport t = connectOk();
        joinOk(t, "R0001", playing("张三", "张三", "李四"));
        session.leaveRoom();
        assertEquals(1, t.count(GameMessage.Command.LEAVE));
        assertTrue(t.closed, "退出后 socket 必须被关闭，不能留半连接");
        assertEquals(ClientSession.Status.IDLE, session.status());
        assertNull(session.snapshot());
        assertNull(session.roomId());
        assertFalse(session.isInRoomControlsEnabled());
        assertFalse(session.isGuessInputEnabled());
        assertFalse(session.isGuessButtonEnabled());
        assertTrue(listener.notices.isEmpty(), "正常退出不该弹错误提示");
        // 再次点【加入游戏】应当能重新连接（旧传输层已作废）
        FakeClientTransport again = connectOk();
        assertTrue(again != t);
        assertEquals(ClientSession.Status.LOBBY, session.status());
    }

    @Test
    @DisplayName("大厅里点断开：只关闭连接并回到 IDLE")
    void lobbyDisconnectClosesTransport() {
        FakeClientTransport t = connectOk();
        session.leaveRoom();
        assertTrue(t.closed);
        assertEquals(0, t.count(GameMessage.Command.LEAVE), "不在房间里不需要发 LEAVE");
        assertEquals(ClientSession.Status.IDLE, session.status());
        assertTrue(listener.logs.get(listener.logs.size() - 1).contains("已断开连接"));
    }

    @Test
    @DisplayName("服务器停止（DISCONNECT）：关闭连接、写出原因、状态变 FAILED")
    void serverDisconnectNotifiesClient() {
        FakeClientTransport t = connectOk();
        joinOk(t, "R0001", playing("张三", "张三"));
        t.deliver(new GameMessage(GameMessage.Command.DISCONNECT, "server", "服务器已停止"));
        assertTrue(t.closed);
        assertEquals(ClientSession.Status.FAILED, session.status());
        assertNull(session.snapshot());
        assertEquals(ClientSession.LogKind.ERROR, listener.logKinds.get(listener.logKinds.size() - 1));
        assertTrue(listener.logs.get(listener.logs.size() - 1).contains("服务器已停止"));
    }

    @Test
    @DisplayName("看门狗：服务器一直不回房间列表，超时后断开连接并提示")
    void watchdogFiresOnSilentServer() throws Exception {
        RecordingListener slow = new RecordingListener();
        List<FakeClientTransport> slowCreated = new CopyOnWriteArrayList<>();
        ClientSession s = new ClientSession((h, p) -> {
            FakeClientTransport t = new FakeClientTransport();
            slowCreated.add(t);
            return t;
        }, "UDP", rules, slow, 120);
        try {
            s.connect("张三", "127.0.0.1", "9900");
            assertEquals(ClientSession.Status.LOBBY, s.status());
            long deadline = System.currentTimeMillis() + 4000;
            while (s.status() != ClientSession.Status.FAILED && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(ClientSession.Status.FAILED, s.status(), "超时后必须变成 FAILED，界面才能恢复可操作");
            assertTrue(slowCreated.get(0).closed, "超时后应当关闭传输层");
            assertEquals(1, slow.notices.size());
            assertEquals("连不上服务器", slow.notices.get(0));
            assertTrue(slow.logs.stream().anyMatch(x -> x.contains("无响应")));
        } finally {
            s.shutdown();
        }
    }

    @Test
    @DisplayName("看门狗：收到房间列表就取消计时，不会误判超时")
    void watchdogCancelledByReply() throws Exception {
        RecordingListener slow = new RecordingListener();
        List<FakeClientTransport> slowCreated = new CopyOnWriteArrayList<>();
        ClientSession s = new ClientSession((h, p) -> {
            FakeClientTransport t = new FakeClientTransport();
            slowCreated.add(t);
            return t;
        }, "UDP", rules, slow, 120);
        try {
            s.connect("张三", "127.0.0.1", "9900");
            FakeClientTransport t = slowCreated.get(0);
            t.deliver(new GameMessage(GameMessage.Command.ROOM_LIST, "server", "").setRooms(List.of()));
            Thread.sleep(300);
            assertEquals(ClientSession.Status.LOBBY, s.status());
            assertFalse(t.closed);
            assertTrue(slow.notices.isEmpty());
        } finally {
            s.shutdown();
        }
    }

    @Test
    @DisplayName("看门狗：在房间里迟迟没有状态广播也不算超时（只在等大厅回应时计时）")
    void watchdogIgnoresEstablishedRoom() throws Exception {
        RecordingListener slow = new RecordingListener();
        List<FakeClientTransport> slowCreated = new CopyOnWriteArrayList<>();
        ClientSession s = new ClientSession((h, p) -> {
            FakeClientTransport t = new FakeClientTransport();
            slowCreated.add(t);
            return t;
        }, "UDP", rules, slow, 100);
        try {
            s.connect("张三", "127.0.0.1", "9900");
            FakeClientTransport t = slowCreated.get(0);
            t.deliver(joinOkMsg("R0001", playing("张三", "张三", "李四"), "欢迎"));
            assertEquals(ClientSession.Status.IN_ROOM, s.status());
            Thread.sleep(300);
            assertEquals(ClientSession.Status.IN_ROOM, s.status());
            assertFalse(t.closed);
        } finally {
            s.shutdown();
        }
    }

    @Test
    @DisplayName("重连后旧连接迟到的报文一律丢弃；重复连接会先关掉旧传输层")
    void staleTransportIsIgnored() {
        FakeClientTransport first = connectOk();
        FakeClientTransport second = connectOk();
        assertTrue(first.closed, "重连前旧传输层应被关闭");
        assertTrue(first != second);

        first.deliver(new GameMessage(GameMessage.Command.JOIN_FAIL, "server", "旧连接的失败").setRoom("R0001"));
        first.deliver(state(playing("张三", "张三")));
        assertEquals(0, listener.roomActions.size(), "旧连接的报文不能影响界面");
        assertEquals(ClientSession.Status.LOBBY, session.status());
        assertNull(session.snapshot());

        second.deliver(new GameMessage(GameMessage.Command.JOIN_FAIL, "server", "房间不存在").setRoom("R0009"));
        assertEquals(1, listener.roomActions.size(), "新连接的报文正常处理");
    }

    @Test
    @DisplayName("输入框改名不会串会话：退出后旧传输层再发报文也不改变状态")
    void deliverAfterLeaveIsIgnored() {
        FakeClientTransport t = connectOk();
        joinOk(t, "R0001", playing("张三", "张三", "李四"));
        session.leaveRoom();
        int before = listener.logs.size();
        t.deliver(state(playing("李四", "张三", "李四")));
        t.deliver(new GameMessage(GameMessage.Command.DISCONNECT, "server", "服务器已停止"));
        assertEquals(ClientSession.Status.IDLE, session.status());
        assertNull(session.snapshot());
        assertEquals(before, listener.logs.size());
    }

    // ==================== 小工具 ====================

    /** 发起连接并核对“进大厅 + 请求房间列表”这两个最基本的副作用 */
    private FakeClientTransport connectOk() {
        session.connect("张三", "127.0.0.1", "9900");
        assertEquals(ClientSession.Status.LOBBY, session.status(), "连接后应进入大厅");
        FakeClientTransport t = created.get(created.size() - 1);
        assertEquals("张三", t.myName());
        GameMessage req = t.last(GameMessage.Command.ROOM_LIST_REQUEST);
        assertNotNull(req, "连接后应立即请求房间列表");
        assertEquals("张三", req.getSender());
        return t;
    }

    private void joinOk(FakeClientTransport t, String roomId, GameSnapshot snap) {
        t.deliver(joinOkMsg(roomId, snap, "欢迎加入"));
        assertEquals(ClientSession.Status.IN_ROOM, session.status());
        assertEquals(roomId, session.roomId());
        assertSame(snap, session.snapshot());
    }

    /** 构造服务器下发报文的小工具（setSnapshot/setSeq/setAckOk 是 void，不能链式调用） */
    private static GameMessage state(GameSnapshot s) {
        GameMessage m = new GameMessage(GameMessage.Command.STATE, "server", "");
        m.setSnapshot(s);
        return m;
    }

    private static GameMessage gameOver(GameSnapshot s) {
        GameMessage m = new GameMessage(GameMessage.Command.GAME_OVER, "server", "");
        m.setSnapshot(s);
        return m;
    }

    private static GameMessage ack(int seq, boolean ok, String content) {
        GameMessage m = new GameMessage(GameMessage.Command.GUESS_ACK, "server", content);
        m.setSeq(seq);
        m.setAckOk(ok);
        return m;
    }

    private static GameMessage joinOkMsg(String roomId, GameSnapshot s, String content) {
        GameMessage m = new GameMessage(GameMessage.Command.JOIN_OK, "server", content);
        m.setRoom(roomId);
        m.setSnapshot(s);
        return m;
    }

    /** 标准规则 1–1000 的进行中对局；current 为当前该猜的人 */
    private static GameSnapshot playing(String current, String... names) {
        GameSnapshot s = new GameSnapshot();
        s.setPhase(GameSnapshot.Phase.PLAYING);
        s.setRoundNumber(1);
        s.setCurrentPlayer(current);
        List<GameSnapshot.PlayerView> views = new ArrayList<>();
        int order = 0;
        for (String n : names) {
            views.add(new GameSnapshot.PlayerView(n, order++, 0, true));
        }
        s.setPlayers(views);
        s.setLowHint(1);
        s.setHighHint(1000);
        return s;
    }

    private static final class RecordingListener implements ClientSession.Listener {
        final List<ClientSession.LogKind> logKinds = new CopyOnWriteArrayList<>();
        final List<String> logs = new CopyOnWriteArrayList<>();
        final List<String> notices = new CopyOnWriteArrayList<>();
        final List<List<RoomInfo>> roomsEvents = new CopyOnWriteArrayList<>();
        final List<String> roomActions = new CopyOnWriteArrayList<>();
        final List<Boolean> roomActionErrors = new CopyOnWriteArrayList<>();
        final AtomicInteger statusChanges = new AtomicInteger();

        @Override public void onStatusChanged() { statusChanges.incrementAndGet(); }

        @Override public void onRooms(List<RoomInfo> rooms) { roomsEvents.add(rooms); }

        @Override public void onLog(ClientSession.LogKind kind, String text) {
            logKinds.add(kind);
            logs.add(text);
        }

        @Override public void onNotice(String title, String message, boolean warning) { notices.add(title); }

        @Override public void onRoomAction(String message, boolean error) {
            roomActions.add(message);
            roomActionErrors.add(error);
        }
    }
}
