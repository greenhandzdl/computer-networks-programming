import util.GameMessage;
import util.GameSnapshot;
import util.UdpGameClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 实验五：集成测试（命令行运行，无需图形界面）。
 *
 * 在随机端口启动真实的 BombGameServer，用 UdpGameClient 模拟多名玩家走完整 UDP 流程，
 * 验证网络协议、游戏逻辑与状态同步的端到端正确性：
 *
 * 1. 三人完整对局：加入 → 开始 → 按回合二分猜测 → 淘汰 → 决出赢家；
 *    校验最终统计、炸弹揭示时机（对局中绝不泄露）、赢家唯一性；
 * 2. 回合外猜测被拒绝（GUESS_ACK ackOk=false）；
 * 3. 重复报文（重发）只执行一次（服务器按 seq 去重）；
 * 4. 心跳超时清理：客户端静默后被判掉线移出；
 * 5. 对局中主动退出：剩余玩家立即获胜。
 *
 * 运行：python3 run.py 选择本测试，或 java -cp outs/exp5 GameIntegrationTest
 */
public class GameIntegrationTest {

    private static int passed = 0;
    private static int failed = 0;

    private static void check(boolean cond, String name) {
        if (cond) {
            passed++;
            System.out.println("  [OK] " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] " + name);
        }
    }

    // ==================== 测试客户端包装 ==================== 

    private static class TestClient implements UdpGameClient.Handler {
        final String name;
        final UdpGameClient client;
        final BlockingQueue<GameMessage> queue = new LinkedBlockingQueue<>();
        final List<GameSnapshot> seenSnapshots = new CopyOnWriteArrayList<>();
        final AtomicReference<GameSnapshot> lastSnapshot = new AtomicReference<>();
        final CountDownLatch joinedLatch = new CountDownLatch(1);

        TestClient(String host, int port, String name) throws Exception {
            this.name = name;
            this.client = new UdpGameClient(host, port);
            this.client.setMyName(name);
            this.client.setHandler(this);
            this.client.start();
        }

        @Override
        public void onMessage(GameMessage msg) {
            queue.add(msg);
            if (msg.getCommand() == GameMessage.Command.JOIN_OK) {
                joinedLatch.countDown();
            }
            if ((msg.getCommand() == GameMessage.Command.STATE
                    || msg.getCommand() == GameMessage.Command.GAME_OVER)
                    && msg.getSnapshot() != null) {
                seenSnapshots.add(msg.getSnapshot());
                lastSnapshot.set(msg.getSnapshot());
            }
        }

        /** 等待加入成功 */
        boolean awaitJoined(long timeoutMs) throws InterruptedException {
            return joinedLatch.await(timeoutMs, TimeUnit.MILLISECONDS);
        }

        /** 从消息队列中等待指定命令的报文（丢弃其它报文） */
        GameMessage awaitCommand(GameMessage.Command cmd, long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                GameMessage m = queue.poll(100, TimeUnit.MILLISECONDS);
                if (m != null && m.getCommand() == cmd) {
                    return m;
                }
            }
            return null;
        }

