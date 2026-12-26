import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import utils.Endpoint;
import utils.GameMessage;
import utils.GameRules;
import utils.GameRoom;
import utils.GameEngine;
import utils.GameSnapshot;
import utils.ServerTransport;
import utils.Texts;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 实验五：房间逻辑（GameRoom）的去重与幂等——不依赖真实网络的确定性测试。
 *
 * 用一个只记录发送内容的假传输层，直接对 GameRoom 灌报文，
 * 因此可以精确断言"某个 seq 到底执行了几次"，不受网络抖动影响。
 *
 * 重点是那条回归用例：旧实现用"最近序号水位线"判重，任何人只要发一条
 * seq=Integer.MAX_VALUE 的合法猜测，就能把该玩家的水位线顶到最大值，
 * 之后他所有正常猜测都会被判成"重复"——只回 ACK、不执行，回合永久卡死。
 */
@DisplayName("房间逻辑：去重、幂等与规则热切换")
class GameRoomTest {

    // ==================== 假传输层 / 假对端 ====================

    /** 只收集发送内容、不碰 socket 的传输层 */
    private static class FakeTransport implements ServerTransport {
        final List<GameMessage> sent = new CopyOnWriteArrayList<>();
        private Listener listener;
        private volatile boolean running;

        @Override
        public void setListener(Listener listener) {
            this.listener = listener;
        }

        @Override
        public void start() {
            running = true;
        }

        @Override
        public void stop() {
            running = false;
        }

        @Override
        public boolean isRunning() {
            return running;
        }

        @Override
        public int getBoundPort() {
            return 1;
        }

        @Override
        public void send(GameMessage msg, Endpoint to) {
            sent.add(msg);
        }

        @Override
        public void broadcast(GameMessage msg) {
            sent.add(msg);
        }

        void deliver(GameMessage msg, Endpoint from) {
            listener.onPacket(msg, from);
        }
    }

    private static class FakeEndpoint implements Endpoint {
        private final String id;

        FakeEndpoint(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public boolean isAlive() {
            return true;
        }
    }

    // ==================== 辅助 ====================

    private int seqGen;

    private int nextSeq() {
        return ++seqGen;
    }

    private static GameMessage join(String name) {
        return new GameMessage(GameMessage.Command.JOIN, name, "");
    }

    private static GameMessage guess(String name, int number, int seq) {
        GameMessage m = new GameMessage(GameMessage.Command.GUESS, name, "");
        m.setNumber(number);
        m.setSeq(seq);
        return m;
    }

    /** 取该 seq 最后一个 GUESS_ACK */
    private static GameMessage lastAck(FakeTransport t, int seq) {
        GameMessage found = null;
        for (GameMessage m : t.sent) {
            if (m.getCommand() == GameMessage.Command.GUESS_ACK && m.getSeq() == seq) {
                found = m;
            }
        }
        return found;
    }

    private static boolean isAlive(GameRoom core, String name) {
        GameSnapshot.PlayerView v = core.getEngine().snapshot().findPlayer(name);
        return v != null && v.isAlive();
    }

    private static List<String> alive(GameRoom core) {
        List<String> names = new ArrayList<>();
        for (GameSnapshot.PlayerView v : core.getEngine().snapshot().getPlayers()) {
            if (v.isAlive()) {
                names.add(v.getName());
            }
        }
        return names;
    }

    // ==================== 用例 ====================

