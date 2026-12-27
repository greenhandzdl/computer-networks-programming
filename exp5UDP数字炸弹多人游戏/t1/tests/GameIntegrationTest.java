import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import utils.game.GameEngine;
import utils.net.ClientTransport;
import utils.net.Translate;
import utils.net.TransportLimits;
import utils.protocol.GameMessage;
import utils.protocol.GameSnapshot;

/**
 * 实验五：集成测试（命令行运行，无需图形界面）。
 *
 * 在随机端口启动真实的 BombGameServer，用 UdpGameClient 模拟多名玩家走完整 UDP 流程，
 * 验证网络协议、游戏逻辑与状态同步的端到端正确性：
 *
 * 1. 三人完整对局：建房 → 其余两人加入 → 开始 → 按回合二分猜测 → 淘汰 → 决出赢家；
 *    校验最终统计、炸弹揭示时机（对局中绝不泄露）、赢家唯一性；
 * 2. 回合外猜测被拒绝（GUESS_ACK ackOk=false）；
 * 3. 重复报文（重发）只执行一次（服务器按 seq 去重）；
 * 4. 心跳超时清理：客户端静默后被判掉线移出；
 * 5. 对局中主动退出：剩余玩家立即获胜；
 * 6. 坏路径：端口被占用时启动失败、服务器未启动时客户端收发不崩；
 * 7. 服务器停止时主动广播 DISCONNECT，在线客户端不会卡在“已加入”；
 * 8. 非法输入：UDP 的坏数据报被丢弃、TCP 的坏帧只断该连接（两种传输规则不同，分开断言）。
 *
 * 多房间协议：每个场景都由第一个客户端 ROOM_CREATE 建房，拿到房间号后其余客户端
 * 带房间号 JOIN；自动开局与单人房解散被关闭（构造器传极大值），开局仍由 startNewGame() 显式驱动。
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

    private static class TestClient implements ClientTransport.Handler {
        final String name;
        final ClientTransport client;
        final BlockingQueue<GameMessage> queue = new LinkedBlockingQueue<>();
        final List<GameSnapshot> seenSnapshots = new CopyOnWriteArrayList<>();
        final AtomicReference<GameSnapshot> lastSnapshot = new AtomicReference<>();
        final CountDownLatch joinedLatch = new CountDownLatch(1);
        /** JOIN_OK 带回的房间号（新协议：房间内所有报文都带 room） */
        volatile String roomId;

        TestClient(String host, int port, String name) throws Exception {
            this.name = name;
            this.client = configure.newClientTransport(host, port);   // 由 configure.PROTOCOL 决定 UDP/TCP
            this.client.setMyName(name);
            this.client.setHandler(this);
            this.client.start();
        }

        @Override
        public void onMessage(GameMessage msg) {
            queue.add(msg);
            if (msg.getCommand() == GameMessage.Command.JOIN_OK) {
                roomId = msg.getRoom();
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

    /** 关掉自动开局与单人房解散：给一个极大的时间，房间生命周期完全由测试驱动 */
    private static final long DISABLED_MS = Long.MAX_VALUE / 4;

    private static BombGameServer startServer(long userTimeoutMs) throws Exception {
        // 端口 0 = 自动分配；autoStartMs / soloGraceMs 传极大值 → 只能手动 startNewGame()、单人房不解散
        BombGameServer server = new BombGameServer(0, userTimeoutMs, DISABLED_MS, DISABLED_MS);
        Thread t = new Thread(server::start, "test-server");
        t.setDaemon(true);
        t.start();
        if (!server.awaitStarted(5000)) {
            throw new IllegalStateException("服务器启动超时");
        }
        return server;
    }

    /** 建房：第一个客户端发 ROOM_CREATE（content = 房间名），服务器回 JOIN_OK 并带新房间号 */
    private static String createRoom(TestClient c, String roomName) throws InterruptedException {
        c.client.send(new GameMessage(GameMessage.Command.ROOM_CREATE, c.name, roomName));
        return c.awaitJoined(3000) ? c.roomId : null;
    }

    /** 加入已有房间：新协议下 JOIN 必须带房间号 */
    private static boolean joinRoom(TestClient c, String roomId) throws InterruptedException {
        c.client.send(new GameMessage(GameMessage.Command.JOIN, c.name, "").setRoom(roomId));
        return c.awaitJoined(3000);
    }

    // ==================== 场景 1：三人完整对局 ==================== 

    private static void testFullGame() throws Exception {
        System.out.println("场景 1：三人完整 UDP 对局（二分猜测直至决出赢家）");
        BombGameServer server = startServer(45000);
        int port = server.getBoundPort();
        Map<String, TestClient> clients = new LinkedHashMap<>();
        try {
            // 第一个客户端建房，其余客户端带房间号加入（新协议：JOIN 必须带 room）
            TestClient first = new TestClient("localhost", port, "玩家A");
            String roomId = createRoom(first, "集成测试房");
            check(roomId != null, "玩家A 建房成功（ROOM_CREATE → JOIN_OK，房间 " + roomId + "）");
            clients.put("玩家A", first);
            for (String name : new String[]{"玩家B", "玩家C"}) {
                TestClient c = new TestClient("localhost", port, name);
                check(joinRoom(c, roomId), name + " 加入成功（JOIN_OK）");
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
        BombGameServer server = startServer(45000);
        int port = server.getBoundPort();
        TestClient a = null, b = null;
        try {
            a = new TestClient("localhost", port, "A");
            b = new TestClient("localhost", port, "B");
            String roomId = createRoom(a, "回合测试房");
            joinRoom(b, roomId);
            server.startNewGame();

            // 等待双方都进入 PLAYING，并读出真实先手。
            // 先手按加入顺序决定（A 建房在前），但这里仍不写死，避免实现细节变化时误报。
            String first = null;
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline) {
                GameSnapshot sa = a.lastSnapshot.get();
                GameSnapshot sb = b.lastSnapshot.get();
                if (sa != null && sb != null
                        && sa.getPhase() == GameSnapshot.Phase.PLAYING
                        && sb.getPhase() == GameSnapshot.Phase.PLAYING
                        && sa.getCurrentPlayer() != null) {
                    first = sa.getCurrentPlayer();
                    break;
                }
                Thread.sleep(30);
            }
            TestClient onTurn = "B".equals(first) ? b : a;   // 真实先手
            TestClient offTurn = onTurn == a ? b : a;        // 非先手
            String onName = onTurn.name;
            String offName = offTurn.name;
            System.out.println("    先手玩家: " + first);

            // 场景 2：非先手玩家在别人的回合猜测 → 应被拒绝
            int seqOff = offTurn.client.nextSeq();
            offTurn.client.sendGuess(500, seqOff);
            GameMessage ackOff = offTurn.awaitAck(seqOff, 3000);
            check(ackOff != null && !ackOff.isAckOk(),
                    offName + " 回合外猜测被拒绝（ackOk=false）");
            check(ackOff != null && ackOff.getContent() != null && ackOff.getContent().contains("轮到你"),
                    "拒绝原因说明“还没轮到你”（实际: "
                            + (ackOff == null ? "无ACK" : ackOff.getContent()) + "）");

            // 场景 3：先手玩家同一 seq 的 GUESS 连发两次 → 只执行一次
            int seqOn = onTurn.client.nextSeq();
            onTurn.client.sendGuess(250, seqOn);
            onTurn.client.sendGuess(250, seqOn); // 模拟 UDP 重发/重复报文
            GameMessage ackOn = onTurn.awaitAck(seqOn, 3000);
            check(ackOn != null && ackOn.isAckOk(), onName + " 的猜测被正常处理");
            Thread.sleep(200); // 等待状态广播
            GameSnapshot s = onTurn.lastSnapshot.get();
            GameSnapshot.PlayerView pv = s == null ? null : s.findPlayer(onName);
            check(pv != null && pv.getGuessCount() == 1,
                    "重复报文只执行一次（" + onName + " 猜测次数 = 1，实际 "
                            + (pv == null ? -1 : pv.getGuessCount()) + "）");

            // 场景 3.5：已被排除的数字（超出收窄后的有效范围）必须被拒绝，而不是回复“太大/太小”
            if (s != null && s.getPhase() == GameSnapshot.Phase.PLAYING) {
                int low = s.getLowHint();
                int high = s.getHighHint();
                int outside = low > configure.RULES.minNumber ? low - 1 : high + 1;
                int seqOut = offTurn.client.nextSeq();
                offTurn.client.sendGuess(outside, seqOut);
                GameMessage ackOut = offTurn.awaitAck(seqOut, 3000);
                check(ackOut != null && !ackOut.isAckOk(),
                        "猜 " + outside + " 超出有效范围 " + low + "–" + high + "，被拒绝");
                check(ackOut != null && ackOut.getContent() != null
                                && ackOut.getContent().contains("超出"),
                        "拒绝原因说明超出范围（实际: "
                                + (ackOut == null ? "无ACK" : ackOut.getContent()) + "）");
            }
        } finally {
            if (a != null) a.close();
            if (b != null) b.close();
            server.stop();
        }
    }

    // ==================== 场景 4：心跳超时清理 ==================== 

    private static void testHeartbeatTimeout() throws Exception {
        System.out.println("场景 4：心跳超时掉线清理");
        // 超时 1.2s、房间 tick 0.5s：客户端静默后应很快被移出
        BombGameServer server = startServer(1200);
        int port = server.getBoundPort();
        TestClient c = null;
        try {
            c = new TestClient("localhost", port, "静默者");
            c.client.send(new GameMessage(GameMessage.Command.ROOM_CREATE, "静默者", "静默房"));
            check(c.awaitJoined(3000), "客户端建房并加入成功（ROOM_CREATE → JOIN_OK）");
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
        BombGameServer server = startServer(45000);
        int port = server.getBoundPort();
        TestClient a = null, b = null;
        try {
            a = new TestClient("localhost", port, "甲");
            b = new TestClient("localhost", port, "乙");
            String roomId = createRoom(a, "退出测试房");
            joinRoom(b, roomId);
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

    // ==================== 场景 6：坏路径 ==================== 

    private static void testBadPaths() throws Exception {
        System.out.println("场景 6：坏路径——端口被占用、服务器未启动");

        // 6.1 端口被占用：start() 必须抛 IllegalStateException，而不是静默失败或卡死
        //     占用方式与传输层有关：UDP 占 DatagramSocket，TCP 占 ServerSocket
        java.io.Closeable busy;
        int busyPort;
        if (configure.PROTOCOL == configure.Protocol.TCP) {
            java.net.ServerSocket ss = new java.net.ServerSocket(0);
            busy = ss;
            busyPort = ss.getLocalPort();
        } else {
            java.net.DatagramSocket ds = new java.net.DatagramSocket(0);
            busy = ds;
            busyPort = ds.getLocalPort();
        }
        BombGameServer dup = new BombGameServer(busyPort);
        boolean threw = false;
        try {
            dup.start();
        } catch (IllegalStateException e) {
            threw = true;
        } finally {
            try {
                busy.close();
            } catch (Exception ignore) {
            }
        }
        check(threw, "端口被占用时 start() 抛 IllegalStateException");
        check(!dup.isRunning(), "绑定失败后服务器未进入运行态");

        // 6.2 连到没人监听的端口：UDP 静默等待，TCP 立即失败——两者都不能让进程崩溃
        int deadPort;
        try (java.net.ServerSocket probe = new java.net.ServerSocket(0)) {
            deadPort = probe.getLocalPort();
        }   // 关闭后该端口无人监听
        ClientTransport dead = null;
        boolean clean = true;
        boolean fastFail = false;
        try {
            dead = configure.newClientTransport("127.0.0.1", deadPort);
            dead.setMyName("孤岛");
            dead.start();
            dead.send(new GameMessage(GameMessage.Command.JOIN, "孤岛", ""));
            Thread.sleep(300);          // 没有任何回应，接收线程也不应崩溃
        } catch (Exception e) {
            fastFail = true;            // TCP 预期在此快速失败
        } finally {
            try {
                if (dead != null) {
                    dead.close();
                    dead.close();       // 幂等：重复关闭不抛异常
                }
            } catch (Exception e) {
                clean = false;
            }
        }
        check(clean, "服务器未启动时客户端可安全创建/关闭（" + configure.PROTOCOL
                + (fastFail ? "，立即失败" : "，静默等待") + "）");
    }

    // ==================== 场景 7：服务器停止时通知客户端 ==================== 

    private static void testServerStopNotifiesClients() throws Exception {
        System.out.println("场景 7：服务器停止 → 主动通知在线客户端");
        BombGameServer server = startServer(45000);
        int port = server.getBoundPort();
        TestClient a = null, b = null;
        try {
            a = new TestClient("localhost", port, "甲");
            b = new TestClient("localhost", port, "乙");
            String roomId = createRoom(a, "停服测试房");
            check(roomId != null && joinRoom(b, roomId), "两名客户端加入成功（甲建房，乙加入）");

            server.stop();   // 停止前应广播 DISCONNECT

            GameMessage d = a.awaitCommand(GameMessage.Command.DISCONNECT, 3000);
            check(d != null, "客户端收到 DISCONNECT 通知");
            check(d != null && "server".equals(d.getSender()), "通知来自服务器");
        } finally {
            if (a != null) a.close();
            if (b != null) b.close();
            server.stop();
        }
    }

    // ==================== 场景 8：非法输入（两种传输的规则不一样） ====================

    /**
     * UDP 与 TCP 对坏输入的处理机制完全不同，必须分开测：
     *
     * - UDP 没有连接：坏数据报（超大 / 空 / 垃圾 / 半截）只能在收包处丢弃，
     *   丢弃之后服务器必须照常服务；
     * - TCP 有连接与分帧：坏帧（长度 0、负数、超过 8MB、负载不是对象、半帧后断开）
     *   只能断掉“这一条连接”，其他客户端与服务器本身都不受影响。
     *
     * 每个注入点后面都跟一次“正常客户端还能收到状态”的探针，确保不是“看起来没崩”而已。
     */
    private static void testIllegalFrames() throws Exception {
        System.out.println("场景 8：非法输入（" + configure.PROTOCOL + " 的处理方式不同）");
        BombGameServer server = startServer(45000);
        int port = server.getBoundPort();
        TestClient good = null;
        try {
            good = new TestClient("localhost", port, "正常玩家");
            String roomId = createRoom(good, "非法输入房");
            check(roomId != null, "正常玩家建房成功（用它当“服务器还活着”的探针）");

            if (configure.PROTOCOL == configure.Protocol.TCP) {
                // 帧长度非法：0、负数、超过 8MB。都不能照着长度分配内存，只能断开该连接
                check(tcpBadFrameClosesConnection(port, 0), "TCP 帧长度 0 → 服务器关闭该连接");
                check(probeAlive(good), "TCP 坏帧之后，正常客户端仍能收到状态");
                check(tcpBadFrameClosesConnection(port, -1), "TCP 帧长度 -1 → 服务器关闭该连接");
                check(probeAlive(good), "TCP 负数帧长之后，正常客户端仍能收到状态");
                check(tcpBadFrameClosesConnection(port, TransportLimits.MAX_FRAME_BYTES + 1),
                        "TCP 帧长度超过上限（8MB+1）→ 关闭该连接，不按谎报长度分配内存");
                check(probeAlive(good), "TCP 超限帧长之后，正常客户端仍能收到状态");

                // 长度合法但负载是随机字节：反序列化失败，同样只断这一条
                check(tcpBadPayloadClosesConnection(port), "TCP 负载是随机字节 → 只断该连接");
                check(probeAlive(good), "TCP 垃圾负载之后，正常客户端仍能收到状态");

                // 只发半个帧就断开：读线程遇到 EOF 正常退出，服务器还要能接新连接
                check(tcpHalfFrameThenClose(port), "TCP 半帧后断开 → 服务器不崩，新连接仍能正常收发");
                check(probeAlive(good), "TCP 半帧断开之后，正常客户端仍能收到状态");
            } else {
                // 超过 8192 字节的数据报：整包丢弃（UDP 大包会被分片，截断后反序列化失败）
                check(udpSendRaw(port, new byte[TransportLimits.MAX_DATAGRAM_BYTES + 1000]),
                        "UDP 超大报文（9192 字节）已发出");
                check(probeAlive(good), "UDP 超大报文之后，服务器仍正常（坏包被丢弃）");

                // 空数据报：没有可反序列化的内容
                check(udpSendRaw(port, new byte[0]), "UDP 空数据报已发出");
                check(probeAlive(good), "UDP 空数据报之后，服务器仍正常");

                // 随机垃圾字节：反序列化必然失败
                byte[] junk = new byte[200];
                new java.util.Random(20261227L).nextBytes(junk);
                check(udpSendRaw(port, junk), "UDP 随机垃圾报文已发出");
                check(probeAlive(good), "UDP 垃圾报文之后，服务器仍正常");

                // 半截的合法报文：长度对、内容被截断
                byte[] full = utils.net.Translate.toBytes(
                        new GameMessage(GameMessage.Command.JOIN, "幽灵", "").setRoom(roomId));
                byte[] half = java.util.Arrays.copyOf(full, full.length / 2);
                check(udpSendRaw(port, half), "UDP 半截报文已发出");
                check(probeAlive(good), "UDP 半截报文之后，服务器仍正常");
            }
        } finally {
            if (good != null) {
                good.close();
            }
            server.stop();
        }
    }

    /** 服务器是否还活着：清掉旧报文后让正常客户端请求一次状态，能收到就算活着 */
    private static boolean probeAlive(TestClient good) throws InterruptedException {
        // UDP 本身可能丢包，探针允许重发一次；这里验证的是“服务器还活着”，不是“链路不丢包”
        for (int attempt = 0; attempt < 2; attempt++) {
            while (good.queue.poll() != null) {
                // 丢掉历史报文，避免“收到上一条 STATE”冒充这次探针成功
            }
            good.client.send(new GameMessage(GameMessage.Command.STATE_REQUEST, good.name, ""));
            if (good.awaitCommand(GameMessage.Command.STATE, 3000) != null) {
                return true;
            }
        }
        return false;
    }

    /** TCP：只写 4 字节的非法长度（不写负载），服务器应当立刻关闭这条连接 */
    private static boolean tcpBadFrameClosesConnection(int port, int declaredLen) throws Exception {
        try (java.net.Socket s = new java.net.Socket("localhost", port)) {
            s.setSoTimeout(2000);
            java.io.DataOutputStream out = new java.io.DataOutputStream(
                    new java.io.BufferedOutputStream(s.getOutputStream()));
            out.writeInt(declaredLen);
            out.flush();
            try {
                return s.getInputStream().read() < 0;   // 服务器主动关闭 → 读到 EOF
            } catch (java.io.IOException e) {
                return true;                            // 被重置也算关闭
            }
        }
    }

    /** TCP：长度合法、负载不是序列化对象 → 反序列化失败，只断这一条连接 */
    private static boolean tcpBadPayloadClosesConnection(int port) throws Exception {
        byte[] junk = new byte[64];
        new java.util.Random(20261227L).nextBytes(junk);
        try (java.net.Socket s = new java.net.Socket("localhost", port)) {
            s.setSoTimeout(2000);
            java.io.DataOutputStream out = new java.io.DataOutputStream(
                    new java.io.BufferedOutputStream(s.getOutputStream()));
            out.writeInt(junk.length);
            out.write(junk);
            out.flush();
            try {
                return s.getInputStream().read() < 0;
            } catch (java.io.IOException e) {
                return true;
            }
        }
    }

    /** TCP：声明 100 字节只给 10 字节就断开 → 服务器读到 EOF 后清理，并且还能接新连接 */
    private static boolean tcpHalfFrameThenClose(int port) throws Exception {
        try (java.net.Socket s = new java.net.Socket("localhost", port)) {
            java.io.DataOutputStream out = new java.io.DataOutputStream(
                    new java.io.BufferedOutputStream(s.getOutputStream()));
            out.writeInt(100);
            out.write(new byte[10]);
            out.flush();
        }
        Thread.sleep(200);
        return tcpRawRoundTrip(port);
    }

    /** TCP：用原始 socket 发一帧合法报文，能按同样的分帧收到回包就说明收发正常 */
    private static boolean tcpRawRoundTrip(int port) throws Exception {
        try (java.net.Socket s = new java.net.Socket("localhost", port)) {
            s.setSoTimeout(3000);
            GameMessage msg = new GameMessage(GameMessage.Command.ROOM_LIST_REQUEST, "原始连接", "");
            byte[] payload = utils.net.Translate.toBytes(msg);
            java.io.DataOutputStream out = new java.io.DataOutputStream(
                    new java.io.BufferedOutputStream(s.getOutputStream()));
            out.writeInt(payload.length);
            out.write(payload);
            out.flush();

            java.io.DataInputStream in = new java.io.DataInputStream(
                    new java.io.BufferedInputStream(s.getInputStream()));
            int len = in.readInt();
            if (len <= 0) {
                return false;
            }
            byte[] back = new byte[len];
            in.readFully(back);
            Object o = utils.net.Translate.fromBytes(back);
            return o instanceof GameMessage && ((GameMessage) o).getCommand() == GameMessage.Command.ROOM_LIST;
        }
    }

    /** UDP：直接往服务器端口丢一个数据报（超大、空、垃圾、半截都用这个） */
    private static boolean udpSendRaw(int port, byte[] payload) throws Exception {
        try (java.net.DatagramSocket raw = new java.net.DatagramSocket()) {
            raw.send(new java.net.DatagramPacket(payload, payload.length,
                    java.net.InetAddress.getByName("localhost"), port));
            return true;
        }
    }

    // ==================== 入口 ==================== 

    public static void main(String[] args) throws Exception {
        System.out.println("========== 数字炸弹 集成测试（UDP / TCP 各跑一遍） ==========");
        int totalPassed = 0;
        int totalFailed = 0;
        for (configure.Protocol p : configure.Protocol.values()) {
            configure.PROTOCOL = p;          // 切换传输层：逻辑与测试代码完全不变
            passed = 0;
            failed = 0;
            System.out.println();
            System.out.println("########## 传输层：" + p + " ##########");
            testFullGame();
            testTurnAndDedup();
            testHeartbeatTimeout();
            testLeaveWins();
            testBadPaths();
            testServerStopNotifiesClients();
            testIllegalFrames();
            System.out.println("  " + p + " 小结：通过 " + passed + "  失败 " + failed);
            totalPassed += passed;
            totalFailed += failed;
        }
        System.out.println();
        System.out.println("GameIntegrationTest: 通过 " + totalPassed + "  失败 " + totalFailed);
        System.exit(totalFailed == 0 ? 0 : 1);
    }
}
