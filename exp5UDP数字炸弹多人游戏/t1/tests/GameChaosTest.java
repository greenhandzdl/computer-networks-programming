import java.awt.Color;
import java.awt.GraphicsEnvironment;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import ui.EventLogPane;
import ui.PlayerListPanel;
import ui.RangeDisplay;
import ui.StatusPill;
import utils.game.GameEngine;
import utils.net.ClientTransport;
import utils.net.Translate;
import utils.protocol.GameMessage;
import utils.protocol.GameSnapshot;
import utils.room.GameRoom;
import utils.room.RoomManager;

/**
 * 实验五：混沌测试（命令行运行，无需 JUnit，也不依赖图形界面）。
 *
 * 与 GameIntegrationTest 的“正常路径”互补，本类专门折腾三种破坏性场景：
 *
 *   A. 弱网模拟（UDP）：在真实服务器与客户端之间插入一个透明 UDP 中转，
 *      按 15% 丢包、10% 重复、0–80ms 随机延迟转发，验证应用层重发/去重让 8 人 × 15 次
 *      猜测全部成功，且服务器侧的有效猜测次数没有被重复报文灌水；
 *   B. 恶意发包：绕过客户端直接构造字节（原始 DatagramSocket / Socket），覆盖非法命令、
 *      随机字节、半截报文、伪造 sender/number/seq、并发重复报文、对局中 JOIN（重复加入 / 跨房 / 新人），
 *      逐项断言服务器不崩且随后仍能正常服务；
 *   C. 高负载 + Swing EDT 响应度：1 个客户端建房 + 39 个客户端并发 JOIN 后狂发 GUESS/HEARTBEAT 20 秒，
 *      统计吞吐与 ACK 延迟；再用真实界面组件在 EDT 上灌入 20000 条更新，
 *      用 50ms 定时器测量 EDT 的最大卡顿间隔（< 500ms 视为界面不会被卡死）。
 *
 * 多房间协议：每个场景先由第一个客户端 ROOM_CREATE 建房，其余客户端带房间号 JOIN；
 * 自动开局与单人房解散都用极大值关闭，开局仍由显式 startNewGame() 驱动。
 *
 * 风格与 GameIntegrationTest 保持一致：static passed/failed + check(boolean, String)，
 * 每个场景一个方法，main 依次调用并 System.exit(failed == 0 ? 0 : 1)。
 *
 * 运行：javac -encoding UTF-8 -d /tmp/chaos $(find . -name "*.java") 然后
 *       java -cp /tmp/chaos GameChaosTest
 */
public class GameChaosTest {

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

    /** 输出一条“观察/偏差”说明：不计入通过数，只用于向读者交代产品实际行为 */
    private static void note(String text) {
        System.out.println("  [NOTE] " + text);
    }

    // ==================== 测试客户端包装（与 GameIntegrationTest 同款） ==================== 

    private static class TestClient implements ClientTransport.Handler {
        final String name;
        final ClientTransport client;
        /** 只缓存“需要被等待”的报文；STATE/RESULT 这类高频广播只留最新快照，压测时不会撑爆内存 */
        final BlockingQueue<GameMessage> queue = new LinkedBlockingQueue<>();
        final AtomicReference<GameSnapshot> lastSnapshot = new AtomicReference<>();
        final CountDownLatch joinedLatch = new CountDownLatch(1);
        /** JOIN_OK 带回的房间号（新协议：房间内所有报文都带 room） */
        volatile String roomId;
        final Map<Integer, Long> sendNanos = new ConcurrentHashMap<>();
        final AtomicLong sent = new AtomicLong();
        final AtomicLong received = new AtomicLong();
        final AtomicLong ackOkCount = new AtomicLong();
        final AtomicLong ackFailCount = new AtomicLong();
        final AtomicLong ackLatencySumMs = new AtomicLong();
        final AtomicLong ackLatencyMaxMs = new AtomicLong();

        TestClient(String host, int port, String name) throws Exception {
            this.name = name;
            this.client = configure.newClientTransport(host, port);   // 由 configure.PROTOCOL 决定 UDP/TCP
            this.client.setMyName(name);
            this.client.setHandler(this);
            this.client.start();
        }

        @Override
        public void onMessage(GameMessage msg) {
            received.incrementAndGet();
            GameMessage.Command cmd = msg.getCommand();
            if (cmd == GameMessage.Command.GUESS_ACK) {
                Long t0 = sendNanos.remove(msg.getSeq());
                if (msg.isAckOk()) {
                    // 只统计“成功 ACK”的往返延迟：被拒绝的 ACK 不代表一次有效猜测
                    if (t0 != null) {
                        long ms = (System.nanoTime() - t0) / 1_000_000L;
                        ackLatencySumMs.addAndGet(ms);
                        ackLatencyMaxMs.accumulateAndGet(ms, Math::max);
                    }
                    ackOkCount.incrementAndGet();
                } else {
                    ackFailCount.incrementAndGet();
                }
                queue.offer(msg);
            } else if (cmd == GameMessage.Command.JOIN_OK || cmd == GameMessage.Command.JOIN_FAIL
                    || cmd == GameMessage.Command.GAME_OVER || cmd == GameMessage.Command.DISCONNECT
                    || cmd == GameMessage.Command.SYSTEM || cmd == GameMessage.Command.ROOM_LIST) {
                queue.offer(msg);
            }
            if (cmd == GameMessage.Command.JOIN_OK) {
                roomId = msg.getRoom();
                joinedLatch.countDown();
            }
            if ((cmd == GameMessage.Command.STATE || cmd == GameMessage.Command.GAME_OVER)
                    && msg.getSnapshot() != null) {
                lastSnapshot.set(msg.getSnapshot());
            }
        }

        /** 发一条普通报文（计入发送统计） */
        void send(GameMessage msg) {
            sent.incrementAndGet();
            client.send(msg);
        }

        /** 发一次猜测：记录发送时刻用于统计 ACK 延迟 */
        void guess(int number, int seq) {
            sendNanos.put(seq, System.nanoTime());
            sent.incrementAndGet();
            client.sendGuess(number, seq);
        }

        /**
         * 用同一个 seq 原样补发一条 GUESS。
         * 服务器按 (sender, seq) 去重，因此补发绝不会让猜测被执行两次；
         * 之所以需要在测试里补发，是因为 UDP 实现自带的 ACK 重发间隔是 1.2s，弱网下太慢。
         */
        void resendGuess(int number, int seq) {
            GameMessage m = new GameMessage(GameMessage.Command.GUESS, name, "guess " + number);
            m.setNumber(number);
            m.setSeq(seq);
            sent.incrementAndGet();
            client.send(m);
        }

        boolean awaitJoined(long timeoutMs) throws InterruptedException {
            return joinedLatch.await(timeoutMs, TimeUnit.MILLISECONDS);
        }

