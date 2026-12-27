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
import utils.room.GameRoom;
import utils.room.RoomManager;

/**
 * 房间内部逻辑（GameRoom）：猜测、去重、掉线清理、开局倒计时、规则热切换。
 *
 * 多房间之后，“谁在哪个房间”由 RoomManager 负责（见 RoomManagerTest），
 * 本测试只关心一个房间内部的行为，因此直接调用 room.join / room.onPacket，不走网络。
 * 所有用例都固定炸弹，避免随机性让断言时好时坏。
 */
@DisplayName("房间内部逻辑")
class GameRoomTest {

    private static final Integer BOMB = 500;   // 固定炸弹：400 太小、600 太大

    private static GameRoom room(FakeTransport t, long userTimeout, long autoStart, Integer bomb) {
        GameRoom r = new GameRoom("R0001", "测试房", t, GameRules.standard(), userTimeout, autoStart, bomb);
        r.setHost(new QuietHost());
        r.start();
        return r;
    }

    private static boolean join(GameRoom r, String name, FakeEndpoint ep) {
        return r.join(name, ep, new StringBuilder());
    }

    private static GameMessage guess(String name, int number, int seq) {
        GameMessage m = new GameMessage(GameMessage.Command.GUESS, name, "");
        m.setNumber(number);
        m.setSeq(seq);
        return m;
    }

    private static GameMessage heartbeat(String name) {
        return new GameMessage(GameMessage.Command.HEARTBEAT, name, "");
    }

    // ==================== 猜测与去重 ====================

    @Test
    @DisplayName("猜测：回 ACK 且带房间号，回合交给下一位")
    void guessAdvancesTurn() {
        FakeTransport t = new FakeTransport();
        GameRoom r = room(t, 600_000, 600_000, BOMB);
        FakeEndpoint a = new FakeEndpoint("甲");
        FakeEndpoint b = new FakeEndpoint("乙");
        assertTrue(join(r, "甲", a));
        assertTrue(join(r, "乙", b));
        assertTrue(r.startNewGame());
        assertEquals("甲", r.getEngine().getCurrentPlayer(), "先加入的人先手");

        r.onPacket(guess("甲", 400, 7), a);

        GameMessage ack = t.lastAck(7);
        assertNotNull(ack);
        assertTrue(ack.isAckOk());
        assertEquals("R0001", ack.getRoom(), "房间内的报文必须带房间号");
        assertEquals("乙", r.getEngine().getCurrentPlayer(), "回合交给下一位");
        assertEquals(1, r.getEngine().getGuessCount("甲"));
    }

    @Test
    @DisplayName("重复 seq：只执行一次，重发只补 ACK")
    void duplicateSeqExecutesOnce() {
        FakeTransport t = new FakeTransport();
        GameRoom r = room(t, 600_000, 600_000, BOMB);
        FakeEndpoint a = new FakeEndpoint("甲");
        FakeEndpoint b = new FakeEndpoint("乙");
        join(r, "甲", a);
        join(r, "乙", b);
        r.startNewGame();

        r.onPacket(guess("甲", 400, 7), a);
        r.onPacket(guess("甲", 400, 7), a);   // 客户端没收到 ACK，重发同一个 seq

        assertEquals(1, r.getEngine().getGuessCount("甲"), "重复报文不能再执行一次");
        GameMessage second = t.lastAck(7);
        assertTrue(second.isAckOk());
        assertEquals("重复请求，已确认", second.getContent());
    }

    @Test
    @DisplayName("不是自己的回合：拒绝且不计次")
    void notYourTurnRejected() {
        FakeTransport t = new FakeTransport();
        GameRoom r = room(t, 600_000, 600_000, BOMB);
        FakeEndpoint a = new FakeEndpoint("甲");
        FakeEndpoint b = new FakeEndpoint("乙");
        join(r, "甲", a);
        join(r, "乙", b);
        r.startNewGame();

        r.onPacket(guess("乙", 400, 8), b);

        assertFalse(t.lastAck(8).isAckOk());
        assertEquals(0, r.getEngine().getGuessCount("乙"));
        assertEquals("甲", r.getEngine().getCurrentPlayer());
    }

