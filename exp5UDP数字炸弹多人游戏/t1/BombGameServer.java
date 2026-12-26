import util.GameEngine;
import util.GameMessage;
import util.GameSnapshot;
import util.Translate;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 实验五：UDP“多人在线数字炸弹”服务器（核心，无界面）。
 *
 * 多线程模型：
 * - 主接收线程：循环 socket.receive() 收包，反序列化后交给工作线程池，自身不阻塞在业务上；
 * - 工作线程池（固定 8 线程）：并发处理客户端请求（解析、校验、应答）；
 * - 所有状态变更（JOIN/LEAVE/GUESS/开始新一局/超时清理）都在 synchronized 临界区内串行执行，
 *   底层 GameEngine  likewise 全方法 synchronized，双重保证线程安全；
 * - 清理线程（janitor）：按心跳超时踢除掉线玩家；
 * - 界面/控制台通过 Listener 回调获取日志与状态快照（GUI 实现类负责切回 EDT）。
 *
 * 运行：java BombGameServer [端口]   （默认 9900；端口 0 = 自动分配，供测试使用）
 */
public class BombGameServer {

    /** 服务器事件监听器：GUI 或命令行控制台实现，用于日志与状态推送 */
    public interface Listener {
        /** level: INFO / WARN / ERROR */
        void onLog(String level, String text);
        void onSnapshot(GameSnapshot snapshot);
    }

    public static final int DEFAULT_PORT = 9900;
    private static final int MAX_PACKET_SIZE = 8192;
    private static final int WORKER_THREADS = 8;

    /** 默认玩家超时：超过此时长无心跳/消息则视为掉线（可经 -Dbomb.user.timeout.ms 覆盖） */
    private static final long DEFAULT_USER_TIMEOUT_MS = Long.getLong("bomb.user.timeout.ms", 45000L);
    /** 默认清理线程检查间隔（可经 -Dbomb.janitor.interval.ms 覆盖） */
    private static final long DEFAULT_JANITOR_INTERVAL_MS = Long.getLong("bomb.janitor.interval.ms", 10000L);

    private final int requestedPort;
    private final long userTimeoutMs;
    private final long janitorIntervalMs;

    private final GameEngine engine = new GameEngine();
    private final Map<String, SocketAddress> addresses = new ConcurrentHashMap<>();
    private final Map<String, Integer> lastSeq = new ConcurrentHashMap<>();   // 每玩家最近处理的 GUESS 序号（去重）
    private final Map<String, Long> lastSeen = new ConcurrentHashMap<>();     // 每玩家最近活跃时间（心跳）

    private DatagramSocket socket;
    private ExecutorService workers;
    private ScheduledExecutorService janitor;
    private volatile boolean running;
    private volatile Listener listener;
    private volatile int boundPort;
    private volatile boolean gameOverSent;
    private final CountDownLatch startedLatch = new CountDownLatch(1);

    public BombGameServer(int port) {
        this(port, DEFAULT_USER_TIMEOUT_MS, DEFAULT_JANITOR_INTERVAL_MS);
    }

    /** 可指定超时/清理间隔（便于测试用短超时快速验证掉线清理） */
    public BombGameServer(int port, long userTimeoutMs, long janitorIntervalMs) {
        this.requestedPort = port;
        this.userTimeoutMs = userTimeoutMs;
        this.janitorIntervalMs = janitorIntervalMs;
    }

    public void setListener(Listener l) { this.listener = l; }

    // ==================== 生命周期 ==================== 

