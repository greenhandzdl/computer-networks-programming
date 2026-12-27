package utils.client;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import utils.game.GameEngine;
import utils.game.GameRules;
import utils.game.Texts;
import utils.net.ClientTransport;
import utils.protocol.GameMessage;
import utils.protocol.GameSnapshot;
import utils.protocol.RoomInfo;

/**
 * 客户端逻辑（不依赖 Swing）：连接服务器 → 大厅挑房间 → 进房对局 → 退出/断线恢复。
 *
 * 界面（BombGameClient）只做两件事：
 *   1. 实现 {@link Listener}，收到事件后按 {@link #status()} 等 getter 把界面重画一遍；
 *   2. 用户操作（点【加入游戏】/【猜！】等）调用本类的方法。
 * 规则校验、超时看门狗、猜测去重都在这里：改玩法/修逻辑只动这个类，并有单测覆盖。
 *
 * 线程模型：收报在传输层的接收线程，超时在定时器线程；所有可变状态都由
 * {@code synchronized (lock)} 串行保护。Listener 回调可能在锁内触发，实现方只应把
 * 工作丢到 EDT（SwingUtilities.invokeLater），不要阻塞或做重活。
 */
public final class ClientSession {

    /** 客户端连接所处的阶段（界面据此显示顶栏徽章与按钮文字） */
    public enum Status { IDLE, LOBBY, IN_ROOM, FAILED }

    /** 日志分类，界面按分类上色 */
    public enum LogKind { SYSTEM, INFO, WARN, ERROR, MY_GUESS, TOO_LOW, TOO_HIGH, BOMB, JOIN, WIN }

    /** 事件回调（在收报线程/超时线程触发；界面实现负责切回 EDT） */
    public interface Listener {
        /** 连接阶段、快照、猜测可用性等“界面需要重画”的变化 */
        void onStatusChanged();

        /** 大厅收到最新房间列表 */
        void onRooms(List<RoomInfo> rooms);

        /** 追加一行日志 */
        void onLog(LogKind kind, String text);

        /** 需要用户确认的重要提示；warning=true 用警告图标，否则用错误图标 */
        void onNotice(String title, String message, boolean warning);

        /** 选房动作的反馈（如加入失败的原因），显示在选房窗口的状态行 */
        void onRoomAction(String message, boolean error);
    }

    /** 传输层工厂：把“UDP 还是 TCP”留给 configure 决定，本类只依赖接口，方便测试 */
    public interface TransportFactory {
        ClientTransport create(String host, int port) throws Exception;
    }

    /** 默认 3 秒内服务器没回应就判定连接失效 */
    public static final long DEFAULT_TIMEOUT_MS = 3000L;

    private final TransportFactory factory;
    private final String protocolName;
    private final GameRules rules;
    private final Listener listener;
    private final ScheduledExecutorService timer;
    private final long requestTimeoutMs;

    private final Object lock = new Object();
    private ClientTransport transport;
    private int generation;          // 每换一次连接就自增：旧连接迟到的报文据此全部丢弃
    private ScheduledFuture<?> watchdog;
    private Status status = Status.IDLE;
    private String playerName;
    private String roomId;
    private GameSnapshot snapshot;
    private List<RoomInfo> rooms = new ArrayList<>();
    private Integer pendingGuessSeq;
    private boolean syncPending;
    private String lastHost = "";
    private int lastPort;

    public ClientSession(TransportFactory factory, String protocolName, GameRules rules, Listener listener) {
        this(factory, protocolName, rules, listener, DEFAULT_TIMEOUT_MS);
    }