    @Test
    @DisplayName("并发猜测：同一玩家 16 个线程同时猜，只执行一次")
    void concurrentGuessesExecuteOnce() throws Exception {
        FakeTransport t = new FakeTransport();
        GameRoom r = room(t, 600_000, 600_000, BOMB);
        FakeEndpoint a = new FakeEndpoint("甲");
        FakeEndpoint b = new FakeEndpoint("乙");
        join(r, "甲", a);
        join(r, "乙", b);
        r.startNewGame();

        int threads = 16;
        CountDownLatch gate = new CountDownLatch(1);
        Thread[] ts = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            final int seq = 1000 + i;
            ts[i] = new Thread(() -> {
                try {
                    gate.await();
                } catch (InterruptedException ignored) {
                    return;
                }
                r.onPacket(guess("甲", 400, seq), a);
            });
            ts[i].start();
        }
        gate.countDown();
        for (Thread th : ts) {
            th.join(5000);
        }

        assertEquals(1, r.getEngine().getGuessCount("甲"), "并发重复只应执行一次");
    }

    // ==================== 掉线清理 ====================

    @Test
    @DisplayName("心跳超时被踢：轮到他就把回合交给下一位")
    void silentPlayerKickedAndTurnPassed() throws Exception {
        FakeTransport t = new FakeTransport();
        GameRoom r = room(t, 100, 600_000, BOMB);   // 100ms 无心跳即掉线
        FakeEndpoint a = new FakeEndpoint("甲");
        FakeEndpoint b = new FakeEndpoint("乙");
        FakeEndpoint c = new FakeEndpoint("丙");
        join(r, "甲", a);
        join(r, "乙", b);
        join(r, "丙", c);                            // 三个人：踢掉一个后对局还在继续
        r.startNewGame();
        assertEquals("甲", r.getEngine().getCurrentPlayer());

        Thread.sleep(200);                       // 甲静默超过超时
        r.onPacket(heartbeat("乙"), b);           // 乙、丙刚心跳，不该被踢
        r.onPacket(heartbeat("丙"), c);
        r.tick(System.currentTimeMillis());

        assertFalse(r.getPlayerNames().contains("甲"), "超时的玩家应被踢掉");
        assertTrue(r.getPlayerNames().contains("乙"));
        assertEquals("乙", r.getEngine().getCurrentPlayer(), "被踢的正是当前玩家，回合交给下一位");
    }

    @Test
    @DisplayName("对端已断开（TCP）：不用等心跳超时就踢掉")
    void deadEndpointKickedImmediately() {
        FakeTransport t = new FakeTransport();
        GameRoom r = room(t, 600_000, 600_000, BOMB);
        FakeEndpoint a = new FakeEndpoint("甲");
        join(r, "甲", a);
        join(r, "乙", new FakeEndpoint("乙"));

        a.kill();
        r.tick(System.currentTimeMillis());

        assertFalse(r.getPlayerNames().contains("甲"));
        assertEquals(1, r.getPlayerCount());
    }

    @Test
    @DisplayName("单人房计时：有人时归零，只剩一人后开始累加")
    void soloSinceTracksSinglePlayer() {
        FakeTransport t = new FakeTransport();
        GameRoom r = room(t, 600_000, 600_000, BOMB);
        join(r, "甲", new FakeEndpoint("甲"));
        join(r, "乙", new FakeEndpoint("乙"));
        long now = System.currentTimeMillis();

        r.tick(now);
        assertEquals(0, r.getSoloMillis(now), "两个人时不算单人房");

        r.leaveInternal("乙");
        r.tick(now + 1000);
        assertEquals(2000, r.getSoloMillis(now + 3000), "只剩一人后开始计时");
    }

    // ==================== 开局 ====================

    @Test
    @DisplayName("自动开局：人数够了先倒计时，到点才真正开局")
    void autoStartCountsDownThenStarts() {
        FakeTransport t = new FakeTransport();
        GameRoom r = room(t, 600_000, 5000, BOMB);   // 5 秒后自动开局
        join(r, "甲", new FakeEndpoint("甲"));
        join(r, "乙", new FakeEndpoint("乙"));
        long now = System.currentTimeMillis();

        r.tick(now);
        assertEquals(GameSnapshot.Phase.LOBBY, r.getPhase(), "倒计时期间还没开局");
        assertEquals(5, r.getRoomInfo(now).getStartsInSeconds().intValue(), "房间列表要能看到倒计时");

        r.tick(now + 5001);
        assertEquals(GameSnapshot.Phase.PLAYING, r.getPhase(), "倒计时结束自动开局");
    }

    @Test
    @DisplayName("对局进行中不允许中途加入")
    void midGameJoinRejected() {
        FakeTransport t = new FakeTransport();
        GameRoom r = room(t, 600_000, 600_000, BOMB);
        join(r, "甲", new FakeEndpoint("甲"));
        join(r, "乙", new FakeEndpoint("乙"));
        r.startNewGame();

        StringBuilder reason = new StringBuilder();
        assertFalse(r.join("丙", new FakeEndpoint("丙"), reason));
        assertTrue(reason.toString().contains("不能中途加入"), "拒绝原因要说清楚");
        assertEquals(2, r.getPlayerCount());
    }

    @Test
    @DisplayName("规则只能在两局之间切换")
    void setRulesOnlyBetweenRounds() {
        FakeTransport t = new FakeTransport();
        GameRoom r = room(t, 600_000, 600_000, BOMB);
        join(r, "甲", new FakeEndpoint("甲"));
        join(r, "乙", new FakeEndpoint("乙"));
        r.startNewGame();

        assertFalse(r.setRules(new GameRules(1, 10, 2, 16)), "对局中改规则应被拒绝");

        r.leaveInternal("甲");
        r.leaveInternal("乙");
        assertTrue(r.setRules(new GameRules(1, 10, 2, 16)), "本局结束后可以改");
        assertEquals(10, r.getRules().maxNumber);
    }

    // ==================== 广播范围 ====================

    @Test
    @DisplayName("房间广播只发给本房间成员，不会漏给别人")
    void broadcastOnlyToMembers() {
        FakeTransport t = new FakeTransport();
        GameRoom r = room(t, 600_000, 600_000, BOMB);
        FakeEndpoint a = new FakeEndpoint("甲");
        FakeEndpoint b = new FakeEndpoint("乙");
        join(r, "甲", a);
        join(r, "乙", b);
        r.startNewGame();
        t.clear();

        r.onPacket(guess("甲", 400, 9), a);

        assertTrue(t.sentTo("甲").size() > 0, "自己当然要收到反馈");
        assertTrue(t.sentTo("乙").size() > 0, "同房间其他人也要收到广播");
        assertTrue(t.sentTo("丙").isEmpty(), "不在这个房间的人一条都不该收到");
    }

    @Test
    @DisplayName("房间关闭：通知房内所有人")
    void shutdownNotifiesMembers() {
        FakeTransport t = new FakeTransport();
        GameRoom r = room(t, 600_000, 600_000, BOMB);
        join(r, "甲", new FakeEndpoint("甲"));
        join(r, "乙", new FakeEndpoint("乙"));
        t.clear();

        r.shutdown();

        assertNotNull(t.last(GameMessage.Command.ROOM_CLOSED), "解散房间要让客户端知道，否则会卡在房间里");
        assertEquals(2, t.sent.stream().filter(m -> m.getCommand() == GameMessage.Command.ROOM_CLOSED).count());
    }
}