    @Test
    @DisplayName("回归：伪造 seq=Integer.MAX_VALUE 之后，该玩家的正常猜测仍会执行（旧实现会永久卡死）")
    void forgedHugeSeqDoesNotFreezePlayer() {
        FakeTransport t = new FakeTransport();
        GameRoom core = new GameRoom(t, GameRules.standard(), 600_000, 600_000);
        t.setListener(core);
        core.start();
        try {
            for (String n : Arrays.asList("甲", "乙", "丙", "丁")) {
                t.deliver(join(n), new FakeEndpoint(n));
            }
            assertTrue(core.startNewGame(), "4 人应能开局");

            boolean verified = false;
            for (int attempt = 0; attempt < 3 && !verified; attempt++) {
                if (core.getEngine().getPhase() != GameSnapshot.Phase.PLAYING) {
                    assertTrue(core.startNewGame(), "本局已结束，重新开局");
                }
                String cur = core.getEngine().getCurrentPlayer();
                int probe = core.getEngine().snapshot().getLowHint();   // 当前有效范围内，必被接受

                // ① 伪造超大 seq 猜一次（旧实现把水位线顶到 MAX_VALUE）
                t.deliver(guess(cur, probe, Integer.MAX_VALUE), new FakeEndpoint(cur));
                GameMessage a1 = lastAck(t, Integer.MAX_VALUE);
                assertNotNull(a1, "伪造 seq 应得到 ACK");
                assertTrue(a1.isAckOk(), "范围内的数字应被接受");

                if (!isAlive(core, cur)) {
                    continue;   // 恰好命中炸弹被淘汰：换一局重来，避免用例空转
                }

                // ② 让回合转一圈回到该玩家
                int guard = 0;
                while (!cur.equals(core.getEngine().getCurrentPlayer())
                        && core.getEngine().getPhase() == GameSnapshot.Phase.PLAYING && guard++ < 10) {
                    String p = core.getEngine().getCurrentPlayer();
                    t.deliver(guess(p, core.getEngine().snapshot().getLowHint(), nextSeq()), new FakeEndpoint(p));
                }
                if (!cur.equals(core.getEngine().getCurrentPlayer()) || !isAlive(core, cur)) {
                    continue;
                }

                // ③ 用正常的小 seq 再猜一次：必须真正执行，而不是"重复请求，已确认"
                int seq = nextSeq();
                t.deliver(guess(cur, core.getEngine().snapshot().getLowHint(), seq), new FakeEndpoint(cur));
                GameMessage a2 = lastAck(t, seq);
                assertNotNull(a2, "正常 seq 也应得到 ACK");
                assertNotEquals("重复请求，已确认", a2.getContent(),
                        "伪造过超大 seq 之后，正常 seq 必须真正执行（旧实现会判成重复而卡死回合）");
                verified = true;
            }
            assertTrue(verified, "回归场景应至少完整执行一次");
        } finally {
            core.shutdown();
        }
    }

    @Test
    @DisplayName("同一 seq 的重复报文只执行一次（客户端重发时补 ACK，不重复走棋）")
    void duplicateSeqExecutedOnce() {
        FakeTransport t = new FakeTransport();
        GameRoom core = new GameRoom(t, GameRules.standard(), 600_000, 600_000);
        t.setListener(core);
        core.start();
        try {
            t.deliver(join("甲"), new FakeEndpoint("甲"));
            t.deliver(join("乙"), new FakeEndpoint("乙"));
            assertTrue(core.startNewGame());

            String cur = core.getEngine().getCurrentPlayer();
            int seq = nextSeq();
            int number = core.getEngine().snapshot().getLowHint();

            t.deliver(guess(cur, number, seq), new FakeEndpoint(cur));
            GameMessage first = lastAck(t, seq);
            assertNotNull(first);
            assertTrue(first.isAckOk());
            int countAfterFirst = core.getEngine().getGuessCount(cur);

            // 模拟客户端没收到 ACK 的重发：完全相同的报文再来一次
            t.deliver(guess(cur, number, seq), new FakeEndpoint(cur));
            GameMessage second = lastAck(t, seq);
            assertNotNull(second);
            assertEquals("重复请求，已确认", second.getContent(), "重复的 seq 应被识别为重复请求");
            assertEquals(countAfterFirst, core.getEngine().getGuessCount(cur),
                    "重复报文不得再次执行（猜测次数不变）");
        } finally {
            core.shutdown();
        }
    }

