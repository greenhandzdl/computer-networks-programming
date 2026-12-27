package utils.room;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import utils.game.GameEngine;
import utils.game.GameRules;
import utils.game.Names;
import utils.game.Texts;
import utils.net.Endpoint;
import utils.net.ServerTransport;
import utils.protocol.GameMessage;
import utils.protocol.GameSnapshot;
import utils.protocol.RoomInfo;

/**
 * 一个房间：玩家名单、对局引擎、房间内的广播与掉线清理。
 *
 * 与旧版的区别（多房间之后）：
 *   - 不再直连 transport 的“广播给所有人”，所有消息只发给**本房间的成员**，并带上房间号；
 *   - 不再自己起清理线程，由 {@link RoomManager} 定期调用 {@link #tick(long)}；
 *   - 不再直接面对界面，生命周期事件（有人进出、状态变化、开局倒计时）通过 {@link Host} 上报，
 *     由 RoomManager 决定“要不要解散这个房间、房间列表怎么推”。
 *
 * 房间自己的规则：对局进行中**不允许中途加入**；人数达到规则下限后自动开始倒计时开局。
 */
public class GameRoom {

    /** 房间的上层（RoomManager）：自己不做生命周期决策，只上报 */
    public interface Host {
        void onRoomChanged(GameRoom room);

        void onSnapshot(GameRoom room, GameSnapshot snapshot);

        void onLog(String level, String text);
    }

    private final String id;
    private final String name;
    private final ServerTransport transport;
    private final GameEngine engine;
    private final long userTimeoutMs;
    private final long autoStartDelayMs;
    private GameRules rules;

    /**
     * 会话表：谁在线、谁是房主、谁刚猜过什么。
     * 成员增删、心跳巡检、报文去重都由 {@link RoomMembers} 负责，
     * GameRoom 只管对局流程（猜测、回合、广播、生命周期）。
     */
    private final RoomMembers members = new RoomMembers();

    private volatile boolean running;
    private volatile boolean gameOverSent;
    private volatile Host host;

    /** 自动开局时刻；0 表示当前没有倒计时 */
    private long autoStartAt;
    /** 房间只剩一个人的起始时刻；0 表示不是单人房 */
    private long soloSince;
    /** 上一次推给客户端的倒计时文字，用于“秒数变了才推”去抖 */
    private String lastCountdown = "";

    public GameRoom(String id, String name, ServerTransport transport, GameRules rules,
                    long userTimeoutMs, long autoStartDelayMs) {
        this(id, name, transport, rules, userTimeoutMs, autoStartDelayMs, null);
    }