    /** 测试用：可以缩短等待时间，不必真等 3 秒 */
    public ClientSession(TransportFactory factory, String protocolName, GameRules rules, Listener listener,
                         long requestTimeoutMs) {
        this.factory = factory;
        this.protocolName = protocolName == null ? "" : protocolName;
        this.rules = rules == null ? GameRules.standard() : rules;
        this.listener = listener;
        this.requestTimeoutMs = Math.max(50L, requestTimeoutMs);
        this.timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "client-session-watchdog");
            t.setDaemon(true);
            return t;
        });
    }

    // ==================== 给界面读取的状态 ====================

    public Status status() { synchronized (lock) { return status; } }

    public String playerName() { synchronized (lock) { return playerName; } }

    public String roomId() { synchronized (lock) { return roomId; } }

    public GameSnapshot snapshot() { synchronized (lock) { return snapshot; } }

    /** 最近一次收到的房间列表（拷贝，界面随便遍历） */
    public List<RoomInfo> rooms() { synchronized (lock) { return new ArrayList<>(rooms); } }

    public boolean isInRoom() { synchronized (lock) { return status == Status.IN_ROOM; } }

    /** 猜测输入框能不能打字：在对局中、自己还活着 */
    public boolean isGuessInputEnabled() { synchronized (lock) { return canTypeGuessLocked(); } }

    /** 【猜！】能不能点：能打字 + 轮到自己 + 上一次猜测已收到回执 */
    public boolean isGuessButtonEnabled() {
        synchronized (lock) {
            return canTypeGuessLocked() && pendingGuessSeq == null && playerName != null
                    && playerName.equals(snapshot.getCurrentPlayer());
        }
    }

    /** 【同步状态】/【退出对局】只在房间里可用 */
    public boolean isInRoomControlsEnabled() { synchronized (lock) { return status == Status.IN_ROOM; } }

    private boolean canTypeGuessLocked() {
        if (status != Status.IN_ROOM || snapshot == null || playerName == null) {
            return false;
        }
        GameSnapshot.PlayerView me = snapshot.findPlayer(playerName);
        return me != null && me.isAlive() && snapshot.getPhase() == GameSnapshot.Phase.PLAYING;
    }

    // ==================== 用户操作 ====================

    /**
     * 连接服务器并进入大厅（连上后立刻请求房间列表）。
     * 昵称/地址/端口由界面原样传入，合法性在这里统一校验。
     */
    public void connect(String nickname, String host, String portText) {
        synchronized (lock) {
            String name = nickname == null ? "" : nickname.trim();
            String h = host == null ? "" : host.trim();
            int port = parsePort(portText);
            if (name.isEmpty() || h.isEmpty() || port <= 0) {
                emitLog(LogKind.WARN, "请填写昵称、服务器地址和有效端口（1–65535）。");
                emitNotice("输入不完整", "请填写昵称、服务器地址和有效端口（1–65535）。", true);
                return;
            }
            closeTransportLocked();          // 旧连接（如果有）连同看门狗一起作废
            lastHost = h;
            lastPort = port;
            final int gen = generation;
            ClientTransport t;
            try {
                t = factory.create(h, port);
            } catch (Exception ex) {
                status = Status.FAILED;
                emitLog(LogKind.ERROR, "连接 " + h + ":" + port + " 失败：" + ex.getMessage());
                emitNotice("连接失败", "无法连接 " + protocolName + " 服务器 " + h + ":" + port + "\n\n"
                        + ex.getMessage() + "\n\n请确认服务器已启动、地址与端口正确。", false);
                emitStatus();
                return;
            }
            transport = t;
            playerName = name;
            try {
                t.setHandler(msg -> onMessage(gen, msg));
                t.setMyName(name);
                t.start();
            } catch (RuntimeException ex) {
                transport = null;
                try { t.close(); } catch (RuntimeException ignored) { }
                status = Status.FAILED;
                emitLog(LogKind.ERROR, "连接 " + h + ":" + port + " 失败：" + ex.getMessage());
                emitNotice("连接失败", "无法启动 " + protocolName + " 客户端：" + ex.getMessage()
                        + "\n\n请确认服务器已启动、地址与端口正确。", false);
                emitStatus();
                return;
            }
            status = Status.LOBBY;
            t.send(new GameMessage(GameMessage.Command.ROOM_LIST_REQUEST, name, ""));
            armWatchdog(gen);
            emitLog(LogKind.SYSTEM, "已连接 " + protocolName + " 服务器 " + h + ":" + port + "，正在获取房间列表…");
            emitStatus();
        }
    }

    /** 刷新房间列表（大厅里用；对局中忽略） */
    public void requestRooms() {
        synchronized (lock) {
            if (transport == null || status != Status.LOBBY) {
                return;
            }
            transport.send(new GameMessage(GameMessage.Command.ROOM_LIST_REQUEST, playerName, ""));
            armWatchdog(generation);
        }
    }

    /** 自己开一局（房间名留空就用“我的房间”）；成功与否由服务器回 JOIN_OK / JOIN_FAIL */
    public void createRoom(String roomName) {
        synchronized (lock) {
            if (transport == null || status != Status.LOBBY) {
                return;
            }
            String name = roomName == null || roomName.trim().isEmpty() ? "我的房间" : roomName.trim();
            transport.send(new GameMessage(GameMessage.Command.ROOM_CREATE, playerName, name));
            armWatchdog(generation);
        }
    }

    /** 加入指定房间；成功与否由服务器回 JOIN_OK / JOIN_FAIL */
    public void joinRoom(String id) {
        synchronized (lock) {
            if (transport == null || status != Status.LOBBY) {
                return;
            }
            String target = id == null ? "" : id.trim();
            if (target.isEmpty()) {
                return;
            }
            transport.send(new GameMessage(GameMessage.Command.JOIN, playerName, "").setRoom(target));
            armWatchdog(generation);
        }
    }

    /**
     * 退出对局：通知服务器离开，然后彻底断开连接、把状态恢复成“未连接”。
     * 不走“留在大厅”的半连接状态，避免 socket 与界面停在中间态。
     */
    public void leaveRoom() {
        synchronized (lock) {
            if (transport == null) {
                return;
            }
            boolean wasInRoom = status == Status.IN_ROOM;
            if (wasInRoom) {
                transport.send(new GameMessage(GameMessage.Command.LEAVE, playerName, ""));
            }
            emitLog(LogKind.SYSTEM, wasInRoom ? "已退出对局，连接已关闭。" : "已断开连接。");
            closeTransportLocked();
            status = Status.IDLE;
            emitStatus();
        }
    }

    /** 主动请求一次最新状态（丢包后对齐用） */
    public void sync() {
        synchronized (lock) {
            if (transport == null || status != Status.IN_ROOM) {
                return;
            }
            syncPending = true;
            transport.send(new GameMessage(GameMessage.Command.STATE_REQUEST, playerName, ""));
        }
    }

    /**
     * 提交一次猜测：本地不合法就不发送并返回 false（界面保留输入让用户改）；
     * 发送成功返回 true，在收到对应 seq 的 GUESS_ACK 之前不能再次提交。
     */
    public boolean submitGuess(String text) {
        synchronized (lock) {
            if (transport == null || status != Status.IN_ROOM || pendingGuessSeq != null) {
                return false;
            }
            String raw = text == null ? "" : text.trim();
            int number;
            try {
                number = Integer.parseInt(raw);
            } catch (NumberFormatException ex) {
                emitLog(LogKind.ERROR, "请输入有效数字");
                return false;
            }
            if (number < rules.minNumber || number > rules.maxNumber) {
                emitLog(LogKind.ERROR, Texts.guessError(GameEngine.GuessError.OUT_OF_RANGE, snapshot, rules));
                return false;
            }
            if (snapshot != null && (number < snapshot.getLowHint() || number > snapshot.getHighHint())) {
                emitLog(LogKind.ERROR, "超出当前有效范围 " + snapshot.getLowHint() + "–" + snapshot.getHighHint()
                        + "：范围外的数字不可能命中");
                return false;
            }
            int seq = transport.nextSeq();
            pendingGuessSeq = seq;
            transport.sendGuess(number, seq);
            emitLog(LogKind.MY_GUESS, "我 猜 " + number + " …（等待服务器确认）");
            emitStatus();
            return true;
        }
    }

    /** 窗口关闭时调用：尽力通知服务器并释放线程（不触发任何界面回调） */
    public void shutdown() {
        synchronized (lock) {
            if (transport != null && status == Status.IN_ROOM) {
                transport.send(new GameMessage(GameMessage.Command.LEAVE, playerName, ""));
            }
            closeTransportLocked();
            status = Status.IDLE;
        }
        timer.shutdownNow();
    }

    // ==================== 服务器报文处理（收报线程 → 锁内串行） ====================

    private void onMessage(int gen, GameMessage msg) {
        if (msg == null) {
            return;
        }
        synchronized (lock) {
            if (gen != generation || transport == null) {
                return;          // 旧连接迟到的报文，直接丢弃
            }
            switch (msg.getCommand()) {
                case ROOM_LIST:
                    if (status != Status.LOBBY) {
                        return;
                    }
                    cancelWatchdog();
                    rooms = msg.getRooms() == null ? new ArrayList<>() : new ArrayList<>(msg.getRooms());
                    listener.onRooms(new ArrayList<>(rooms));
                    break;
                case JOIN_OK:
                    cancelWatchdog();
                    roomId = msg.getRoom();
                    snapshot = msg.getSnapshot();
                    pendingGuessSeq = null;
                    syncPending = false;
                    status = Status.IN_ROOM;
                    emitLog(LogKind.JOIN, msg.getContent() == null || msg.getContent().isEmpty()
                            ? "欢迎加入数字炸弹！" : msg.getContent());
                    emitStatus();
                    break;
                case JOIN_FAIL:
                    cancelWatchdog();
                    emitLog(LogKind.ERROR, "加入失败：" + msg.getContent());
                    listener.onRoomAction(msg.getContent() == null ? "加入失败" : msg.getContent(), true);
                    break;
                case ROOM_CLOSED:
                    if (status != Status.IN_ROOM) {
                        return;
                    }
                    emitLog(LogKind.WARN, "房间 " + roomId + " 已解散：" + msg.getContent());
                    resetRoomLocked();
                    status = Status.LOBBY;
                    requestRooms();
                    emitStatus();
                    break;
                case STATE:
                    if (status != Status.IN_ROOM) {
                        return;
                    }
                    if (msg.getSnapshot() != null) {
                        snapshot = msg.getSnapshot();
                    }
                    emitStatus();
                    if (syncPending && snapshot != null) {
                        syncPending = false;
                        emitLog(LogKind.SYSTEM, "已同步到最新状态（第 " + snapshot.getRoundNumber() + " 局 · "
                                + snapshot.getPhase() + "）");
                    }
                    break;
                case GAME_OVER:
                    if (status != Status.IN_ROOM || msg.getSnapshot() == null) {
                        return;
                    }
                    snapshot = msg.getSnapshot();
                    if (playerName != null && playerName.equals(snapshot.getWinner())) {
                        emitLog(LogKind.WIN, "🏆 恭喜！你是本局赢家！");
                    } else {
                        emitLog(LogKind.INFO, "本局赢家：" + (snapshot.getWinner() == null ? "无" : snapshot.getWinner())
                                + "，炸弹是 " + snapshot.getBomb());
                    }
                    emitStatus();
                    break;
                case RESULT:
                    if (status == Status.IN_ROOM) {
                        emitResult(msg);
                    }
                    break;
                case GUESS_ACK:
                    if (status != Status.IN_ROOM) {
                        return;
                    }
                    if (pendingGuessSeq != null && msg.getSeq() == pendingGuessSeq) {
                        pendingGuessSeq = null;
                        if (!msg.isAckOk()) {
                            emitLog(LogKind.ERROR, "猜测被拒绝：" + msg.getContent());
                        }
                        emitStatus();
                    }
                    break;
                case SYSTEM:
                    emitLog(LogKind.SYSTEM, msg.getContent());
                    break;
                case DISCONNECT:
                    emitLog(LogKind.ERROR, msg.getContent() == null || msg.getContent().isEmpty()
                            ? "服务器已停止。" : msg.getContent());
                    closeTransportLocked();
                    status = Status.FAILED;
                    emitStatus();
                    break;
                default:
                    break;          // 心跳回执等与界面无关的报文
            }
        }
    }

    private void emitResult(GameMessage msg) {
        boolean mine = playerName != null && playerName.equals(msg.getSender());
        String text = (mine ? "我" : msg.getSender()) + " 猜 " + msg.getNumber();
        GameSnapshot.Verdict v = msg.getVerdict();
        if (v == null) {
            return;
        }
        switch (v) {
            case TOO_LOW:
                emitLog(LogKind.TOO_LOW, text + " → 太小了");
                break;
            case TOO_HIGH:
                emitLog(LogKind.TOO_HIGH, text + " → 太大了");
                break;
            case BOMB:
                emitLog(LogKind.BOMB, text + " → 💥 命中炸弹！");
                break;
            default:
                break;
        }
    }

    // ==================== 超时看门狗：服务器 3 秒没回应就断线并提示 ====================

    private void armWatchdog(final int gen) {
        cancelWatchdog();
        watchdog = timer.schedule(() -> onWatchdogTimeout(gen), requestTimeoutMs, TimeUnit.MILLISECONDS);
    }

    private void cancelWatchdog() {
        if (watchdog != null) {
            watchdog.cancel(false);
            watchdog = null;
        }
    }

    private void onWatchdogTimeout(int gen) {
        synchronized (lock) {
            if (gen != generation || transport == null || status != Status.LOBBY) {
                return;
            }
            long seconds = Math.max(1L, (requestTimeoutMs + 999L) / 1000L);
            emitLog(LogKind.ERROR, "连接超时：" + lastHost + ":" + lastPort + " 在 " + seconds + " 秒内无响应。");
            closeTransportLocked();
            status = Status.FAILED;
            emitNotice("连不上服务器", "在 " + lastHost + ":" + lastPort + " 等了 " + seconds
                    + " 秒没有回应。\n\n请检查：① 服务器是否已启动；② 地址与端口是否填对；③ 防火墙是否放行。\n"
                    + "改好后直接再点【加入游戏】。", true);
            emitStatus();
        }
    }

    // ==================== 内部工具 ====================

    private void resetRoomLocked() {
        roomId = null;
        snapshot = null;
        pendingGuessSeq = null;
        syncPending = false;
    }

    /** 关闭当前连接并让它的所有在途回调作废；可重复调用 */
    private void closeTransportLocked() {
        cancelWatchdog();
        if (transport != null) {
            try {
                transport.close();
            } catch (RuntimeException ignored) {
                // 关闭失败不影响界面恢复
            }
            transport = null;
        }
        generation++;
        resetRoomLocked();
    }

    private static int parsePort(String text) {
        try {
            int port = Integer.parseInt(text == null ? "" : text.trim());
            return port >= 1 && port <= 65535 ? port : -1;
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private void emitStatus() { listener.onStatusChanged(); }

    private void emitLog(LogKind kind, String text) { listener.onLog(kind, text == null ? "" : text); }

    private void emitNotice(String title, String message, boolean warning) {
        listener.onNotice(title, message, warning);
    }
}