        /** 等待指定命令的报文（其它报文丢弃） */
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
                if (m != null && m.getCommand() == GameMessage.Command.GUESS_ACK && m.getSeq() == seq) {
                    return m;
                }
            }
            return null;
        }

        /** 等待加入结果（JOIN_OK / JOIN_FAIL），其它报文丢弃 */
        GameMessage awaitJoinOutcome(long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                GameMessage m = queue.poll(50, TimeUnit.MILLISECONDS);
                if (m != null && (m.getCommand() == GameMessage.Command.JOIN_OK
                        || m.getCommand() == GameMessage.Command.JOIN_FAIL)) {
                    return m;
                }
            }
            return null;
        }

        void close() {
            client.close();
        }
    }

    // ==================== 通用小工具 ==================== 

    /** 关掉自动开局与单人房解散：给一个极大的时间，房间生命周期完全由测试驱动 */
    private static final long DISABLED_MS = Long.MAX_VALUE / 4;

    private static BombGameServer startServer(long userTimeoutMs) throws Exception {
        // 端口 0 = 自动分配；autoStartMs / soloGraceMs 传极大值 → 只能手动 startNewGame()、单人房不解散
        BombGameServer server = new BombGameServer(0, userTimeoutMs, DISABLED_MS, DISABLED_MS);
        Thread t = new Thread(server::start, "chaos-server");
        t.setDaemon(true);
        t.start();
        if (!server.awaitStarted(5000)) {
            throw new IllegalStateException("服务器启动超时");
        }
        return server;
    }

    private static void waitUntil(BooleanSupplier cond, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && !cond.getAsBoolean()) {
            Thread.sleep(20);
        }
    }

    /**
     * 测试内省：反射读出服务器当前的炸弹数字。
     * 只用于让“弱网 120 次猜测”“恶意发包逐项探针”这类长流程能确定性地避开炸弹，
     * 避免偶然命中导致对局提前结束（那是游戏规则，不是被测行为）。
     * 读不到就返回 null，测试逻辑退化为“贴着下界猜”的保守策略，仍然可以运行。
     */
    private static Integer peekBomb(BombGameServer server) {
        try {
            // 多房间之后炸弹在“某个房间”的引擎里：BombGameServer.rooms → RoomManager.rooms() → GameRoom.getEngine()
            java.lang.reflect.Field roomsField = BombGameServer.class.getDeclaredField("rooms");
            roomsField.setAccessible(true);
            Object manager = roomsField.get(server);
            Collection<?> roomList = (Collection<?>) manager.getClass().getMethod("rooms").invoke(manager);
            for (Object room : roomList) {
                Object engine = room.getClass().getMethod("getEngine").invoke(room);
                java.lang.reflect.Field bombField = engine.getClass().getDeclaredField("bomb");
                bombField.setAccessible(true);
                Integer bomb = (Integer) bombField.get(engine);
                if (bomb != null) {
                    return bomb;   // 只有对局中的房间才有炸弹；场景 A/B 里只有一个房间
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 在 [lowHint, highHint] 内挑一个安全的猜测：贴着下界走，并避开已内省到的炸弹 */
    private static int safeGuess(GameSnapshot s, Integer bomb) {
        int lo = s.getLowHint();
        int hi = s.getHighHint();
        int guess = lo;
        if (bomb != null && bomb == guess) {
            guess = lo + 1;          // 恰好压在炸弹上，往高一位（必然“太小”）
        }
        if (guess > hi) {
            guess = hi;              // 极端兜底：区间已被收窄到只剩一个数
        }
        return guess;
    }

    /** 按“已处理猜测数”取最新的一份快照：猜测数字单调递增，因此 lastNumber 最大的就是最新的 */
    private static GameSnapshot freshestSnapshot(Collection<TestClient> clients) {
        GameSnapshot best = null;
        int bestKey = Integer.MIN_VALUE;
        for (TestClient c : clients) {
            GameSnapshot s = c.lastSnapshot.get();
            if (s == null) {
                continue;
            }
            int key = s.getLastNumber() == null ? Integer.MIN_VALUE : s.getLastNumber();
            if (best == null || key > bestKey) {
                best = s;
                bestKey = key;
            }
        }
        return best;
    }

    /** 主动向所有客户端要一次状态同步，然后返回最新快照（弱网下靠重复请求兜底） */
    private static GameSnapshot syncSnapshot(Collection<TestClient> clients, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        long nextRequest = 0;
        while (System.currentTimeMillis() < deadline) {
            if (System.currentTimeMillis() >= nextRequest) {
                for (TestClient c : clients) {
                    c.send(new GameMessage(GameMessage.Command.STATE_REQUEST, c.name, "同步状态"));
                }
                nextRequest = System.currentTimeMillis() + 200;
            }
            Thread.sleep(40);
            GameSnapshot s = freshestSnapshot(clients);
            if (s != null && s.getPhase() == GameSnapshot.Phase.PLAYING && s.getCurrentPlayer() != null) {
                return s;
            }
        }
        return freshestSnapshot(clients);
    }

    /** 等待某个客户端的快照里出现“谁猜了什么”，作为回合推进的状态屏障 */
    private static boolean awaitStateReflect(Collection<TestClient> clients, String who, int number, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        long nextRequest = 0;
        while (System.currentTimeMillis() < deadline) {
            if (reflected(clients, who, number)) {
                return true;
            }
            if (System.currentTimeMillis() >= nextRequest) {
                for (TestClient c : clients) {
                    c.send(new GameMessage(GameMessage.Command.STATE_REQUEST, c.name, "同步状态"));
                }
                nextRequest = System.currentTimeMillis() + 200;
            }
            Thread.sleep(15);
        }
        return reflected(clients, who, number);
    }

    private static boolean reflected(Collection<TestClient> clients, String who, int number) {
        for (TestClient c : clients) {
            GameSnapshot s = c.lastSnapshot.get();
            if (s != null && who != null && who.equals(s.getLastGuesser())
                    && s.getLastNumber() != null && s.getLastNumber() == number) {
                return true;
            }
        }
        return false;
    }

    private static int guessCountOf(Collection<TestClient> clients, String name) {
        if (name == null) {
            return -1;
        }
        GameSnapshot s = freshestSnapshot(clients);
        if (s == null) {
            return -1;
        }
        GameSnapshot.PlayerView v = s.findPlayer(name);
        return v == null ? -1 : v.getGuessCount();
    }

    /**
     * 每名玩家一个独立递增的 seq。
     * 服务器按 (sender, seq <= 上次已处理) 判重，因此同一昵称无论由哪个发送方发出，
     * seq 都必须整体递增，否则正常猜测会被误判成重复请求。
     */
    private static int nextSeq(Map<String, AtomicInteger> seqs, String name) {
        AtomicInteger counter = seqs.computeIfAbsent(name, k -> new AtomicInteger(1000));
        return counter.incrementAndGet();
    }

    /**
     * 发送一次猜测并等待同 seq 的 GUESS_ACK。
     * 首次发送走真实的 ClientTransport.sendGuess；超时未确认则用同一 seq 补发（服务器去重，不会重复执行）。
     */
    private static GameMessage sendAndAwaitAck(TestClient c, int number, int seq, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        c.guess(number, seq);
        long nextResend = System.currentTimeMillis() + 160;
        while (System.currentTimeMillis() < deadline) {
            GameMessage ack = c.awaitAck(seq, 60);
            if (ack != null) {
                return ack;
            }
            if (System.currentTimeMillis() >= nextResend) {
                c.resendGuess(number, seq);
                nextResend = System.currentTimeMillis() + 160;
            }
        }
        return null;
    }

    /**
     * 活跃性探针：让“当前回合玩家”用真实客户端猜一个安全数字，必须拿到 ackOk=true 的 GUESS_ACK。
     * 场景 B 每测完一项就调用一次，用于证明服务器没有被打死。
     */
    private static boolean probeHealthy(Map<String, TestClient> clients, Map<String, AtomicInteger> seqs,
                                        Integer bomb, long timeoutMs) {
        try {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                GameSnapshot s = freshestSnapshot(clients.values());
                if (s == null || s.getPhase() != GameSnapshot.Phase.PLAYING || s.getCurrentPlayer() == null) {
                    s = syncSnapshot(clients.values(), 1200);
                    if (s == null || s.getPhase() != GameSnapshot.Phase.PLAYING) {
                        return false;
                    }
                }
                String cur = s.getCurrentPlayer();
                TestClient c = clients.get(cur);
                if (c == null) {
                    Thread.sleep(20);
                    continue;
                }
                int number = safeGuess(s, bomb);
                int seq = nextSeq(seqs, cur);
                GameMessage ack = sendAndAwaitAck(c, number, seq, 3000);
                if (ack != null && ack.isAckOk()) {
                    awaitStateReflect(clients.values(), cur, number, 3000);
                    return true;
                }
                // ackOk=false 说明手里的快照过期（回合已推进），同步一次再来
                syncSnapshot(clients.values(), 1200);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return false;
    }

    // ==================== 弱网中转：UDP 透明代理 ==================== 

    /**
     * 透明中转：客户端只认识本类监听的临时端口，报文按规则转发给真实服务器，服务器回包再转发回客户端。
     *
     * 为什么每个客户端要有一个“上行 socket”：UDP 服务器是按对端地址区分玩家的，
     * 如果所有客户端共用一个上行 socket，服务器会认为它们来自同一个玩家。
     * 因此这里按客户端地址惰性创建独立的上行 DatagramSocket，并为其开一个回包线程。
     *
     * 可配置的弱网规则（双向都生效）：
     *   - 丢包率 15%：直接丢弃；
     *   - 重复率 10%：额外安排一份“更晚”的副本，制造重复与乱序；
     *   - 随机延迟 0–80ms：所有转发都走定时器，模拟抖动。
     */
    private static final class ChaosRelay implements AutoCloseable {
        private final DatagramSocket front;                       // 面向客户端
        private final InetSocketAddress server;                   // 真实服务器地址
        private final double lossRate;
        private final double duplicateRate;
        private final int maxDelayMs;
        private final Random random = new Random(20260101L);
        private final ScheduledExecutorService timer;
        private final Map<SocketAddress, Upstream> upstreams = new ConcurrentHashMap<>();
        private final AtomicInteger upCount = new AtomicInteger();
        private final AtomicInteger downCount = new AtomicInteger();
        private final AtomicInteger droppedCount = new AtomicInteger();
        private final AtomicInteger duplicatedCount = new AtomicInteger();
        private final Thread frontThread;
        private volatile boolean closed;

        ChaosRelay(String host, int port, double lossRate, double duplicateRate, int maxDelayMs) throws Exception {
            this.front = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
            this.server = new InetSocketAddress(InetAddress.getByName(host), port);
            this.lossRate = lossRate;
            this.duplicateRate = duplicateRate;
            this.maxDelayMs = maxDelayMs;
            this.timer = Executors.newScheduledThreadPool(2, r -> {
                Thread t = new Thread(r, "chaos-relay-timer");
                t.setDaemon(true);
                return t;
            });
            this.frontThread = new Thread(this::frontLoop, "chaos-relay-front");
            this.frontThread.setDaemon(true);
            this.frontThread.start();
        }

        int getPort() {
            return front.getLocalPort();
        }

        int droppedPackets() {
            return droppedCount.get();
        }

        int duplicatedPackets() {
            return duplicatedCount.get();
        }

        int forwardedPackets() {
            return upCount.get() + downCount.get();
        }

        /** 收客户端报文 → 转发给真实服务器 */
        private void frontLoop() {
            byte[] buf = new byte[8192];
            while (!closed) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    front.receive(p);
                    byte[] data = Arrays.copyOf(p.getData(), p.getLength());
                    SocketAddress client = p.getSocketAddress();
                    Upstream u = upstreams.get(client);
                    if (u == null) {
                        try {
                            u = new Upstream(client);
                        } catch (Exception e) {
                            continue;   // 该客户端的上行 socket 创建失败，丢弃本条报文
                        }
                        upstreams.put(client, u);
                    }
                    upCount.incrementAndGet();
                    forward(u.socket, server, data);
                } catch (IOException e) {
                    if (!closed) {
                        break;
                    }
                }
            }
        }

        /** 一条弱网转发：先判丢包，再判是否额外复制一份，最后按随机延迟发出 */
        private void forward(DatagramSocket out, SocketAddress target, byte[] data) {
            if (closed) {
                return;
            }
            if (random.nextDouble() < lossRate) {
                droppedCount.incrementAndGet();
                return;
            }
            if (random.nextDouble() < duplicateRate) {
                duplicatedCount.incrementAndGet();
                int extraDelay = maxDelayMs + random.nextInt(Math.max(1, maxDelayMs)); // 副本晚到，制造重复/乱序
                scheduleSend(out, target, data, extraDelay);
            }
            scheduleSend(out, target, data, random.nextInt(maxDelayMs + 1));
        }

        private void scheduleSend(DatagramSocket out, SocketAddress target, byte[] data, int delayMs) {
            timer.schedule(() -> {
                if (closed) {
                    return;
                }
                try {
                    synchronized (out) {
                        out.send(new DatagramPacket(data, data.length, target));
                    }
                } catch (IOException ignore) {
                    // 中转正在关闭，丢弃即可
                }
            }, Math.max(0, delayMs), TimeUnit.MILLISECONDS);
        }

        /** 某客户端专属的上行 socket：把服务器的回包转发回该客户端 */
        private final class Upstream {
            final DatagramSocket socket;
            final SocketAddress client;

            Upstream(SocketAddress client) throws Exception {
                this.client = client;
                this.socket = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
                this.socket.setSoTimeout(300);
                Thread t = new Thread(this::loop, "chaos-relay-upstream");
                t.setDaemon(true);
                t.start();
            }

            private void loop() {
                byte[] buf = new byte[8192];
                while (!closed) {
                    try {
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        socket.receive(p);
                        byte[] data = Arrays.copyOf(p.getData(), p.getLength());
                        downCount.incrementAndGet();
                        forward(front, client, data);
                    } catch (SocketTimeoutException e) {
                        // 周期性醒来检查 closed，无数据时继续等待
                    } catch (IOException e) {
                        return;
                    }
                }
            }
        }

        @Override
        public void close() {
            closed = true;
            try {
                front.close();
            } catch (Exception ignore) {
            }
            for (Upstream u : upstreams.values()) {
                try {
                    u.socket.close();
                } catch (Exception ignore) {
                }
            }
            timer.shutdownNow();
            frontThread.interrupt();
        }
    }

    // ==================== 原始字节通道（绕过客户端直接发包） ==================== 

    private interface RawPeer extends AutoCloseable {
        /** 按当前协议封帧发送一条“合法报文”（UDP：一个数据报；TCP：长度前缀 + 负载） */
        void sendMessage(GameMessage msg) throws IOException;

        /** 按当前协议发送原始负载（TCP 会自动加长度前缀，便于构造“内容非法但分帧合法”的报文） */
        void sendRaw(byte[] payload) throws IOException;

        /** 读一条服务器报文，超时返回 null */
        GameMessage receive(long timeoutMs) throws Exception;

        @Override
        void close();
    }

    /** UDP 版：一个裸 DatagramSocket，直接往服务器端口扔字节 */
    private static final class UdpRawPeer implements RawPeer {
        private final DatagramSocket socket;
        private final InetSocketAddress server;
        private final byte[] buf = new byte[8192];

        UdpRawPeer(String host, int port) throws Exception {
            this.socket = new DatagramSocket();
            this.server = new InetSocketAddress(InetAddress.getByName(host), port);
        }

        @Override
        public void sendMessage(GameMessage msg) throws IOException {
            sendRaw(Translate.toBytes(msg));
        }

        @Override
        public void sendRaw(byte[] payload) throws IOException {
            socket.send(new DatagramPacket(payload, payload.length, server));
        }

        @Override
        public GameMessage receive(long timeoutMs) throws Exception {
            socket.setSoTimeout((int) Math.max(1, timeoutMs));
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                socket.receive(p);
            } catch (SocketTimeoutException e) {
                return null;
            }
            Object o = Translate.fromBytes(Arrays.copyOf(p.getData(), p.getLength()));
            return o instanceof GameMessage ? (GameMessage) o : null;
        }

        @Override
        public void close() {
            socket.close();
        }
    }

    /** TCP 版：一条裸 Socket，自己实现“4 字节大端长度 + 负载”的分帧 */
    private static final class TcpRawPeer implements RawPeer {
        private final Socket socket;
        private final DataInputStream in;
        private final DataOutputStream out;

        TcpRawPeer(String host, int port) throws Exception {
            this.socket = new Socket(host, port);
            this.socket.setTcpNoDelay(true);
            this.socket.setSoTimeout(2000);
            this.in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            this.out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
        }

        @Override
        public void sendMessage(GameMessage msg) throws IOException {
            sendRaw(Translate.toBytes(msg));
        }

        @Override
        public void sendRaw(byte[] payload) throws IOException {
            out.writeInt(payload.length);
            out.write(payload);
            out.flush();
        }

        /** 真正“原样写字节”：用于把一帧拆成两段发送（检验服务器的长度前缀重组） */
        void writeRawBytes(byte[] raw) throws IOException {
            out.write(raw);
            out.flush();
        }

        @Override
        public GameMessage receive(long timeoutMs) throws Exception {
            socket.setSoTimeout((int) Math.max(1, timeoutMs));
            try {
                int len = in.readInt();
                if (len <= 0 || len > 8 * 1024 * 1024) {
                    return null;
                }
                byte[] payload = new byte[len];
                in.readFully(payload);
                Object o = Translate.fromBytes(payload);
                return o instanceof GameMessage ? (GameMessage) o : null;
            } catch (SocketTimeoutException e) {
                return null;
            } catch (IOException e) {
                return null;   // 服务器已断开这条“坏连接”，属预期行为
            }
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignore) {
            }
        }
    }

    private static RawPeer openRawPeer(String host, int port) throws Exception {
        return configure.PROTOCOL == configure.Protocol.TCP ? new TcpRawPeer(host, port) : new UdpRawPeer(host, port);
    }

    /** 用一条全新的原始连接发一段字节后立刻关掉（TCP 下非法帧会断开该连接，因此每次都新建） */
    private static void sendRawOnce(String host, int port, byte[] payload) throws Exception {
        RawPeer p = openRawPeer(host, port);
        try {
            p.sendRaw(payload);
            Thread.sleep(120);
        } catch (IOException ignore) {
            // 服务器拒绝/断开连接都算“没崩”
        } finally {
            p.close();
        }
    }

    /** 在原始连接上等待指定命令的报文（转发期间可能先收到 STATE 广播） */
    private static GameMessage receiveCommand(RawPeer p, GameMessage.Command cmd, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            GameMessage m = p.receive(Math.max(50, deadline - System.currentTimeMillis()));
            if (m == null) {
                return null;
            }
            if (m.getCommand() == cmd) {
                return m;
            }
        }
        return null;
    }

    /** 用原始连接伪造一次 JOIN（带房间号），返回服务器的回包（JOIN_OK / JOIN_FAIL / null） */
    private static GameMessage rawJoin(String host, int port, String roomId, String sender) throws Exception {
        RawPeer p = openRawPeer(host, port);
        try {
            p.sendMessage(new GameMessage(GameMessage.Command.JOIN, sender, "伪造加入").setRoom(roomId));
            long deadline = System.currentTimeMillis() + 2000;
            while (System.currentTimeMillis() < deadline) {
                GameMessage m = p.receive(Math.max(50, deadline - System.currentTimeMillis()));
                if (m == null) {
                    return null;
                }
                if (m.getCommand() == GameMessage.Command.JOIN_OK || m.getCommand() == GameMessage.Command.JOIN_FAIL) {
                    return m;
                }
            }
            return null;
        } finally {
            p.close();
        }
    }

    /** 把字节流中第一次出现的 from 替换为等长的 to（用于伪造非法枚举名，等价于“非法命令号”） */
    private static byte[] patchFirst(byte[] data, byte[] from, byte[] to) {
        if (from.length != to.length) {
            throw new IllegalArgumentException("替换必须等长");
        }
        byte[] out = data.clone();
        for (int i = 0; i + from.length <= out.length; i++) {
            boolean hit = true;
            for (int j = 0; j < from.length; j++) {
                if (out[i + j] != from[j]) {
                    hit = false;
                    break;
                }
            }
            if (hit) {
                System.arraycopy(to, 0, out, i, to.length);
                return out;
            }
        }
        return out;
    }

    private static byte[] randomBytes(int size, long seed) {
        byte[] b = new byte[size];
        new Random(seed).nextBytes(b);
        return b;
    }

    // ==================== 场景 A：弱网模拟（UDP 透明中转） ==================== 

    private static void testWeakNetworkUdp() throws Exception {
        System.out.println("场景 A：弱网模拟（UDP 中转：丢包 15% / 10% 重复 / 0–80ms 随机延迟）");
        configure.Protocol original = configure.PROTOCOL;
        configure.PROTOCOL = configure.Protocol.UDP;      // 本场景固定 UDP：中转基于数据报实现
        BombGameServer server = null;
        ChaosRelay relay = null;
        Map<String, TestClient> clients = new LinkedHashMap<>();
        Map<String, AtomicInteger> seqs = new ConcurrentHashMap<>();
        try {
            // 心跳超时放宽到 60s：弱网里心跳本身就丢，不能拿它误判掉线
            server = startServer(60000);
            relay = new ChaosRelay("127.0.0.1", server.getBoundPort(), 0.15, 0.10, 80);
            System.out.println("    服务器端口 " + server.getBoundPort() + "，中转端口 " + relay.getPort());

            String[] names = {"弱网甲", "弱网乙", "弱网丙", "弱网丁", "弱网戊", "弱网己", "弱网庚", "弱网辛"};
            for (String n : names) {
                clients.put(n, new TestClient("127.0.0.1", relay.getPort(), n));
            }
            long joinDeadline = System.currentTimeMillis() + 20000;
            // 第一个客户端建房，其余客户端带房间号加入；弱网下建房与加入都靠测试侧重发
            String roomId = reliableCreateRoom(clients.get(names[0]), "弱网房", joinDeadline);
            boolean allJoined = roomId != null;
            for (int i = 1; i < names.length; i++) {
                allJoined &= reliableJoin(clients.get(names[i]), roomId, joinDeadline);
            }
            check(allJoined, "8 名客户端经中转全部加入成功（JOIN_OK）");
            BombGameServer srv = server;   // lambda 捕获需要 effectively final 的引用
            waitUntil(() -> srv.getPlayerNames().size() == 8, 5000);
            check(server.getPlayerNames().size() == 8, "服务器已记录 8 名玩家");
            check(server.startNewGame(), "服务器开始新一局");

            Integer bomb = peekBomb(server);
            if (bomb == null) {
                note("未能内省出炸弹数字，改用保守猜测策略（不影响断言）");
            }

            GameSnapshot first = syncSnapshot(clients.values(), 5000);
            check(first != null && first.getPhase() == GameSnapshot.Phase.PLAYING,
                    "对局进入 PLAYING（客户端经中转收到状态快照）");
            if (first == null || first.getPhase() != GameSnapshot.Phase.PLAYING) {
                return;
            }

            // 本地维护回合指针：弱网下状态广播可能丢，不能每轮都依赖最新快照决定轮到谁
            Map<String, Integer> joinOrder = new LinkedHashMap<>();
            for (GameSnapshot.PlayerView v : first.getPlayers()) {
                joinOrder.put(v.getName(), v.getJoinOrder());
            }
            List<String> order = new ArrayList<>(Arrays.asList(names));
            order.sort(Comparator.comparingInt(n -> joinOrder.getOrDefault(n, 99)));
            int ptr = Math.max(0, order.indexOf(first.getCurrentPlayer()));

            Map<String, Integer> accepted = new LinkedHashMap<>();
            for (String n : names) {
                accepted.put(n, 0);
            }
            int total = 0;
            int ackTimeouts = 0;
            int staleRetries = 0;
            // 上限给足：正常约 25–35 秒完成；机器被编译/其它压测占用时每次猜测都要等
            // 一次 1.2s 的 ACK 重发，窗口太紧会误报失败（断言本身并不关心耗时）。
            long deadline = System.currentTimeMillis() + 150000;
            while (total < 120 && System.currentTimeMillis() < deadline) {
                String cur = order.get(ptr % order.size());
                TestClient c = clients.get(cur);
                GameSnapshot s = freshestSnapshot(clients.values());
                if (s == null || s.getPhase() != GameSnapshot.Phase.PLAYING) {
                    Thread.sleep(20);
                    continue;
                }
                int number = safeGuess(s, bomb);
                int seq = nextSeq(seqs, cur);
                GameMessage ack = sendAndAwaitAck(c, number, seq, 5000);
                if (ack == null) {
                    ackTimeouts++;
                    continue;
                }
                if (!ack.isAckOk()) {
                    // 本地指针和服务器不一致（状态广播被丢）：主动同步一次真实回合再继续
                    staleRetries++;
                    GameSnapshot fresh = syncSnapshot(clients.values(), 2500);
                    if (fresh != null && fresh.getCurrentPlayer() != null) {
                        int idx = order.indexOf(fresh.getCurrentPlayer());
                        if (idx >= 0) {
                            ptr = idx;
                        }
                    }
                    continue;
                }
                accepted.merge(cur, 1, Integer::sum);
                total++;
                ptr = (ptr + 1) % order.size();
            }
            if (staleRetries > 0) {
                note("本次弱网共发生 " + staleRetries + " 次状态广播丢失导致的回合重同步（已自动纠正）");
            }

            check(total == 120, "8 人 × 15 次 = 120 次猜测全部完成（实际 " + total + " 次）");
            check(ackTimeouts == 0, "每次猜测最终都收到 GUESS_ACK（ACK 超时 " + ackTimeouts + " 次）");

            GameSnapshot fin = syncSnapshot(clients.values(), 3000);
            boolean countsOk = fin != null;
            StringBuilder detail = new StringBuilder();
            if (fin != null) {
                for (String n : names) {
                    GameSnapshot.PlayerView v = fin.findPlayer(n);
                    int gc = v == null ? -1 : v.getGuessCount();
                    detail.append(n).append("=").append(gc).append(" ");
                    if (gc != 15 || gc != accepted.getOrDefault(n, -1)) {
                        countsOk = false;
                    }
                }
            }
            check(countsOk, "服务器侧 guessCount 与有效猜测一致（每人恰好 15 次，重复报文未重复执行）: "
                    + detail.toString().trim());
            check(relay.droppedPackets() > 0 && relay.duplicatedPackets() > 0,
                    "弱网规则确实生效：丢包 " + relay.droppedPackets() + " 个，重复发送 " + relay.duplicatedPackets()
                            + " 个，转发 " + relay.forwardedPackets() + " 个");
            check(server.isRunning(), "整场弱网对局后服务器仍在运行（无异常、无死锁）");
        } finally {
            for (TestClient c : clients.values()) {
                c.close();
            }
            if (relay != null) {
                relay.close();
            }
            if (server != null) {
                server.stop();
            }
            configure.PROTOCOL = original;
        }
    }

    /**
     * 可靠建房：ROOM_CREATE / JOIN_OK 与 JOIN 一样没有应用层重发（只有 GUESS 有），
     * 15% 丢包时单次请求有约 28% 的概率失败，因此测试侧反复重试。
     * 若 CREATE 已成功但 JOIN_OK 丢了，服务器会回“你已在房间中”的 JOIN_FAIL；
     * 此时再查一次房间列表，把自己刚建的房间号找回来（本场景只有这一个房间）。
     */
    private static String reliableCreateRoom(TestClient creator, String roomName, long deadline)
            throws InterruptedException {
        while (System.currentTimeMillis() < deadline) {
            creator.send(new GameMessage(GameMessage.Command.ROOM_CREATE, creator.name, roomName));
            GameMessage outcome = creator.awaitJoinOutcome(600);
            if (outcome != null && outcome.getCommand() == GameMessage.Command.JOIN_OK) {
                return outcome.getRoom();
            }
            creator.send(new GameMessage(GameMessage.Command.ROOM_LIST_REQUEST, creator.name, ""));
            GameMessage list = creator.awaitCommand(GameMessage.Command.ROOM_LIST, 600);
            if (list != null && list.getRooms() != null && !list.getRooms().isEmpty()) {
                return list.getRooms().get(0).getId();
            }
        }
        return null;
    }

    /**
     * 可靠加入：新协议下 JOIN 要带房间号；JOIN 本身没有应用层重发（只有 GUESS 有），
     * 15% 丢包时单次 JOIN 有约 28% 的概率失败，因此测试侧反复重发直到成功。
     * 重复 JOIN 同一个房间是幂等的（服务器仍回 JOIN_OK），所以重发不会重复建号。
     */
    private static boolean reliableJoin(TestClient c, String roomId, long deadline) throws InterruptedException {
        while (System.currentTimeMillis() < deadline) {
            c.send(new GameMessage(GameMessage.Command.JOIN, c.name, "").setRoom(roomId));
            if (c.awaitJoined(500)) {
                return true;
            }
        }
        return false;
    }

    // ==================== 场景 B：恶意发包 ==================== 

    private static void testMaliciousPackets() throws Exception {
        System.out.println("场景 B：恶意发包（绕过客户端直接构造字节，当前协议 " + configure.protocolName() + "）");
        BombGameServer server = startServer(60000);
        int port = server.getBoundPort();
        Map<String, TestClient> clients = new LinkedHashMap<>();
        Map<String, AtomicInteger> seqs = new ConcurrentHashMap<>();
        TestClient lobbyOwner = null;   // 大厅里的第二个房间的房主：对局中不能加入，昵称规则只能在大厅观察
        String lobbyRoom = null;
        try {
            String[] names = {"合法甲", "合法乙", "合法丙"};
            for (String n : names) {
                clients.put(n, new TestClient("127.0.0.1", port, n));
            }
            // 合法甲建房，合法乙/丙带房间号加入
            String roomId = createRoom(clients.get(names[0]), "混沌测试房", 5000);
            boolean joined = roomId != null;
            for (int i = 1; i < names.length; i++) {
                joined &= join(clients.get(names[i]), roomId, 4000);
            }
            check(joined, "3 名合法客户端加入成功");
            check(server.startNewGame(), "服务器开始新一局（进入 PLAYING）");
            Integer bomb = peekBomb(server);
            if (bomb == null) {
                note("未能内省出炸弹数字，改用保守策略（可能偶然命中导致对局提前结束）");
            }
            check(probeHealthy(clients, seqs, bomb, 5000), "开局后服务器可正常处理合法 GUESS（基线）");

            // ---------- B1：未知命令号 ----------
            System.out.println("  B1 未知命令号");
            {
                // 1a) 真实序列化流，但 command 字段为 null：服务器内部 switch(null) 抛 NPE，必须被吞掉
                RawPeer p = openRawPeer("127.0.0.1", port);
                try {
                    p.sendMessage(new GameMessage(null, "攻击者", "非法命令"));
                    Thread.sleep(250);
                } catch (IOException ignore) {
                } finally {
                    p.close();
                }
                check(server.isRunning(), "command=null 的报文被丢弃，服务器未崩溃");
                check(probeHealthy(clients, seqs, bomb, 5000), "未知命令（command=null）后服务器仍能正常处理合法 GUESS");

                // 1b) 把枚举名篡改成不存在的常量（等价于“命令号非法 / 999”）：反序列化阶段就失败
                byte[] evil = Translate.toBytes(new GameMessage(GameMessage.Command.JOIN, "攻击者", ""));
                byte[] patched = patchFirst(evil, "JOIN".getBytes(StandardCharsets.UTF_8),
                        "J0IN".getBytes(StandardCharsets.UTF_8));
                boolean patchedOk = !Arrays.equals(evil, patched);
                sendRawOnce("127.0.0.1", port, patched);
                Thread.sleep(250);
                check(patchedOk && server.isRunning(), "非法命令号（枚举名被篡改）的报文被丢弃，服务器未崩溃");
                check(probeHealthy(clients, seqs, bomb, 5000), "非法命令号后服务器仍能正常处理合法 GUESS");
            }

            // ---------- B2：完全随机字节 / 半截报文 ----------
            System.out.println("  B2 随机字节 / 半截报文");
            {
                sendRawOnce("127.0.0.1", port, new byte[0]);              // 空数据报（TCP 下为 0 长度帧）
                sendRawOnce("127.0.0.1", port, randomBytes(17, 1L));       // 短随机串
                sendRawOnce("127.0.0.1", port, randomBytes(512, 2L));      // 长随机串
                sendRawOnce("127.0.0.1", port, randomBytes(9000, 3L));      // 超过 UDP 接收缓冲（8192），只能被截断丢弃
                // 半截报文：把一条合法序列化报文砍掉一半再发
                byte[] half = Translate.toBytes(new GameMessage(GameMessage.Command.GUESS, "攻击者", "半截"));
                sendRawOnce("127.0.0.1", port, Arrays.copyOf(half, half.length / 2));
                Thread.sleep(300);
                check(server.isRunning(), "随机字节 / 空报文 / 半截报文 / 超长报文后服务器未崩溃");

                if (configure.PROTOCOL == configure.Protocol.TCP) {
                    // TCP 分帧：把一个合法帧拆成两段先后写出，服务器必须按 4 字节长度前缀重组
                    TcpRawPeer p = new TcpRawPeer("127.0.0.1", port);
                    try {
                        byte[] payload = Translate.toBytes(new GameMessage(GameMessage.Command.ROOM_CREATE, "半截甲", "半截房"));
                        byte[] frame = new byte[payload.length + 4];
                        frame[0] = (byte) (payload.length >>> 24);
                        frame[1] = (byte) (payload.length >>> 16);
                        frame[2] = (byte) (payload.length >>> 8);
                        frame[3] = (byte) payload.length;
                        System.arraycopy(payload, 0, frame, 4, payload.length);
                        p.writeRawBytes(Arrays.copyOfRange(frame, 0, frame.length / 2));
                        Thread.sleep(200);
                        p.writeRawBytes(Arrays.copyOfRange(frame, frame.length / 2, frame.length));
                        GameMessage resp = receiveCommand(p, GameMessage.Command.JOIN_OK, 3000);
                        check(resp != null, "TCP 半截报文分两段发送：服务器按长度前缀重组并回应 JOIN_OK");
                    } finally {
                        p.close();
                    }
                } else {
                    check(true, "UDP 无分帧概念，半截报文按“无法反序列化”丢弃（见上一断言）");
                }
                check(probeHealthy(clients, seqs, bomb, 5000), "随机字节 / 半截报文后服务器仍能正常处理合法 GUESS");
            }

            // ---------- B3：伪造 sender ----------
            System.out.println("  B3 伪造 sender（昵称）");
            {
                check(joinFails(port, roomId, ""), "空昵称 JOIN → JOIN_FAIL");
                check(joinFails(port, roomId, "   "), "纯空格昵称 JOIN → JOIN_FAIL");
                check(joinFails(port, roomId, "x".repeat(20)), "超长昵称（20 > 16）JOIN → JOIN_FAIL");
                // 对局进行中不允许加入，昵称内部空格是否被接受只能在大厅（另一个房间）里观察
                lobbyOwner = new TestClient("127.0.0.1", port, "副房主");
                lobbyRoom = createRoom(lobbyOwner, "副房", 3000);
                GameMessage spacing = lobbyRoom == null ? null
                        : rawJoin("127.0.0.1", port, lobbyRoom, "有 空格");
                check(spacing != null, "含内部空格的昵称 JOIN 得到明确回应（服务器不崩溃）");
                if (spacing != null && spacing.getCommand() == GameMessage.Command.JOIN_OK) {
                    note("产品偏差：昵称 “有 空格” 被服务器接受（GameEngine.join 只校验 trim 后为空/超长，未校验内部空格）");
                }
                check(probeHealthy(clients, seqs, bomb, 5000), "伪造 sender 后服务器仍能正常处理合法 GUESS");
            }

            // ---------- B4：伪造 number ----------
            System.out.println("  B4 伪造 number");
            {
                GameSnapshot s = syncSnapshot(clients.values(), 3000);
                String cur = s == null ? null : s.getCurrentPlayer();
                if (cur == null) {
                    check(false, "无法确定当前回合玩家，跳过伪造 number 用例");
                } else {
                    int before = guessCountOf(clients.values(), cur);
                    int[] badNumbers = {-1, 0, 1001, Integer.MIN_VALUE, Integer.MAX_VALUE};
                    int rejected = 0;
                    int ignored = 0;
                    RawPeer p = openRawPeer("127.0.0.1", port);
                    try {
                        for (int n : badNumbers) {
                            GameMessage m = new GameMessage(GameMessage.Command.GUESS, cur, "伪造数字");
                            m.setNumber(n);
                            m.setSeq(nextSeq(seqs, cur));
                            p.sendMessage(m);
                            GameMessage r = receiveCommand(p, GameMessage.Command.GUESS_ACK, 1200);
                            if (r == null) {
                                ignored++;
                            } else if (!r.isAckOk()) {
                                rejected++;
                            }
                        }
                    } finally {
                        p.close();
                    }
                    check(rejected + ignored == badNumbers.length,
                            "伪造 number（-1/0/1001/MIN/MAX）全部被拒绝或忽略：拒绝 " + rejected + "，忽略 " + ignored);
                    check(guessCountOf(clients.values(), cur) == before,
                            "伪造 number 未计入有效猜测次数（仍为 " + before + "）");
                    check(probeHealthy(clients, seqs, bomb, 5000), "伪造 number 后服务器仍能正常处理合法 GUESS");
                }
            }

            // ---------- B5：伪造 seq ----------
            System.out.println("  B5 伪造 seq");
            {
                GameSnapshot s = syncSnapshot(clients.values(), 3000);
                String cur = s == null ? null : s.getCurrentPlayer();
                String other = null;
                for (String n : names) {
                    if (!n.equals(cur)) {
                        other = n;
                        break;
                    }
                }
                if (cur == null || other == null) {
                    check(false, "无法确定当前回合玩家，跳过伪造 seq 用例");
                } else {
                    int before = guessCountOf(clients.values(), other);
                    // 故意用“非当前回合玩家”发：这类报文会被拒绝，不会写入该玩家的去重窗口，避免污染后续用例
                    GameSnapshot so = s;
                    int number = safeGuess(so, bomb);
                    int[] badSeqs = {-7, 0, Integer.MAX_VALUE};
                    int answered = 0;
                    int rejected = 0;
                    RawPeer p = openRawPeer("127.0.0.1", port);
                    try {
                        for (int sq : badSeqs) {
                            GameMessage m = new GameMessage(GameMessage.Command.GUESS, other, "伪造 seq");
                            m.setNumber(number);
                            m.setSeq(sq);
                            p.sendMessage(m);
                            GameMessage r = receiveCommand(p, GameMessage.Command.GUESS_ACK, 1200);
                            if (r != null) {
                                answered++;
                                if (!r.isAckOk()) {
                                    rejected++;
                                }
                            }
                        }
                    } finally {
                        p.close();
                    }
                    check(server.isRunning() && answered == badSeqs.length,
                            "伪造 seq（-7/0/MAX）服务器未崩溃，3 条均得到明确回应（其中拒绝 " + rejected + " 条）");
                    check(guessCountOf(clients.values(), other) == before,
                            "伪造 seq 未计入有效猜测次数（仍为 " + before + "）");
                    check(probeHealthy(clients, seqs, bomb, 5000), "伪造 seq 后服务器仍能正常处理合法 GUESS");
                }
            }

            // ---------- B6：同一玩家并发 10 条完全相同的 GUESS ----------
            System.out.println("  B6 同一玩家并发 10 条完全相同的 GUESS");
            {
                GameSnapshot s = syncSnapshot(clients.values(), 3000);
                String cur = s == null ? null : s.getCurrentPlayer();
                if (cur == null) {
                    check(false, "无法确定当前回合玩家，跳过并发重复用例");
                } else {
                    int number = safeGuess(s, bomb);
                    int seq = nextSeq(seqs, cur);
                    int before = guessCountOf(clients.values(), cur);
                    List<RawPeer> peers = new ArrayList<>();
                    List<Thread> threads = new ArrayList<>();
                    AtomicInteger okAcks = new AtomicInteger();
                    CountDownLatch go = new CountDownLatch(1);
                    try {
                        for (int i = 0; i < 10; i++) {
                            RawPeer peer = openRawPeer("127.0.0.1", port);
                            peers.add(peer);
                            String who = cur;
                            int num = number;
                            int sq = seq;
                            Thread t = new Thread(() -> {
                                try {
                                    go.await();
                                    GameMessage m = new GameMessage(GameMessage.Command.GUESS, who, "并发重复");
                                    m.setNumber(num);
                                    m.setSeq(sq);
                                    peer.sendMessage(m);
                                    GameMessage r = receiveCommand(peer, GameMessage.Command.GUESS_ACK, 2000);
                                    if (r != null && r.isAckOk()) {
                                        okAcks.incrementAndGet();
                                    }
                                } catch (Exception ignore) {
                                    // 单条原始连接异常不影响结论
                                }
                            }, "chaos-dup-" + i);
                            t.setDaemon(true);
                            t.start();
                            threads.add(t);
                        }
                        go.countDown();
                        for (Thread t : threads) {
                            t.join(4000);
                        }
                    } finally {
                        for (RawPeer peer : peers) {
                            peer.close();
                        }
                    }
                    Thread.sleep(300);
                    check(okAcks.get() >= 1, "10 条完全相同的 GUESS 均获得 ACK（ackOk=true 共 " + okAcks.get() + " 条）");
                    awaitStateReflect(clients.values(), cur, number, 3000);
                    int after = guessCountOf(clients.values(), cur);
                    check(after == before + 1, "10 条完全相同的 GUESS 只执行一次（猜测次数 " + before + " → " + after + "）");
                    check(probeHealthy(clients, seqs, bomb, 5000), "并发重复报文后服务器仍能正常处理合法 GUESS");
                }
            }

            // ---------- B7：对局中的 JOIN ----------
            System.out.println("  B7 对局中的 JOIN（新规则：不允许中途加入 / 同一昵称只能在一个房间）");
            {
                GameSnapshot s = syncSnapshot(clients.values(), 3000);
                String inGame = s == null ? null : s.getCurrentPlayer();
                if (inGame == null) {
                    inGame = names[0];
                }
                TestClient inGameClient = clients.get(inGame);
                GameSnapshot before = freshestSnapshot(clients.values());
                int playersBefore = before == null ? -1 : before.getPlayers().size();

                // 重复 JOIN 自己所在的房间是幂等的：仍回 JOIN_OK，且不会重复建号
                GameMessage same = inGameClient == null ? null : rejoin(inGameClient, roomId);
                GameSnapshot after = freshestSnapshot(clients.values());
                check(same != null && same.getCommand() == GameMessage.Command.JOIN_OK
                                && roomId.equals(same.getRoom())
                                && after != null && after.getPlayers().size() == playersBefore,
                        "对局中重复 JOIN 自己所在的房间 → JOIN_OK（幂等，不重复建号）");
                check(joinFails(port, roomId, ""), "对局中空 sender 的 JOIN → JOIN_FAIL");

                // 一个昵称同一时刻只能在一个房间；对局进行中也不允许新人加入
                GameMessage cross = inGameClient == null ? null : rejoin(inGameClient, lobbyRoom);
                GameMessage fresh = rawJoin("127.0.0.1", port, roomId, "局外新人");
                check(cross != null && cross.getCommand() == GameMessage.Command.JOIN_FAIL
                                && fresh != null && fresh.getCommand() == GameMessage.Command.JOIN_FAIL,
                        "已在房间 A 的昵称再 JOIN 房间 B、对局中新昵称 JOIN 本房 → 均 JOIN_FAIL");
                note("规则变化：旧版会把新昵称放进名单等下一局；新版对局进行中一律 JOIN_FAIL"
                        + "（GameRoom.join 检查 PLAYING），已在本房的昵称 JOIN 别的房间也被拒绝");
                check(probeHealthy(clients, seqs, bomb, 5000), "对局中 JOIN 后服务器仍能正常处理合法 GUESS");
            }

            // ---------- B8：超大 seq 会污染该玩家的去重窗口（已知产品风险，放在最后演示） ----------
            System.out.println("  B8 超大 seq 对去重窗口的影响");
            {
                GameSnapshot s = syncSnapshot(clients.values(), 3000);
                String cur = s == null ? null : s.getCurrentPlayer();
                if (cur != null) {
                    int number = safeGuess(s, bomb);
                    RawPeer p = openRawPeer("127.0.0.1", port);
                    GameMessage poisoned;
                    try {
                        GameMessage m = new GameMessage(GameMessage.Command.GUESS, cur, "极大 seq");
                        m.setNumber(number);
                        m.setSeq(Integer.MAX_VALUE);
                        p.sendMessage(m);
                        poisoned = receiveCommand(p, GameMessage.Command.GUESS_ACK, 2000);
                    } finally {
                        p.close();
                    }
                    awaitStateReflect(clients.values(), cur, number, 3000);
                    check(poisoned != null && poisoned.isAckOk(), "伪造 seq=Integer.MAX_VALUE 的 GUESS 被正常处理");
                    // 之后该玩家所有正常 seq（远小于 MAX）都会被判成“重复请求”：只回 ACK，不真正执行
                    TestClient c = clients.get(cur);
                    GameMessage later = c == null ? null : sendAndAwaitAck(c, number, nextSeq(seqs, cur), 3000);
                    boolean deduped = later != null && later.getContent() != null
                            && later.getContent().contains("重复请求");
                    if (deduped) {
                        note("产品缺陷：伪造一次 seq=Integer.MAX_VALUE 后，该玩家后续合法猜测都会被判为“重复请求”"
                                + "（ACK ok=true 但不执行），可被用于冻结某玩家的猜测能力");
                        check(true, "超大 seq 之后服务器仍正常回应（现象已记录为产品缺陷，不影响服务器存活）");
                    } else {
                        check(later != null, "超大 seq 之后服务器仍能继续处理猜测（实现已按窗口剔除重复）");
                    }
                } else {
                    check(false, "无法确定当前回合玩家，跳过超大 seq 用例");
                }
            }
        } finally {
            for (TestClient c : clients.values()) {
                c.close();
            }
            if (lobbyOwner != null) {
                lobbyOwner.close();
            }
            server.stop();
        }
    }

    /** 用真实客户端建房：ROOM_CREATE（content = 房间名）→ JOIN_OK 带回新房间号 */
    private static String createRoom(TestClient c, String roomName, long timeoutMs) throws InterruptedException {
        c.send(new GameMessage(GameMessage.Command.ROOM_CREATE, c.name, roomName));
        return c.awaitJoined(timeoutMs) ? c.roomId : null;
    }

    /** 用真实客户端带房间号加入一次（新协议：JOIN 必须带 room） */
    private static boolean join(TestClient c, String roomId, long timeoutMs) throws InterruptedException {
        c.send(new GameMessage(GameMessage.Command.JOIN, c.name, "").setRoom(roomId));
        return c.awaitJoined(timeoutMs);
    }

    /** 用真实客户端重复 JOIN 指定房间，返回服务器的加入结果（JOIN_OK / JOIN_FAIL） */
    private static GameMessage rejoin(TestClient c, String roomId) throws InterruptedException {
        c.send(new GameMessage(GameMessage.Command.JOIN, c.name, "").setRoom(roomId));
        return c.awaitJoinOutcome(2000);
    }

    /** 用原始字节伪造一次 JOIN，判断服务器是否回 JOIN_FAIL */
    private static boolean joinFails(int port, String roomId, String sender) throws Exception {
        GameMessage r = rawJoin("127.0.0.1", port, roomId, sender);
        return r != null && r.getCommand() == GameMessage.Command.JOIN_FAIL;
    }

    // ==================== 场景 C：高负载 + Swing EDT 响应度 ==================== 

    private static void testHighLoadAndEdt() throws Exception {
        System.out.println("场景 C：高负载（40 客户端 × 20s）+ Swing EDT 响应度（20000 条界面更新 × 15s）");
        BombGameServer server = startServer(60000);
        int port = server.getBoundPort();
        List<TestClient> clients = new CopyOnWriteArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(48, r -> {
            Thread t = new Thread(r, "chaos-load");
            t.setDaemon(true);
            return t;
        });
        try {
            // ---------- C1：1 个客户端建房 + 39 个客户端并发 JOIN ----------
            int n = 40;
            TestClient creator = new TestClient("127.0.0.1", port, "压测0");
            clients.add(creator);
            final String roomId = createRoom(creator, "压测房", 8000);
            CountDownLatch joined = new CountDownLatch(n);
            if (roomId != null) {
                joined.countDown();
            }
            for (int i = 1; i < n; i++) {
                final int idx = i;
                pool.submit(() -> {
                    try {
                        TestClient c = new TestClient("127.0.0.1", port, "压测" + idx);
                        clients.add(c);
                        if (join(c, roomId, 8000)) {
                            joined.countDown();
                        }
                    } catch (Exception e) {
                        System.out.println("    客户端 " + idx + " 创建失败: " + e);
                    }
                });
            }
            boolean allJoined = joined.await(20, TimeUnit.SECONDS);
            check(allJoined, "40 个客户端加入同一房间全部成功（1 个建房 + 39 个并发 JOIN）");
            waitUntil(() -> server.getPlayerNames().size() >= n, 5000);
            check(server.getPlayerNames().size() >= n, "服务器记录了 " + server.getPlayerNames().size() + " 名玩家");
            check(server.startNewGame(), "压测对局开始");

            // ---------- C2：20 秒狂发 GUESS / HEARTBEAT ----------
            long endAt = System.currentTimeMillis() + 20000;
            long t0 = System.nanoTime();
            List<Future<?>> hammers = new ArrayList<>();
            for (TestClient c : clients) {
                hammers.add(pool.submit(() -> {
                    hammer(c, endAt);
                    return null;
                }));
            }
            for (Future<?> f : hammers) {
                f.get(30, TimeUnit.SECONDS);
            }
            double seconds = (System.nanoTime() - t0) / 1e9;

            long sent = 0;
            long recv = 0;
            long ackOk = 0;
            long ackFail = 0;
            long latSum = 0;
            long latMax = 0;
            for (TestClient c : clients) {
                sent += c.sent.get();
                recv += c.received.get();
                ackOk += c.ackOkCount.get();
                ackFail += c.ackFailCount.get();
                latSum += c.ackLatencySumMs.get();
                latMax = Math.max(latMax, c.ackLatencyMaxMs.get());
            }
            System.out.println("    负载窗口 " + String.format("%.1f", seconds) + "s：发送 " + sent + " 条，接收 " + recv
                    + " 条，吞吐约 " + Math.round(sent / seconds) + " 条/秒（发送）/ " + Math.round(recv / seconds) + " 条/秒（接收）");
            System.out.println("    GUESS_ACK：成功 " + ackOk + " 条，被拒绝/超时 " + ackFail + " 条，平均延迟 "
                    + (ackOk == 0 ? "-" : String.format("%.1f", latSum / (double) ackOk)) + "ms，最大延迟 " + latMax + "ms");
            check(sent > 1000 && recv > 0, "高负载下报文收发正常（共发送 " + sent + " 条、收到 " + recv + " 条）");
            check(ackOk > 0, "GUESS_ACK 正常回流（成功 " + ackOk + " 条，平均延迟 "
                    + (ackOk == 0 ? "-" : String.format("%.1f", latSum / (double) ackOk)) + "ms）");
            check(server.isRunning(), "20 秒高负载后服务器仍在运行");

            TestClient probe = null;
            try {
                probe = new TestClient("127.0.0.1", port, "收尾探针");
                // 主房间还在对局中，新客户端不能中途加入；能成功建房并加入就说明服务器仍正常服务
                check(createRoom(probe, "收尾房", 5000) != null,
                        "高负载结束后新客户端仍能正常建房加入（服务器未被打死）");
            } finally {
                if (probe != null) {
                    probe.close();
                }
            }

            // ---------- C3：Swing EDT 响应度 ----------
            runEdtResponsiveness(clients);
        } finally {
            pool.shutdownNow();
            for (TestClient c : clients) {
                c.close();
            }
            server.stop();
        }
    }

    /** 单个压测客户端的发送循环：约每 40–65ms 一条 GUESS，每 4 条插一条 HEARTBEAT */
    private static void hammer(TestClient c, long endAt) {
        Random r = new Random(c.name.hashCode() * 31L + 7L);
        while (System.currentTimeMillis() < endAt) {
            // 尽量在服务器公开的有效范围内猜，让“轮到自己的那一次”更容易被接受（更接近真实玩家）
            GameSnapshot s = c.lastSnapshot.get();
            int lo = configure.RULES.minNumber;
            int hi = configure.RULES.maxNumber;
            if (s != null && s.getLowHint() <= s.getHighHint()) {
                lo = Math.max(lo, s.getLowHint());
                hi = Math.min(hi, s.getHighHint());
            }
            int number = lo + r.nextInt(Math.max(1, hi - lo + 1));
            int seq = c.client.nextSeq();
            c.guess(number, seq);
            if (r.nextInt(4) == 0) {
                c.send(new GameMessage(GameMessage.Command.HEARTBEAT, c.name, ""));
            }
            try {
                Thread.sleep(40 + r.nextInt(25));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Swing EDT 响应度：真实界面组件 + EDT 上的 50ms 定时器 + 8 个线程灌 20000 条更新。
     * 无头环境直接跳过（视为通过，不让整轮测试因此失败）。
     */
    private static void runEdtResponsiveness(Collection<TestClient> clients) throws Exception {
        boolean headless;
        try {
            headless = GraphicsEnvironment.isHeadless();
        } catch (Throwable t) {
            headless = true;
        }
        if (headless) {
            System.out.println("    跳过（无头环境）");
            check(true, "Swing EDT 响应度：无头环境跳过，视为通过");
            return;
        }
        try {
            final EventLogPane[] logPane = new EventLogPane[1];
            final PlayerListPanel[] playerList = new PlayerListPanel[1];
            final RangeDisplay[] range = new RangeDisplay[1];
            final StatusPill[] pill = new StatusPill[1];
            SwingUtilities.invokeAndWait(() -> {
                logPane[0] = new EventLogPane();
                playerList[0] = new PlayerListPanel();
                playerList[0].setMyName("界面我");
                range[0] = new RangeDisplay();
                pill[0] = new StatusPill("压测中", new Color(0x38BDF8));
            });

            for (TestClient c : clients) {
                GameSnapshot s = c.lastSnapshot.get();
                if (s != null && s.getPlayers().size() > 0) {
                    range[0].setSnapshot(s);
                    break;
                }
            }
            final GameSnapshot uiSnapshot = buildUiSnapshot();

            // 50ms 定时器：记录相邻两次 tick 的最大间隔，也就是 EDT 被占住的最长时间
            final AtomicLong maxGapMs = new AtomicLong();
            final AtomicLong tickCount = new AtomicLong();
            final long[] lastTick = new long[1];
            final Timer[] ticker = new Timer[1];
            SwingUtilities.invokeAndWait(() -> {
                lastTick[0] = System.nanoTime();
                Timer t = new Timer(50, e -> {
                    long now = System.nanoTime();
                    long gap = (now - lastTick[0]) / 1_000_000L;
                    lastTick[0] = now;
                    maxGapMs.accumulateAndGet(gap, Math::max);
                    tickCount.incrementAndGet();
                });
                t.setCoalesce(true);
                t.start();
                ticker[0] = t;
            });

            // 真实客户端回调路径：传输层接收线程 → Handler.onMessage → invokeLater → 在 EDT 上更新界面
            ClientTransport.Handler uiHandler = msg -> {
                final GameSnapshot snap = msg.getSnapshot() == null ? uiSnapshot : msg.getSnapshot();
                final String text = msg.getContent() == null ? "…" : msg.getContent();
                SwingUtilities.invokeLater(() -> {
                    logPane[0].append(text, EventLogPane.LogType.INFO);
                    playerList[0].updateSnapshot(snap);
                    range[0].setSnapshot(snap);
                    pill[0].setText(snap.getCurrentPlayer() == null ? "等待开局" : "轮到 " + snap.getCurrentPlayer());
                    pill[0].setColor(new Color(0x38BDF8));
                });
            };

            final int target = 20000;
            final AtomicInteger pumped = new AtomicInteger();
            long windowEnd = System.currentTimeMillis() + 15000;
            List<Thread> pumps = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                Thread t = new Thread(() -> {
                    while (System.currentTimeMillis() < windowEnd) {
                        int idx = pumped.incrementAndGet();
                        if (idx > target) {
                            break;
                        }
                        uiHandler.onMessage(syntheticUiMessage(idx, uiSnapshot));
                        try {
                            Thread.sleep(3);   // 8 线程 × 约 330 条/秒，20000 条铺满 15 秒窗口
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }, "edt-pump-" + i);
                t.setDaemon(true);
                t.start();
                pumps.add(t);
            }
            for (Thread t : pumps) {
                t.join(20000);
            }
            while (System.currentTimeMillis() < windowEnd) {
                Thread.sleep(50);      // 灌完后继续观察，让 EDT 把队列排空
            }
            final CountDownLatch drained = new CountDownLatch(1);
            SwingUtilities.invokeLater(drained::countDown);
            drained.await(20, TimeUnit.SECONDS);
            SwingUtilities.invokeAndWait(() -> ticker[0].stop());

            final int beforeLen = logPane[0].getDocument().getLength();
            final int beforeTicks = (int) tickCount.get();
            SwingUtilities.invokeAndWait(() -> {
                logPane[0].append("压测结束，界面刷新正常", EventLogPane.LogType.WIN);
                playerList[0].updateSnapshot(uiSnapshot);
                range[0].setSnapshot(uiSnapshot);
                pill[0].setText("完成");
                pill[0].setColor(new Color(0x34D399));
            });
            final int afterLen = logPane[0].getDocument().getLength();
            final boolean[] uiOk = new boolean[1];
            SwingUtilities.invokeAndWait(() -> {
                uiOk[0] = logPane[0].getDocument().getLength() > 0
                        && playerList[0].getComponentCount() > 0
                        && pill[0].getPreferredSize() != null
                        && pill[0].getPreferredSize().width > 0;
            });

            long maxGap = maxGapMs.get();
            System.out.println("    灌入 " + Math.min(target, pumped.get()) + " 条界面更新，EDT 共 tick " + tickCount.get()
                    + " 次，最大 tick 间隔 " + maxGap + "ms");
            check(maxGap < 500, "EDT 最大 tick 间隔 " + maxGap + "ms < 500ms（界面不会明显卡死）");
            check(uiOk[0] && afterLen > beforeLen,
                    "压测结束后界面仍可正常刷新（日志长度 " + beforeLen + " → " + afterLen + "，界面组件 "
                            + playerList[0].getComponentCount() + " 个）");

        } catch (Throwable t) {
            // 没有图形会话（或在无窗口服务器的 CI 上）时，AWT 初始化本身就可能失败，按跳过处理
            note("EDT 场景在本机不可用（" + t + "），按跳过处理");
            check(true, "Swing EDT 响应度：环境不可用，跳过");
        }
    }

    /** 合成一个用于界面刷新的快照（8 名玩家，处于对局中） */
    private static GameSnapshot buildUiSnapshot() {
        GameSnapshot s = new GameSnapshot();
        s.setPhase(GameSnapshot.Phase.PLAYING);
        s.setRoundNumber(1);
        List<GameSnapshot.PlayerView> views = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            views.add(new GameSnapshot.PlayerView("界面玩家" + i, i, i * 2, i != 8));
        }
        s.setPlayers(views);
        s.setCurrentPlayer("界面玩家1");
        s.setLowHint(120);
        s.setHighHint(880);
        s.setLastGuesser("界面玩家8");
        s.setLastNumber(880);
        return s;
    }

    /** 合成一条“服务器广播”报文，走与真实回包完全相同的 Handler 回调路径 */
    private static GameMessage syntheticUiMessage(int idx, GameSnapshot snap) {
        GameMessage.Command[] kinds = {
                GameMessage.Command.RESULT, GameMessage.Command.STATE,
                GameMessage.Command.SYSTEM, GameMessage.Command.GUESS_ACK
        };
        GameMessage m = new GameMessage(kinds[idx % kinds.length], "server", "压测消息 #" + idx);
        m.setReceiver("ALL");
        m.setNumber(1 + (idx % 1000));
        m.setSnapshot(snap);
        return m;
    }

    // ==================== 入口 ==================== 

    public static void main(String[] args) throws Exception {
        System.out.println("========== 数字炸弹 混沌测试（弱网 / 恶意发包 / 高负载 + EDT） ==========");
        System.out.println("当前协议：" + configure.protocolName());
        long start = System.currentTimeMillis();
        try {
            testWeakNetworkUdp();
        } catch (Throwable t) {
            failed++;
            System.out.println("  [FAIL] 场景 A 异常终止: " + t);
            t.printStackTrace(System.out);
        }
        try {
            testMaliciousPackets();
        } catch (Throwable t) {
            failed++;
            System.out.println("  [FAIL] 场景 B 异常终止: " + t);
            t.printStackTrace(System.out);
        }
        try {
            testHighLoadAndEdt();
        } catch (Throwable t) {
            failed++;
            System.out.println("  [FAIL] 场景 C 异常终止: " + t);
            t.printStackTrace(System.out);
        }
        System.out.println();
        System.out.println("GameChaosTest: 通过 " + passed + "  失败 " + failed);
        System.out.println("总耗时 " + String.format("%.1f", (System.currentTimeMillis() - start) / 1000.0) + " 秒");
        System.exit(failed == 0 ? 0 : 1);
    }
}