    @Test
    @DisplayName("非法数字/非本回合的猜测不会被记入去重记录（不会污染后续正常猜测）")
    void rejectedGuessDoesNotPoisonDedup() {
        FakeTransport t = new FakeTransport();
        GameRoom core = new GameRoom(t, GameRules.standard(), 600_000, 600_000);
        t.setListener(core);
        core.start();
        try {
            t.deliver(join("甲"), new FakeEndpoint("甲"));
            t.deliver(join("乙"), new FakeEndpoint("乙"));
            assertTrue(core.startNewGame());

            String cur = core.getEngine().getCurrentPlayer();
            String other = null;
            for (String n : alive(core)) {
                if (!n.equals(cur)) {
                    other = n;
                }
            }
            assertNotNull(other);

            // 非本回合的猜测：被拒绝，且不应把 seq 记成"已执行"
            int seq = nextSeq();
            t.deliver(guess(other, core.getEngine().snapshot().getLowHint(), seq), new FakeEndpoint(other));
            GameMessage rejected = lastAck(t, seq);
            assertNotNull(rejected);
            assertFalse(rejected.isAckOk(), "还没轮到该玩家，应被拒绝");
            assertNotEquals("重复请求，已确认", rejected.getContent());

            // 之后该玩家正常轮到时，用同一个 seq 仍然可以正常执行
            int guard = 0;
            while (!other.equals(core.getEngine().getCurrentPlayer())
                    && core.getEngine().getPhase() == GameSnapshot.Phase.PLAYING && guard++ < 10) {
                String p = core.getEngine().getCurrentPlayer();
                t.deliver(guess(p, core.getEngine().snapshot().getLowHint(), nextSeq()), new FakeEndpoint(p));
            }
            if (other.equals(core.getEngine().getCurrentPlayer()) && isAlive(core, other)) {
                t.deliver(guess(other, core.getEngine().snapshot().getLowHint(), seq), new FakeEndpoint(other));
                GameMessage again = lastAck(t, seq);
                assertNotNull(again);
                assertNotEquals("重复请求，已确认", again.getContent(),
                        "被拒绝的猜测不应写入去重记录，同一 seq 轮到本回合时仍应执行");
            }
        } finally {
            core.shutdown();
        }
    }

    // ==================== 规则热切换 ====================

    /** 取最后一个广播出去的 STATE */
    private static GameMessage lastState(FakeTransport t) {
        GameMessage found = null;
        for (GameMessage m : t.sent) {
            if (m.getCommand() == GameMessage.Command.STATE) {
                found = m;
            }
        }
        return found;
    }

    @Test
    @DisplayName("大厅里可换规则：广播的有效范围立即更新，下一局按新范围开局")
    void setRulesInLobby() {
        FakeTransport t = new FakeTransport();
        GameRoom room = new GameRoom(t, GameRules.standard(), 600_000, 600_000);
        t.setListener(room);
        room.start();
        try {
            t.deliver(join("甲"), new FakeEndpoint("甲"));
            t.deliver(join("乙"), new FakeEndpoint("乙"));

            GameRules small = new GameRules(1, 10, 2, 8);
            assertTrue(room.setRules(small), "大厅里应允许改规则");
            assertEquals(small, room.getEngine().getRules());

            GameMessage state = lastState(t);
            assertNotNull(state);
            assertEquals(1, state.getSnapshot().getLowHint(), "广播出去的有效范围应已更新");
            assertEquals(10, state.getSnapshot().getHighHint());

            assertTrue(room.startNewGame());
            int guard = 0;
            while (room.getEngine().getPhase() == GameSnapshot.Phase.PLAYING && guard++ < 20) {
                GameSnapshot cur = room.getEngine().snapshot();
                int mid = cur.getLowHint() + (cur.getHighHint() - cur.getLowHint()) / 2;
                String p2 = cur.getCurrentPlayer();
                t.deliver(guess(p2, mid, nextSeq()), new FakeEndpoint(p2));
            }
            GameSnapshot over = room.getEngine().snapshot();
            assertEquals(GameSnapshot.Phase.OVER, over.getPhase());
            assertNotNull(over.getBomb());
            assertTrue(over.getBomb() >= 1 && over.getBomb() <= 10,
                    "炸弹应落在新规则 1–10 内: " + over.getBomb());
        } finally {
            room.shutdown();
        }
    }

