package utils;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 服务器核心：**与传输无关**的房间与对局逻辑。
 *
 * 这里只认 utils.ServerTransport / utils.Endpoint 两个抽象，完全不碰 socket：
 *   - 加入房间 / 中途离开 / 超时踢人 / 开始新局 / 猜测校验 / 状态广播
 *   - 心跳超时与掉线清理（UDP 靠心跳，TCP 还能靠 Endpoint.isAlive() 立即发现断连）
 * 想改规则改 utils.GameRules 或 configure.RULES；想换传输改 configure.PROTOCOL，
 * 本类一行都不用动——这就是把逻辑与传输分开的意义。
 *
 * 线程安全：所有状态变更方法都是 synchronized，传输层线程可并发调用。
 */
public class GameRoom implements ServerTransport.Listener {

    private final ServerTransport transport;
    private final GameEngine engine;
    private GameRules rules;   // 可在两局之间替换（setRules），见 configure.RULES
    private final long userTimeoutMs;
    private final long janitorIntervalMs;

    /** 玩家名 → 对端（UDP 是地址，TCP 是连接） */
    private final Map<String, Endpoint> endpoints = new ConcurrentHashMap<>();
    /**
     * 每玩家最近执行过的猜测序号（去重：客户端未收到 ACK 会重发同一个 seq）。
     *
     * 用**有界集合**而不是“最近序号水位线”：水位线会被一条伪造的超大 seq 永久污染，
     * 使该玩家之后所有正常 seq 都被判成重复、只回 ACK 却不执行，回合就此卡死。
     */
    private static final int RECENT_SEQ_LIMIT = 128;   // 足够覆盖“一次猜测最长的重发窗口”，又不会让内存无界增长
    private final Map<String, Set<Integer>> recentSeqs = new ConcurrentHashMap<>();
    /** 每玩家最近活跃时间（心跳） */
    private final Map<String, Long> lastSeen = new ConcurrentHashMap<>();

    private volatile boolean running;
    private volatile boolean gameOverSent;
    private volatile ServerEvents events;
    private ScheduledExecutorService janitor;

    public GameRoom(ServerTransport transport, GameRules rules,
                          long userTimeoutMs, long janitorIntervalMs) {
        this.transport = transport;
        this.rules = rules == null ? GameRules.standard() : rules;
        this.engine = new GameEngine(null, null, this.rules);
        this.userTimeoutMs = userTimeoutMs;
        this.janitorIntervalMs = janitorIntervalMs;
    }

    public GameRules getRules() {
        return rules;
    }

    /**
     * 更换游戏规则（数字范围 / 最少人数 / 昵称长度）。
     *
     * 允许在两局之间改：对局进行中改会让已经收窄的有效范围与新区间打架，因此直接拒绝，
     * 由调用方提示“请等本局结束后再改”。改完立刻广播新状态，
     * 各客户端的范围显示器会马上反映新区间。
     *
     * @return 是否已生效（对局进行中返回 false）
     */
    public synchronized boolean setRules(GameRules newRules) {
        if (newRules == null) {
            return false;
        }
        if (!engine.setRules(newRules)) {
            log("WARN", "改规则失败：本局正在进行中，请等本局结束后再改");
            return false;
        }
        this.rules = newRules;
        log("INFO", "游戏规则已更新：" + newRules);
        afterStateChange();
        return true;
    }

    public GameEngine getEngine() {
        return engine;
    }

    public Collection<String> getPlayerNames() {
        return engine.getPlayerNames();
    }

    public boolean isRunning() {
        return running;
    }

    public void setEvents(ServerEvents events) {
        this.events = events;
    }

    // ==================== 生命周期 ====================