    /** 启动服务器（阻塞直到停止）。端口绑定失败抛 IllegalStateException。 */
    public void start() {
        try {
            socket = new DatagramSocket(requestedPort);
        } catch (SocketException e) {
            log("ERROR", "端口 " + requestedPort + " 绑定失败: " + e.getMessage());
            throw new IllegalStateException("端口绑定失败: " + requestedPort, e);
        }
        boundPort = socket.getLocalPort();
        running = true;

        workers = Executors.newFixedThreadPool(WORKER_THREADS, r -> {
            Thread t = new Thread(r, "bomb-worker");
            t.setDaemon(true);
            return t;
        });
        janitor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "bomb-janitor");
            t.setDaemon(true);
            return t;
        });
        janitor.scheduleWithFixedDelay(this::janitorTick, janitorIntervalMs, janitorIntervalMs, TimeUnit.MILLISECONDS);

        log("INFO", "UDP 数字炸弹服务器已启动，监听端口 " + boundPort);
        startedLatch.countDown();

        // 启动后立即推送一次初始状态，使界面（状态徽章/玩家列表）即刻同步
        Listener l0 = listener;
        if (l0 != null) l0.onSnapshot(engine.snapshot());

        try {
            byte[] buf = new byte[MAX_PACKET_SIZE];
            while (running) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                socket.receive(p);
                final byte[] data = Arrays.copyOf(p.getData(), p.getLength());
                final SocketAddress from = p.getSocketAddress();
                workers.submit(() -> handlePacket(data, from)); // 多线程处理客户端请求
            }
        } catch (IOException e) {
            if (running) log("ERROR", "接收循环异常: " + e.getMessage());
        } finally {
            stop();
        }
    }

    /** 停止服务器（幂等；接收线程退出时也会调用） */
    public synchronized void stop() {
        if (!running) return;
        running = false;
        // 先广播“服务器要停了”，让在线客户端立刻回到待加入态；
        // 否则客户端要等下一次猜测 ACK 超时（约 7 秒）才会发现服务器已经没了
        broadcast(new GameMessage(GameMessage.Command.DISCONNECT, "server", "服务器已停止"));
        if (janitor != null) janitor.shutdownNow();
        if (workers != null) workers.shutdownNow();
        if (socket != null && !socket.isClosed()) socket.close();
        log("INFO", "服务器已停止");
    }

    public boolean awaitStarted(long timeoutMs) throws InterruptedException {
        return startedLatch.await(timeoutMs, TimeUnit.MILLISECONDS);
    }

    public boolean isRunning() { return running; }
    public int getBoundPort() { return boundPort; }
    public Collection<String> getPlayerNames() { return engine.getPlayerNames(); }

    // ==================== 对局控制 ==================== 

    /** 开始新一局（服务器界面按钮 / 测试调用）。成功返回 true。 */
    public synchronized boolean startNewGame() {
        if (!running) {
            log("WARN", "开始失败：服务器未启动");
            return false;
        }
        GameEngine.StartResult r = engine.startGame();
        if (r == GameEngine.StartResult.NOT_ENOUGH_PLAYERS) {
            log("WARN", "开始失败：至少需要 2 名玩家（当前 " + engine.getPlayerCount() + " 人）");
            return false;
        }
        if (r == GameEngine.StartResult.ALREADY_PLAYING) {
            log("WARN", "开始失败：本局正在进行中");
            return false;
        }
        gameOverSent = false;
        log("INFO", "🎮 第 " + engine.getRoundNumber() + " 局开始！规则：1–1000 轮流猜，命中炸弹者淘汰，剩唯一赢家");
        afterStateChange();
        return true;
    }

    // ==================== 报文处理（临界区串行） ==================== 

    private void handlePacket(byte[] data, SocketAddress from) {
        try {
            Object obj = Translate.fromBytes(data);
            if (!(obj instanceof GameMessage)) return;
            GameMessage msg = (GameMessage) obj;
            touch(msg.getSender());
            switch (msg.getCommand()) {
                case JOIN:            handleJoin(msg, from); break;
                case LEAVE:           handleLeave(msg, from); break;
                case GUESS:           handleGuess(msg, from); break;
                case STATE_REQUEST:   send(engineSnapshot(), from); break;
                case HEARTBEAT:       break; // touch 已刷新活跃时间
                default:              break;
            }
        } catch (Exception e) {
            log("ERROR", "处理报文失败: " + e.getMessage());
        }
    }

    private synchronized void handleJoin(GameMessage msg, SocketAddress from) {
        String name = msg.getSender();
        GameEngine.JoinResult r = engine.join(name);
        if (r == GameEngine.JoinResult.INVALID_NAME) {
            send(new GameMessage(GameMessage.Command.JOIN_FAIL, "server", "昵称不能为空且不超过 " + GameEngine.MAX_NAME_LENGTH + " 个字符"), from);
            return;
        }
        if (r == GameEngine.JoinResult.ALREADY_IN_GAME) {
            send(new GameMessage(GameMessage.Command.JOIN_FAIL, "server", "你已在本局游戏中，请等待本局结束再加入"), from);
            return;
        }
        addresses.put(name, from);
        lastSeq.remove(name);
        lastSeen.put(name, System.currentTimeMillis());
        log("INFO", "玩家加入: " + name + "（当前 " + engine.getPlayerCount() + " 人在线）");
        GameMessage ok = new GameMessage(GameMessage.Command.JOIN_OK, "server", "欢迎 " + name + " 加入数字炸弹！");
        ok.setReceiver(name);
        send(ok, from);
        afterStateChange();
    }

    private synchronized void handleLeave(GameMessage msg, SocketAddress from) {
        String name = msg.getSender();
        boolean removed = engine.leave(name);
        addresses.remove(name);
        lastSeq.remove(name);
        lastSeen.remove(name);
        if (removed) log("INFO", "玩家退出: " + name);
        afterStateChange();
    }

    private synchronized void handleGuess(GameMessage msg, SocketAddress from) {
        String name = msg.getSender();
        int seq = msg.getSeq();

        // UDP 重发/重复报文去重：seq 不大于最近已处理序号时只补发 ACK，不重复执行
        Integer last = lastSeq.get(name);
        if (last != null && seq <= last) {
            send(ack(name, seq, true, "重复请求，已确认", msg.getNumber()), from);
            return;
        }

        GameEngine.GuessOutcome out = engine.guess(name, msg.getNumber());
        if (!out.isSuccess()) {
            send(ack(name, seq, false, errorText(out.getError(), engine.snapshot()), msg.getNumber()), from);
            return;
        }
        lastSeq.put(name, seq);

        // 1) 给猜测者 ACK（确认已处理）
        send(ack(name, seq, true, verdictText(out.getVerdict()), msg.getNumber()), from);

        // 2) 向所有客户端广播结果与最新状态（全局同步）
        GameMessage result = new GameMessage(GameMessage.Command.RESULT, name, verdictText(out.getVerdict()));
        result.setReceiver("ALL");
        result.setNumber(msg.getNumber());
        result.setVerdict(out.getVerdict());
        broadcast(result);

        log("INFO", name + " 猜 " + msg.getNumber() + " → " + verdictText(out.getVerdict())
                + "（累计 " + out.getGuessCount() + " 次）");
        if (out.getVerdict() == GameSnapshot.Verdict.BOMB) {
            log("WARN", "💥 " + name + " 命中炸弹，被淘汰！剩余 " + engine.getAliveCount() + " 人");
        }
        afterStateChange();
    }

    // ==================== 状态广播 ==================== 

    /** 状态变更后的统一收尾：对局结束时广播 GAME_OVER（含统计），并广播最新 STATE */
    private void afterStateChange() {
        if (engine.getPhase() == GameSnapshot.Phase.OVER && !gameOverSent) {
            gameOverSent = true;
            GameSnapshot s = engine.snapshot(); // OVER 阶段快照已公开炸弹
            GameMessage over = new GameMessage(GameMessage.Command.GAME_OVER, "server",
                    s.getWinner() == null ? "本局结束（无人获胜）" : "🏆 本局赢家: " + s.getWinner());
            over.setReceiver("ALL");
            over.setSnapshot(s);
            broadcast(over);
            log("INFO", "本局结束：赢家 " + (s.getWinner() == null ? "无" : s.getWinner())
                    + "，炸弹是 " + s.getBomb());
            for (GameSnapshot.PlayerView v : s.getPlayers()) {
                String tag = v.getName().equals(s.getWinner()) ? " 🏆 赢家"
                        : (v.isAlive() ? "" : "（淘汰）");
                log("INFO", "  统计: " + v.getName() + " 猜测 " + v.getGuessCount() + " 次" + tag);
            }
        }
        pushState();
    }

    private void pushState() {
        GameMessage state = new GameMessage(GameMessage.Command.STATE, "server", "状态同步");
        state.setReceiver("ALL");
        state.setSnapshot(engine.snapshot());
        broadcast(state);
        Listener l = listener;
        if (l != null) l.onSnapshot(engine.snapshot());
    }

    private void broadcast(GameMessage msg) {
        for (SocketAddress addr : addresses.values()) {
            send(msg, addr);
        }
    }

    private synchronized void send(GameMessage msg, SocketAddress addr) {
        try {
            byte[] data = Translate.toBytes(msg);
            if (data.length > MAX_PACKET_SIZE) {
                log("ERROR", "报文过大（" + data.length + " 字节），已丢弃");
                return;
            }
            socket.send(new DatagramPacket(data, data.length, addr));
        } catch (IOException e) {
            log("ERROR", "发送消息失败: " + e.getMessage());
        }
    }

    private GameMessage engineSnapshot() {
        GameMessage state = new GameMessage(GameMessage.Command.STATE, "server", "状态同步");
        state.setSnapshot(engine.snapshot());
        return state;
    }

    private GameMessage ack(String toUser, int seq, boolean ok, String text, int number) {
        GameMessage m = new GameMessage(GameMessage.Command.GUESS_ACK, "server", text);
        m.setReceiver(toUser);
        m.setSeq(seq);
        m.setAckOk(ok);
        m.setNumber(number);
        return m;
    }

    // ==================== 心跳与掉线清理 ==================== 

    private void touch(String sender) {
        if (sender != null && addresses.containsKey(sender)) {
            lastSeen.put(sender, System.currentTimeMillis());
        }
    }

    private synchronized void janitorTick() {
        if (!running) return;
        long now = System.currentTimeMillis();
        List<String> timedOut = new ArrayList<>();
        for (Map.Entry<String, Long> e : lastSeen.entrySet()) {
            if (now - e.getValue() > userTimeoutMs) timedOut.add(e.getKey());
        }
        for (String name : timedOut) {
            boolean playing = engine.getPhase() == GameSnapshot.Phase.PLAYING;
            engine.leave(name); // PLAYING 中视为放弃判负离场；LOBBY/OVER 中直接移出
            addresses.remove(name);
            lastSeq.remove(name);
            lastSeen.remove(name);
            log("WARN", "玩家超时掉线（心跳丢失）: " + name + (playing ? "，判负离场" : ""));
        }
        if (!timedOut.isEmpty()) afterStateChange();
    }

    // ==================== 工具 ==================== 

    private void log(String level, String text) {
        Listener l = listener;
        if (l != null) {
            l.onLog(level, text);
        } else {
            System.out.println("[" + level + "] " + timeString() + " " + text);
        }
    }

    private static String timeString() {
        return new SimpleDateFormat("HH:mm:ss").format(new Date());
    }

    static String verdictText(GameSnapshot.Verdict v) {
        switch (v) {
            case TOO_HIGH: return "太大了";
            case TOO_LOW:  return "太小了";
            case BOMB:     return "💥 命中炸弹！";
            default:       return "";
        }
    }

    static String errorText(GameEngine.GuessError e, GameSnapshot s) {
        switch (e) {
            case NOT_PLAYING:   return "当前没有进行中的对局";
            case NOT_IN_GAME:   return "你不在本局游戏中或已被淘汰";
            case OUT_OF_RANGE:  return "数字必须在 " + GameEngine.MIN_NUMBER + "–" + GameEngine.MAX_NUMBER + " 之间";
            case NOT_YOUR_TURN: return "还没轮到你猜测";
            case OUT_OF_CURRENT_RANGE:
                return s == null ? "超出当前有效范围"
                        : "超出当前有效范围（" + s.getLowHint() + "–" + s.getHighHint() + "）";
            default:            return "猜测被拒绝";
        }
    }

    public static void main(String[] args) {
        int port = DEFAULT_PORT;
        for (String arg : args) {
            if (arg.startsWith("--")) continue; // 兼容 --headless 等标志位
            try {
                port = Integer.parseInt(arg);
            } catch (NumberFormatException e) {
                System.err.println("无效端口参数: " + arg);
                System.exit(1);
            }
        }
        BombGameServer server = new BombGameServer(port);
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
        try {
            server.start(); // 阻塞，日志输出到控制台
        } catch (IllegalStateException e) {
            System.exit(1);
        }
    }
}