    @Test
    @DisplayName("对局进行中拒绝改规则，原规则保持不变")
    void setRulesRejectedWhilePlaying() {
        FakeTransport t = new FakeTransport();
        GameRules original = GameRules.standard();
        GameRoom room = new GameRoom(t, original, 600_000, 600_000);
        t.setListener(room);
        room.start();
        try {
            t.deliver(join("甲"), new FakeEndpoint("甲"));
            t.deliver(join("乙"), new FakeEndpoint("乙"));
            assertTrue(room.startNewGame());
            assertEquals(GameSnapshot.Phase.PLAYING, room.getEngine().getPhase());

            assertFalse(room.setRules(new GameRules(1, 10, 2, 8)), "对局中不允许改规则");
            assertEquals(original, room.getEngine().getRules(), "被拒绝后规则应保持不变");
        } finally {
            room.shutdown();
        }
    }

    @Test
    @DisplayName("拒绝原因里的数字范围取自当前规则，而不是写死 1–1000")
    void rejectTextFollowsRules() {
        GameRules small = new GameRules(1, 10, 2, 16);
        assertEquals("数字必须在 1–10 之间",
                Texts.guessError(GameEngine.GuessError.OUT_OF_RANGE, null, small));
        assertEquals("数字必须在 1–1000 之间",
                Texts.guessError(GameEngine.GuessError.OUT_OF_RANGE, null, GameRules.standard()));
    }

    @Test
    @DisplayName("昵称首尾空格被规整：加入后能用同一个名字正常猜测（引擎与房间的键一致）")
    void paddedNameIsNormalized() {
        FakeTransport t = new FakeTransport();
        GameRoom room = new GameRoom(t, GameRules.standard(), 600_000, 600_000);
        t.setListener(room);
        room.start();
        try {
            t.deliver(join("  甲  "), new FakeEndpoint("p1"));
            t.deliver(join("乙"), new FakeEndpoint("p2"));
            assertNotNull(room.getEngine().snapshot().findPlayer("甲"),
                    "名单里应是规整后的名字");
            assertTrue(room.startNewGame());
            String cur = room.getEngine().getCurrentPlayer();
            assertEquals("甲", cur, "规整后的名字应当一致");

            int seq = nextSeq();
            t.deliver(guess("  甲  ", room.getEngine().snapshot().getLowHint(), seq), new FakeEndpoint("p1"));
            GameMessage ack = lastAck(t, seq);
            assertNotNull(ack);
            assertTrue(ack.isAckOk(), "带空格的昵称也应能正常猜测，而不是 NOT_IN_GAME");
            assertEquals(1, room.getEngine().getGuessCount("甲"));
        } finally {
            room.shutdown();
        }
    }

    // ==================== 并发与极端输入 ====================