    /**
     * 测试用：可以固定炸弹（null = 真随机）。
     * 随机炸弹会让“猜一次之后回合该轮到谁”这类断言时好时坏，测试必须能锁死它。
     */
    public GameRoom(String id, String name, ServerTransport transport, GameRules rules,
                    long userTimeoutMs, long autoStartDelayMs, Integer forcedBomb) {
        this.id = id;
        this.name = (name == null || name.trim().isEmpty()) ? id : name.trim();
        this.transport = transport;
        this.rules = rules == null ? GameRules.standard() : rules;
        this.engine = new GameEngine(null, forcedBomb, this.rules);
        this.userTimeoutMs = userTimeoutMs;
        this.autoStartDelayMs = Math.max(0, autoStartDelayMs);
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public GameRules getRules() {
        return rules;
    }

    public GameEngine getEngine() {
        return engine;
    }

    public void setHost(Host host) {
        this.host = host;
    }

    public boolean isRunning() {
        return running;
    }

    public int getPlayerCount() {
        return engine.getPlayerCount();
    }

    public Collection<String> getPlayerNames() {
        return engine.getPlayerNames();
    }

    public GameSnapshot.Phase getPhase() {
        return engine.getPhase();
    }

    /** 房间只剩一个人的持续时长（毫秒）；不是单人房时返回 0 */
    public long getSoloMillis(long now) {
        return soloSince == 0 ? 0 : Math.max(0, now - soloSince);
    }

    /** 房间列表里的一行 */
    public RoomInfo getRoomInfo(long now) {
        Integer secs = autoStartAt == 0 ? null
                : (int) Math.ceil(Math.max(0, autoStartAt - now) / 1000.0);
        return new RoomInfo(id, name, engine.getPlayerCount(), rules.minPlayers,
                engine.getPhase(), engine.getRoundNumber(), secs);
    }

    // ==================== 生命周期 ====================

    public void start() {
        running = true;
        log("INFO", "房间 " + id + "（" + name + "）已就绪：" + rules);
    }

    /** 停止：通知房间内所有客户端，然后置为不再接受处理（幂等） */
    public void shutdown() {
        if (!running) {
            return;
        }
        running = false;
        GameMessage bye = new GameMessage(GameMessage.Command.ROOM_CLOSED, "server", "房间已关闭");
        broadcastToMembers(bye);
    }

    /** 服务器整体停止时通知本房间成员 */
    public void announceShutdown() {
        if (!running) {
            return;
        }
        broadcastToMembers(new GameMessage(GameMessage.Command.DISCONNECT, "server", "服务器已停止"));
    }

    // ==================== 报文入口（由 RoomManager 路由过来） ====================

    public void onPacket(GameMessage msg, Endpoint from) {
        try {
            members.touch(Names.normalize(msg.getSender()), System.currentTimeMillis());
            // 加入/退出由 RoomManager 统一处理（它还要维护“谁在哪个房间”的路由表），
            // 这里只处理“房间内部”的报文。
            switch (msg.getCommand()) {
                case GUESS:         handleGuess(msg, from); break;
                case STATE_REQUEST: sendTo(msg.getSender(), stateMessage()); break;
                case HEARTBEAT:     break; // touch 已刷新活跃时间
                default:            break;
            }
        } catch (Exception e) {
            log("ERROR", "房间 " + id + " 处理报文失败: " + e.getMessage());
        }
    }

    // ==================== 加入 / 离开 ====================

    /**
     * 加入房间。三条规矩：
     *   1) 对局进行中不允许加入（返回 false，由调用方回 JOIN_FAIL）；
     *   2) 同一个人反复加入是幂等的（补一份最新状态，不重复建号）；
     *   3) 同一昵称换了端点（断线重连）时，新端点顶替旧端点。
     */
    public synchronized boolean join(String rawName, Endpoint from, StringBuilder reason) {
        String name = Names.normalize(rawName);
        if (engine.getPhase() == GameSnapshot.Phase.PLAYING) {
            reason.append("房间 " + id + " 正在进行第 " + engine.getRoundNumber() + " 局，不能中途加入");
            return false;
        }
        GameEngine.JoinResult r = engine.join(name);
        if (r != GameEngine.JoinResult.OK) {
            reason.append(Texts.joinRejected(r, rules));
            return false;
        }
        members.bind(name, from, System.currentTimeMillis());
        log("INFO", "玩家加入 " + id + "：" + name + "（房间 " + engine.getPlayerCount() + " 人）");

        GameMessage ok = new GameMessage(GameMessage.Command.JOIN_OK, "server", Texts.welcome(name, rules));
        ok.setRoom(id);
        ok.setReceiver(name);
        ok.setSnapshot(engine.snapshot());
        transport.send(ok, from);
        afterStateChange();
        return true;
    }

    /**
     * 断线重连：同一个人换了端点（UDP 换了端口 / TCP 重连）。
     * 房间里的广播要发给新端点，否则他只能收到针对自己的单播 ACK、收不到任何广播。
     */
    public synchronized void rebind(String rawName, Endpoint from) {
        String name = Names.normalize(rawName);
        // rebind 只认已在册玩家：陌生人不能借别人的名字把自己的对端换进来
        members.rebind(name, from, System.currentTimeMillis());
    }

    /** 玩家离开（主动退出或被踢）：返回是否真的移除了 */
    public synchronized boolean leaveInternal(String name) {
        boolean removed = engine.leave(name);
        members.remove(name);
        if (removed) {
            log("INFO", "玩家退出 " + id + "：" + name + "（房间 " + engine.getPlayerCount() + " 人）");
            afterStateChange();
        }
        return removed;
    }

    // ==================== 猜测 ====================

    private synchronized void handleGuess(GameMessage msg, Endpoint from) {
        String name = Names.normalize(msg.getSender());
        int seq = msg.getSeq();

        // 重发/重复报文去重：见过同一个 seq 就只补发 ACK，不重复执行。
        // 重发/重复报文去重：这个 seq 已经成功执行过就只补发 ACK，不再执行一遍。
        // 注意只能查"已执行"的序号：被拒绝的猜测不占号，否则重发的报文会拿到假成功。
        if (members.seen(name, seq)) {
            transport.send(ack(name, seq, true, "重复请求，已确认", msg.getNumber()), from);
            return;
        }

        GameEngine.GuessOutcome out = engine.guess(name, msg.getNumber());
        if (!out.isSuccess()) {
            transport.send(ack(name, seq, false,
                    Texts.guessError(out.getError(), engine.snapshot(), rules), msg.getNumber()), from);
            return;
        }
        members.record(name, seq);   // 只有真的执行了才占号（见 RoomMembers.record 的说明）
        transport.send(ack(name, seq, true, Texts.verdict(out.getVerdict()), msg.getNumber()), from);

        GameMessage result = new GameMessage(GameMessage.Command.RESULT, name, Texts.verdict(out.getVerdict()));
        result.setRoom(id);
        result.setReceiver("ALL");
        result.setNumber(msg.getNumber());
        result.setVerdict(out.getVerdict());
        broadcastToMembers(result);

        log("INFO", name + " 猜 " + msg.getNumber() + " → " + Texts.verdict(out.getVerdict())
                + "（累计 " + out.getGuessCount() + " 次）");
        if (out.getVerdict() == GameSnapshot.Verdict.BOMB) {
            log("WARN", "💥 " + name + " 命中炸弹，被淘汰！剩余 " + engine.getAliveCount() + " 人");
        }
        afterStateChange();
    }

    // ==================== 开局 ====================

    /** 立刻开一局（房主/服务器按钮/测试调用）。成功返回 true。 */
    public synchronized boolean startNewGame() {
        if (!running) {
            log("WARN", "开始失败：房间未启动");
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
        autoStartAt = 0;
        lastCountdown = "";
        log("INFO", "🎮 房间 " + id + " 第 " + engine.getRoundNumber() + " 局开始！规则："
                + rules.minNumber + "–" + rules.maxNumber + " 轮流猜，命中炸弹者淘汰，剩唯一赢家");
        afterStateChange();
        return true;
    }

    /** 更换规则：两局之间生效，对局进行中返回 false */
    public synchronized boolean setRules(GameRules newRules) {
        if (newRules == null) {
            return false;
        }
        if (!engine.setRules(newRules)) {
            log("WARN", "改规则失败：本局正在进行中，请等本局结束后再改");
            return false;
        }
        this.rules = newRules;
        log("INFO", "房间 " + id + " 规则已更新：" + newRules);
        afterStateChange();
        return true;
    }

    // ==================== 定时任务（由 RoomManager 驱动） ====================

    /**
     * 每 tick 做三件事：清理掉线、推进开局倒计时、刷新大厅看得到的倒计时文字。
     * 由 RoomManager 的单个调度线程调用，因此这里不需要再起线程。
     */
    public synchronized void tick(long now) {
        if (!running) {
            return;
        }
        janitorTick(now);
        updateSoloSince(now);
        autoStartTick(now);
    }

    private void updateSoloSince(long now) {
        int players = engine.getPlayerCount();
        if (players == 1) {
            if (soloSince == 0) {
                soloSince = now;
            }
        } else {
            soloSince = 0;
        }
    }

    private void autoStartTick(long now) {
        if (engine.getPhase() == GameSnapshot.Phase.PLAYING) {
            autoStartAt = 0;
            return;
        }
        if (engine.getPlayerCount() < rules.minPlayers) {
            autoStartAt = 0;
            lastCountdown = "";
            return;
        }
        if (autoStartAt == 0) {
            autoStartAt = now + autoStartDelayMs;
            if (autoStartDelayMs == 0) {
                startNewGame();
                return;
            }
            log("INFO", "房间 " + id + " 人数已够，" + (autoStartDelayMs / 1000) + " 秒后自动开始（期间仍可加入）");
        }
        if (now >= autoStartAt) {
            startNewGame();
            return;
        }
        // 秒数变化时推一次状态，让房间内的客户端看到倒计时
        String text = getRoomInfo(now).statusText();
        if (!text.equals(lastCountdown)) {
            lastCountdown = text;
            pushState();
        }
    }

    /**
     * 清理线程：两种掉线都能识别。
     *   1) 传输层报告对端已不可用（TCP 断开时 Endpoint.isAlive() 立即为 false）；
     *   2) 心跳超时（UDP 无连接，只能靠这个）。
     * 被踢的玩家若正轮到出手，engine.leave 会把回合交给下一位。
     */
    private void janitorTick(long now) {
        List<String> gone = members.sweep(now, userTimeoutMs);
        for (String name : gone) {
            boolean playing = engine.getPhase() == GameSnapshot.Phase.PLAYING;
            engine.leave(name);
            members.remove(name);
            log("WARN", "玩家掉线 " + id + "：" + name + (playing ? "，判负离场，回合交给下一位" : ""));
        }
        if (!gone.isEmpty()) {
            afterStateChange();
        }
    }

    // ==================== 状态广播 ====================

    /** 状态变更后的统一收尾：对局结束时广播 GAME_OVER（含统计），再广播最新 STATE */
    private void afterStateChange() {
        if (engine.getPhase() == GameSnapshot.Phase.OVER && !gameOverSent) {
            gameOverSent = true;
            GameSnapshot s = engine.snapshot();
            GameMessage over = new GameMessage(GameMessage.Command.GAME_OVER, "server",
                    s.getWinner() == null ? "本局结束（无人获胜）" : "🏆 本局赢家: " + s.getWinner());
            over.setRoom(id);
            over.setReceiver("ALL");
            over.setSnapshot(s);
            broadcastToMembers(over);
            log("INFO", "本局结束：赢家 " + (s.getWinner() == null ? "无" : s.getWinner())
                    + "，炸弹是 " + s.getBomb());
        }
        pushState();
        Host h = host;
        if (h != null) {
            h.onRoomChanged(this);
        }
    }

    private void pushState() {
        GameMessage state = stateMessage();
        state.setReceiver("ALL");
        broadcastToMembers(state);
        Host h = host;
        if (h != null) {
            h.onSnapshot(this, engine.snapshot());
        }
    }

    /** 房间内的公共状态（带倒计时文字，方便客户端直接显示） */
    public GameSnapshot snapshot(long now) {
        GameSnapshot s = engine.snapshot();
        if (autoStartAt != 0 && engine.getPhase() != GameSnapshot.Phase.PLAYING) {
            s.setStartsInSeconds((int) Math.ceil(Math.max(0, autoStartAt - now) / 1000.0));
        }
        return s;
    }

    private GameMessage stateMessage() {
        GameMessage state = new GameMessage(GameMessage.Command.STATE, "server", "状态同步");
        state.setRoom(id);
        state.setSnapshot(snapshot(System.currentTimeMillis()));
        return state;
    }

    private GameMessage ack(String toUser, int seq, boolean ok, String text, int number) {
        GameMessage m = new GameMessage(GameMessage.Command.GUESS_ACK, "server", text);
        m.setRoom(id);
        m.setReceiver(toUser);
        m.setSeq(seq);
        m.setAckOk(ok);
        m.setNumber(number);
        return m;
    }

    /** 只发给本房间的某个成员 */
    public void sendTo(String name, GameMessage msg) {
        Endpoint ep = members.endpointOf(Names.normalize(name));
        if (ep != null) {
            msg.setRoom(id);
            transport.send(msg, ep);
        }
    }

    /** 只发给本房间的成员（多房间之后不能再“全服广播”） */
    private void broadcastToMembers(GameMessage msg) {
        msg.setRoom(id);
        for (Endpoint ep : members.endpoints()) {
            transport.send(msg, ep);
        }
    }

    // ==================== 工具 ====================

    private void log(String level, String text) {
        Host h = host;
        if (h != null) {
            h.onLog(level, "[" + id + "] " + text);
        } else {
            System.out.println("[" + level + "] " + text);
        }
    }
}