        /** 等待携带指定 seq 的 GUESS_ACK */
        GameMessage awaitAck(int seq, long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                GameMessage m = queue.poll(100, TimeUnit.MILLISECONDS);
                if (m != null && m.getCommand() == GameMessage.Command.GUESS_ACK
                        && m.getSeq() == seq) {
                    return m;
                }
            }
            return null;
        }

        void close() {
            client.close();
        }
    }

    private static BombGameServer startServer(long userTimeoutMs, long janitorIntervalMs) throws Exception {
        BombGameServer server = new BombGameServer(0, userTimeoutMs, janitorIntervalMs); // 端口 0 = 自动分配
        Thread t = new Thread(server::start, "test-server");
        t.setDaemon(true);
        t.start();
        if (!server.awaitStarted(5000)) {
            throw new IllegalStateException("服务器启动超时");
        }
        return server;
    }

    // ==================== 场景 1：三人完整对局 ==================== 

    private static void testFullGame() throws Exception {
        System.out.println("场景 1：三人完整 UDP 对局（二分猜测直至决出赢家）");
        BombGameServer server = startServer(45000, 10000);
        int port = server.getBoundPort();
        Map<String, TestClient> clients = new LinkedHashMap<>();
        try {
            for (String name : new String[]{"玩家A", "玩家B", "玩家C"}) {
                TestClient c = new TestClient("localhost", port, name);
                c.client.send(new GameMessage(GameMessage.Command.JOIN, name, ""));
                check(c.awaitJoined(3000), name + " 加入成功（JOIN_OK）");
                clients.put(name, c);
            }

            check(server.startNewGame(), "服务器开始新一局");

            // 按回合驱动：当前玩家在其公开范围 [low, hi] 内取中点猜测（避开炸弹以延长对局）
            long deadline = System.currentTimeMillis() + 60000;
            boolean finished = false;
            boolean ackProblem = false;
            while (System.currentTimeMillis() < deadline && !finished) {
                GameSnapshot s = clients.get("玩家A").lastSnapshot.get();
                if (s == null) {
                    Thread.sleep(30);
                    continue;
                }
                if (s.getPhase() == GameSnapshot.Phase.OVER) {
                    finished = true;
                    break;
                }
                if (s.getPhase() != GameSnapshot.Phase.PLAYING || s.getCurrentPlayer() == null) {
                    Thread.sleep(30);
                    continue;
                }
                TestClient cur = clients.get(s.getCurrentPlayer());
                if (cur == null) {
                    Thread.sleep(30);
                    continue;
                }
                int lo = s.getLowHint();
                int hi = s.getHighHint();
                int guess = (lo + hi) / 2; // 二分：最多 ~10 次即可锁定炸弹
                if (guess < lo) guess = lo;
                if (guess > hi) guess = hi;
                int seq = cur.client.nextSeq();
                cur.client.sendGuess(guess, seq);
                GameMessage ack = cur.awaitAck(seq, 3000);
                if (ack == null || !ack.isAckOk()) {
                    ackProblem = true;
                    break;
                }
                // 状态屏障：等待广播快照反映本次猜测，避免基于过期快照重复驱动同一玩家
                long stateDeadline = System.currentTimeMillis() + 3000;
                while (System.currentTimeMillis() < stateDeadline) {
                    GameSnapshot ns = clients.get("玩家A").lastSnapshot.get();
                    if (ns != null && (ns.getPhase() == GameSnapshot.Phase.OVER
                            || (cur.name.equals(ns.getLastGuesser())
                                && ns.getLastNumber() != null
                                && ns.getLastNumber() == guess))) {
                        break;
                    }
                    Thread.sleep(20);
                }
            }

            check(!ackProblem, "所有猜测均收到成功 ACK（UDP 可靠化收发正常）");
            check(finished, "对局在时限内正常结束");

            GameSnapshot finalSnapshot = clients.get("玩家A").lastSnapshot.get();
            if (finalSnapshot != null) {
                check(finalSnapshot.getPhase() == GameSnapshot.Phase.OVER, "最终阶段为 OVER");
                check(finalSnapshot.getWinner() != null, "决出唯一赢家: " + finalSnapshot.getWinner());
                check(finalSnapshot.getBomb() != null
                        && finalSnapshot.getBomb() >= 1 && finalSnapshot.getBomb() <= 1000,
                        "结束后炸弹公开且在 1–1000 内: " + finalSnapshot.getBomb());
                int aliveCount = 0;
                int totalGuesses = 0;
                boolean eliminatedAllGuessed = true;
                for (GameSnapshot.PlayerView v : finalSnapshot.getPlayers()) {
                    if (v.isAlive()) aliveCount++;
                    totalGuesses += v.getGuessCount();
                    if (!v.isAlive() && v.getGuessCount() < 1) eliminatedAllGuessed = false;
                }
                check(aliveCount == 1, "只剩 1 名存活玩家");
                check(eliminatedAllGuessed, "每名被淘汰玩家至少有 1 次猜测记录");
                check(totalGuesses >= 3, "猜测总次数统计正确（共 " + totalGuesses + " 次）");

                boolean leaked = false;
                for (GameSnapshot s : clients.get("玩家A").seenSnapshots) {
                    if (s.getPhase() == GameSnapshot.Phase.PLAYING && s.getBomb() != null) {
                        leaked = true;
                        break;
                    }
                }
                check(!leaked, "对局进行中所有广播快照均未泄露炸弹数字");
            } else {
                check(false, "未收到最终状态快照");
            }
        } finally {
            for (TestClient c : clients.values()) c.close();
            server.stop();
        }
    }

    // ==================== 场景 2+3：回合外拒绝与重复报文去重 ==================== 

    private static void testTurnAndDedup() throws Exception {
        System.out.println("场景 2/3：回合外猜测被拒 + 重复报文去重");
        BombGameServer server = startServer(45000, 10000);
        int port = server.getBoundPort();
        TestClient a = null, b = null;
        try {
            a = new TestClient("localhost", port, "A");
            b = new TestClient("localhost", port, "B");
            a.client.send(new GameMessage(GameMessage.Command.JOIN, "A", ""));
            b.client.send(new GameMessage(GameMessage.Command.JOIN, "B", ""));
            a.awaitJoined(3000);
            b.awaitJoined(3000);
            server.startNewGame();

            // 等待双方都收到“对局已开始、轮到 A”的状态广播（确保 B 猜测时服务器已处于 PLAYING）
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline) {
                GameSnapshot sa = a.lastSnapshot.get();
                GameSnapshot sb = b.lastSnapshot.get();
                if (sa != null && sb != null
                        && sa.getPhase() == GameSnapshot.Phase.PLAYING
                        && sb.getPhase() == GameSnapshot.Phase.PLAYING
                        && "A".equals(sa.getCurrentPlayer())) {
                    break;
                }
                Thread.sleep(30);
            }

            // 场景 2：B 在 A 的回合猜测 → 应被拒绝
            int seqB = b.client.nextSeq();
            b.client.sendGuess(500, seqB);
            GameMessage ackB = b.awaitAck(seqB, 3000);
            check(ackB != null && !ackB.isAckOk(), "回合外猜测被拒绝（ackOk=false）");
            check(ackB != null && ackB.getContent() != null && ackB.getContent().contains("轮到你"),
                    "拒绝原因说明“还没轮到你”（实际: "
                            + (ackB == null ? "无ACK" : ackB.getContent()) + "）");

            // 场景 3：A 同一 seq 的 GUESS 连发两次 → 只执行一次
            int seqA = a.client.nextSeq();
            a.client.sendGuess(250, seqA);
            a.client.sendGuess(250, seqA); // 模拟 UDP 重发/重复报文
            GameMessage ackA = a.awaitAck(seqA, 3000);
            check(ackA != null && ackA.isAckOk(), "A 的猜测被正常处理");
            Thread.sleep(200); // 等待状态广播
            GameSnapshot s = a.lastSnapshot.get();
            GameSnapshot.PlayerView av = s == null ? null : s.findPlayer("A");
            check(av != null && av.getGuessCount() == 1,
                    "重复报文只执行一次（A 猜测次数 = 1，实际 " + (av == null ? -1 : av.getGuessCount()) + "）");
        } finally {
            if (a != null) a.close();
            if (b != null) b.close();
            server.stop();
        }
    }

    // ==================== 场景 4：心跳超时清理 ==================== 

    private static void testHeartbeatTimeout() throws Exception {
        System.out.println("场景 4：心跳超时掉线清理");
        // 超时 1.2s、清理间隔 0.3s：客户端静默后应很快被移出
        BombGameServer server = startServer(1200, 300);
        int port = server.getBoundPort();
        TestClient c = null;
        try {
            c = new TestClient("localhost", port, "静默者");
            c.client.send(new GameMessage(GameMessage.Command.JOIN, "静默者", ""));
            check(c.awaitJoined(3000), "客户端加入成功");
            long deadline = System.currentTimeMillis() + 2000;
            while (System.currentTimeMillis() < deadline
                    && !server.getPlayerNames().contains("静默者")) {
                Thread.sleep(50);
            }
            check(server.getPlayerNames().contains("静默者"), "服务器已记录该玩家");
            c.close(); // 直接断开（不发 LEAVE，也不发心跳）

            deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline
                    && server.getPlayerNames().contains("静默者")) {
                Thread.sleep(100);
            }
            check(!server.getPlayerNames().contains("静默者"),
                    "超时后被清理线程自动移出");
        } finally {
            if (c != null) c.close();
            server.stop();
        }
    }

    // ==================== 场景 5：对局中退出，剩余玩家获胜 ==================== 

    private static void testLeaveWins() throws Exception {
        System.out.println("场景 5：对局中主动退出 → 剩余玩家立即获胜");
        BombGameServer server = startServer(45000, 10000);
        int port = server.getBoundPort();
        TestClient a = null, b = null;
        try {
            a = new TestClient("localhost", port, "甲");
            b = new TestClient("localhost", port, "乙");
            a.client.send(new GameMessage(GameMessage.Command.JOIN, "甲", ""));
            b.client.send(new GameMessage(GameMessage.Command.JOIN, "乙", ""));
            a.awaitJoined(3000);
            b.awaitJoined(3000);
            server.startNewGame();

            a.client.send(new GameMessage(GameMessage.Command.LEAVE, "甲", ""));

            GameMessage over = b.awaitCommand(GameMessage.Command.GAME_OVER, 3000);
            check(over != null, "乙收到 GAME_OVER 广播");
            check(over != null && over.getSnapshot() != null
                    && "乙".equals(over.getSnapshot().getWinner()),
                    "甲退出后乙自动获胜");
            check(over != null && over.getSnapshot() != null
                    && over.getSnapshot().getPhase() == GameSnapshot.Phase.OVER,
                    "状态阶段变为 OVER");
        } finally {
            if (a != null) a.close();
            if (b != null) b.close();
            server.stop();
        }
    }

    // ==================== 入口 ==================== 

    public static void main(String[] args) throws Exception {
        System.out.println("========== 数字炸弹 UDP 集成测试 ==========");
        testFullGame();
        testTurnAndDedup();
        testHeartbeatTimeout();
        testLeaveWins();
        System.out.println();
        System.out.println("GameIntegrationTest: 通过 " + passed + "  失败 " + failed);
        System.exit(failed == 0 ? 0 : 1);
    }
}