    @Test
    @DisplayName("并发猜测：同一玩家 16 个线程同时发不同的 seq，只执行一次")
    void concurrentGuessesExecuteOnce() throws Exception {
        FakeTransport t = new FakeTransport();
        GameRoom room = new GameRoom(t, GameRules.standard(), 600_000, 600_000);
        t.setListener(room);
        room.start();
        try {
            t.deliver(join("甲"), new FakeEndpoint("甲"));
            t.deliver(join("乙"), new FakeEndpoint("乙"));
            assertTrue(room.startNewGame());
            String cur = room.getEngine().getCurrentPlayer();
            int number = room.getEngine().snapshot().getLowHint();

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
                    t.deliver(guess(cur, number, seq), new FakeEndpoint(cur));
                });
                ts[i].start();
            }
            gate.countDown();
            for (Thread th : ts) {
                th.join(5000);
            }
            assertEquals(1, room.getEngine().getGuessCount(cur), "回合只推进一次，其余并发请求应被拒绝");
        } finally {
            room.shutdown();
        }
    }

    @Test
    @DisplayName("并发加入：32 个线程同时加入，人数正确且加入序号互不相同")
    void concurrentJoinsGetUniqueOrder() throws Exception {
        FakeTransport t = new FakeTransport();
        GameRoom room = new GameRoom(t, GameRules.standard(), 600_000, 600_000);
        t.setListener(room);
        room.start();
        try {
            int n = 32;
            Thread[] ts = new Thread[n];
            for (int i = 0; i < n; i++) {
                final String name = "玩家" + i;
                ts[i] = new Thread(() -> t.deliver(join(name), new FakeEndpoint(name)));
                ts[i].start();
            }
            for (Thread th : ts) {
                th.join(5000);
            }
            assertEquals(n, room.getEngine().getPlayerCount());
            Set<Integer> orders = new HashSet<>();
            for (GameSnapshot.PlayerView v : room.getEngine().snapshot().getPlayers()) {
                orders.add(v.getJoinOrder());
            }
            assertEquals(n, orders.size(), "加入序号不能重复");
        } finally {
            room.shutdown();
        }
    }

    @Test
    @DisplayName("同名重复加入 5 次：名单里仍只有一个人")
    void duplicateJoinIsIdempotent() {
        FakeTransport t = new FakeTransport();
        GameRoom room = new GameRoom(t, GameRules.standard(), 600_000, 600_000);
        t.setListener(room);
        room.start();
        try {
            for (int i = 0; i < 5; i++) {
                t.deliver(join("甲"), new FakeEndpoint("甲"));
            }
            assertEquals(1, room.getEngine().getPlayerCount(), "同名不能建出第二个玩家");
        } finally {
            room.shutdown();
        }
    }

    @Test
    @DisplayName("空 sender 的 JOIN / GUESS：安全拒绝，不抛异常")
    void nullSenderIsSafe() {
        FakeTransport t = new FakeTransport();
        GameRoom room = new GameRoom(t, GameRules.standard(), 600_000, 600_000);
        t.setListener(room);
        room.start();
        try {
            t.deliver(join(null), new FakeEndpoint("x"));
            GameMessage g = new GameMessage(GameMessage.Command.GUESS, null, "");
            g.setNumber(5);
            g.setSeq(1);
            t.deliver(g, new FakeEndpoint("x"));
            GameMessage ack = lastAck(t, 1);
            assertNotNull(ack);
            assertFalse(ack.isAckOk(), "不在名单里应被拒绝");
        } finally {
            room.shutdown();
        }
    }

    @Test
    @DisplayName("极端 seq（int 最小值）：按普通序号处理，重发仍判重复")
    void extremeSeqValues() {
        FakeTransport t = new FakeTransport();
        GameRoom room = new GameRoom(t, GameRules.standard(), 600_000, 600_000);
        t.setListener(room);
        room.start();
        try {
            t.deliver(join("甲"), new FakeEndpoint("甲"));
            t.deliver(join("乙"), new FakeEndpoint("乙"));
            assertTrue(room.startNewGame());
            String cur = room.getEngine().getCurrentPlayer();
            int number = room.getEngine().snapshot().getLowHint();

            int seq = Integer.MIN_VALUE;
            t.deliver(guess(cur, number, seq), new FakeEndpoint(cur));
            assertTrue(lastAck(t, seq).isAckOk(), "极值 seq 只是普通序号，应正常执行");
            t.deliver(guess(cur, number, seq), new FakeEndpoint(cur));
            assertEquals("重复请求，已确认", lastAck(t, seq).getContent(), "同一个极值 seq 重发要判重复");
        } finally {
            room.shutdown();
        }
    }

    @Test
    @DisplayName("心跳超时的玩家被 janitor 清理（无心跳即掉线）")
    void janitorRemovesSilentPlayers() throws Exception {
        FakeTransport t = new FakeTransport();
        GameRoom room = new GameRoom(t, GameRules.standard(), 200, 60);   // 200ms 无心跳即掉线
        t.setListener(room);
        room.start();
        try {
            t.deliver(join("甲"), new FakeEndpoint("甲"));
            t.deliver(join("乙"), new FakeEndpoint("乙"));
            assertEquals(2, room.getEngine().getPlayerCount());
            long deadline = System.currentTimeMillis() + 8000;
            while (room.getEngine().getPlayerCount() > 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
            }
            assertEquals(0, room.getEngine().getPlayerCount(), "长时间无心跳的玩家应被清理");
        } finally {
            room.shutdown();
        }
    }
}