    /** 启动房间侧的后台任务（掉线清理）；传输层由外部负责启动 */
    public void start() {
        running = true;
        janitor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "bomb-janitor");
            t.setDaemon(true);
            return t;
        });
        janitor.scheduleWithFixedDelay(this::janitorTick, janitorIntervalMs, janitorIntervalMs, TimeUnit.MILLISECONDS);
        log("INFO", "房间已就绪（" + rules + "）");
    }

    /**
     * 停止前通知在线客户端：UDP 下服务器消失时客户端无从感知，只能干等 ACK 超时，
     * 因此由服务器主动广播 DISCONNECT。两种传输共用这一条逻辑。
     */
    public void announceShutdown() {
        if (!running) {
            return;
        }
        transport.broadcast(new GameMessage(GameMessage.Command.DISCONNECT, "server", "服务器已停止"));
    }

    /** 停止后台任务（幂等） */
    public void shutdown() {
        running = false;
        if (janitor != null) {
            janitor.shutdownNow();
        }
    }

    // ==================== ServerTransport.Listener ====================

    @Override
    public void onLog(String level, String text) {
        log(level, text);
    }

    @Override
    public void onPacket(GameMessage msg, Endpoint from) {
        try {
            // 所有处理入口都用规整后的昵称当键：引擎按 trim 后的名字建档，
            // 房间的 endpoints / lastSeen / 去重表也必须用同一份键，否则 " 甲 " 这种带
            // 首尾空格的昵称会“能加入、却永远猜不了、心跳也刷不上（45 秒后被当成掉线）”。
            touch(normalizeName(msg.getSender()));
            switch (msg.getCommand()) {
                case JOIN:          handleJoin(msg, from); break;
                case LEAVE:         handleLeave(msg, from); break;
                case GUESS:         handleGuess(msg, from); break;
                case STATE_REQUEST: transport.send(stateMessage(), from); break;
                case HEARTBEAT:     break; // touch 已刷新活跃时间
                default:            break;
            }
        } catch (Exception e) {
            log("ERROR", "处理报文失败: " + e.getMessage());
        }
    }

    // ==================== 房间：加入 / 离开 / 开局 ====================

    /** 开始新一局（界面按钮 / 测试调用）。成功返回 true。 */
    public synchronized boolean startNewGame() {
        if (!running) {
            log("WARN", "开始失败：服务器未启动");
            return false;
        }
        GameEngine.StartResult r = engine.startGame();
        if (r == GameEngine.StartResult.NOT_ENOUGH_PLAYERS) {
            log("WARN", "开始失败：至少需要 " + rules.minPlayers + " 名玩家（当前 "
                    + engine.getPlayerCount() + " 人）");
            return false;
        }
        if (r == GameEngine.StartResult.ALREADY_PLAYING) {
            log("WARN", "开始失败：本局正在进行中");
            return false;
        }
        gameOverSent = false;
        log("INFO", "🎮 第 " + engine.getRoundNumber() + " 局开始！规则："
                + rules.minNumber + "–" + rules.maxNumber + " 轮流猜，命中炸弹者淘汰，剩唯一赢家");
        afterStateChange();
        return true;
    }

    private synchronized void handleJoin(GameMessage msg, Endpoint from) {
        String name = normalizeName(msg.getSender());
        GameEngine.JoinResult r = engine.join(name);
        if (r != GameEngine.JoinResult.OK) {
            transport.send(new GameMessage(GameMessage.Command.JOIN_FAIL, "server",
                    Texts.joinRejected(r, rules)), from);
            return;
        }
        endpoints.put(name, from);
        recentSeqs.remove(name);
        lastSeen.put(name, System.currentTimeMillis());
        // 对局中加入：进名单但不参战，下一局才上场（客户端的猜测按钮据此保持禁用）
        boolean waiting = engine.getPhase() == GameSnapshot.Phase.PLAYING;
        log("INFO", "玩家加入: " + name + "（当前 " + engine.getPlayerCount() + " 人在线）"
                + (waiting ? "，等下一局" : ""));
        GameMessage ok = new GameMessage(GameMessage.Command.JOIN_OK, "server",
                Texts.welcome(name, rules, waiting));
        ok.setReceiver(name);
        transport.send(ok, from);
        afterStateChange();
    }

    /** 记录已执行的序号，只保留最近 RECENT_SEQ_LIMIT 个（避免无限增长） */
    private void rememberSeq(String name, int seq) {
        Set<Integer> handled = recentSeqs.computeIfAbsent(name, k -> new LinkedHashSet<>());
        handled.add(seq);
        while (handled.size() > RECENT_SEQ_LIMIT) {
            Iterator<Integer> it = handled.iterator();
            it.next();
            it.remove();
        }
    }

    private synchronized void handleLeave(GameMessage msg, Endpoint from) {
        String name = normalizeName(msg.getSender());
        boolean removed = engine.leave(name);
        endpoints.remove(name);
        recentSeqs.remove(name);
        lastSeen.remove(name);
        if (removed) {
            log("INFO", "玩家退出: " + name);
        }
        afterStateChange();
    }

    // ==================== 猜测 ====================

    private synchronized void handleGuess(GameMessage msg, Endpoint from) {
        String name = normalizeName(msg.getSender());
        int seq = msg.getSeq();

        // 重发/重复报文去重：见过同一个 seq 就只补发 ACK，不重复执行。
        // 注意只看“是否执行过这一个 seq”，不看大小关系——序号大小完全由客户端决定，
        // 用大小关系判重等于把服务端状态交给客户端（伪造一个大值即可冻结该玩家）。
        Set<Integer> handled = recentSeqs.get(name);
        if (handled != null && handled.contains(seq)) {
            transport.send(ack(name, seq, true, "重复请求，已确认", msg.getNumber()), from);
            return;
        }

        GameEngine.GuessOutcome out = engine.guess(name, msg.getNumber());
        if (!out.isSuccess()) {
            transport.send(ack(name, seq, false, Texts.guessError(out.getError(), engine.snapshot(), rules), msg.getNumber()), from);
            return;
        }
        rememberSeq(name, seq);

        // 1) 给猜测者 ACK（确认已处理）
        transport.send(ack(name, seq, true, Texts.verdict(out.getVerdict()), msg.getNumber()), from);

        // 2) 向所有客户端广播结果与最新状态（全局同步）
        GameMessage result = new GameMessage(GameMessage.Command.RESULT, name, Texts.verdict(out.getVerdict()));
        result.setReceiver("ALL");
        result.setNumber(msg.getNumber());
        result.setVerdict(out.getVerdict());
        broadcast(result);

        log("INFO", name + " 猜 " + msg.getNumber() + " → " + Texts.verdict(out.getVerdict())
                + "（累计 " + out.getGuessCount() + " 次）");
        if (out.getVerdict() == GameSnapshot.Verdict.BOMB) {
            log("WARN", "💥 " + name + " 命中炸弹，被淘汰！剩余 " + engine.getAliveCount() + " 人");
        }
        afterStateChange();
    }

    // ==================== 状态广播 ====================

    /** 状态变更后的统一收尾：对局结束时广播 GAME_OVER（含统计），再广播最新 STATE */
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
        GameMessage state = stateMessage();
        state.setReceiver("ALL");
        broadcast(state);
        ServerEvents e = events;
        if (e != null) {
            e.onSnapshot(engine.snapshot());
        }
    }

    private void broadcast(GameMessage msg) {
        transport.broadcast(msg);
    }

    private GameMessage stateMessage() {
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

    private static String normalizeName(String raw) {
        return raw == null ? "" : raw.trim();
    }

    private void touch(String sender) {
        if (sender != null && endpoints.containsKey(sender)) {
            lastSeen.put(sender, System.currentTimeMillis());
        }
    }

    /**
     * 清理线程：两种掉线都能识别。
     *   1) 传输层报告对端已不可用（TCP 断开时 Endpoint.isAlive() 立即为 false）；
     *   2) 心跳超时（UDP 无连接，只能靠这个）。
     */
    private synchronized void janitorTick() {
        if (!running) {
            return;
        }
        long now = System.currentTimeMillis();
        List<String> gone = new ArrayList<>();
        for (Map.Entry<String, Endpoint> e : endpoints.entrySet()) {
            Endpoint ep = e.getValue();
            boolean dead = ep != null && !ep.isAlive();
            boolean silent = now - lastSeen.getOrDefault(e.getKey(), now) > userTimeoutMs;
            if (dead || silent) {
                gone.add(e.getKey());
            }
        }
        for (String name : gone) {
            boolean playing = engine.getPhase() == GameSnapshot.Phase.PLAYING;
            engine.leave(name); // PLAYING 中视为放弃判负离场；LOBBY/OVER 中直接移出
            endpoints.remove(name);
            recentSeqs.remove(name);
            lastSeen.remove(name);
            log("WARN", "玩家掉线: " + name + (playing ? "，判负离场" : ""));
        }
        if (!gone.isEmpty()) {
            afterStateChange();
        }
    }

    // ==================== 工具 ====================

    private void log(String level, String text) {
        ServerEvents e = events;
        if (e != null) {
            e.onLog(level, text);
        } else {
            System.out.println("[" + level + "] " + timeString() + " " + text);
        }
    }

    private static String timeString() {
        return new SimpleDateFormat("HH:mm:ss").format(new Date());
    }

}
