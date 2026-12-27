package utils.room;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import utils.game.GameRules;
import utils.game.Names;
import utils.net.Endpoint;
import utils.net.ServerTransport;
import utils.protocol.GameMessage;
import utils.protocol.GameSnapshot;
import utils.protocol.RoomInfo;

/**
 * 房间管理器：所有房间都归它管，报文的路由与房间的生命周期都从这里走。
 *
 * 职责：
 *   - 创建房间（ROOM_CREATE）与加入房间（JOIN 带房间号）；
 *   - 按“玩家 → 房间”把 GUESS / LEAVE / HEARTBEAT 之类的报文投递给正确的房间；
 *   - 维护大厅：不在任何房间里的客户端会收到房间列表推送；
 *   - 定期 tick：驱动房间内的掉线清理与自动开局，并回收空房 / 长时间只剩一人的房间；
 *   - 作为 GameRoom 的 Host，把房间状态变化转给界面（ServerEvents）。
 *
 * 一个玩家同一时刻只能在一个房间（否则同一份状态会被两个房间各自维护一遍）。
 */
public class RoomManager implements ServerTransport.Listener, GameRoom.Host {

    /** 只剩一个人的持续时长超过这个值 → 房间解散（可经 -Dbomb.solo.grace.ms 覆盖） */
    public static final long DEFAULT_SOLO_GRACE_MS = Long.getLong("bomb.solo.grace.ms", 30_000L);
    /** 人数够了之后多久自动开始（可经 -Dbomb.auto.start.ms 覆盖；测试可传 0 立即开始） */
    public static final long DEFAULT_AUTO_START_MS = Long.getLong("bomb.auto.start.ms", 10_000L);
    /** tick 间隔：掉线检测与解散都靠它（可经 -Dbomb.room.tick.ms 覆盖） */
    public static final long DEFAULT_TICK_MS = Long.getLong("bomb.room.tick.ms", 500L);

    private final ServerTransport transport;
    private GameRules rules;
    private final long userTimeoutMs;
    private final long soloGraceMs;
    private final long autoStartMs;
    private final long tickMs;
    private final Map<String, GameRoom> rooms = new ConcurrentHashMap<>();
    private final Map<String, String> playerRoom = new ConcurrentHashMap<>();
    private final Map<String, Endpoint> lobby = new ConcurrentHashMap<>();
    private final Map<String, Long> lobbySeen = new ConcurrentHashMap<>();
    private final AtomicInteger roomSeq = new AtomicInteger();
    private final ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "room-ticker");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean running;
    private volatile ServerEvents events;
    /** 上一次推送的房间列表签名（用于去抖，见 broadcastRoomList） */
    private volatile String lastListSignature = "";

    public RoomManager(ServerTransport transport, GameRules rules, long userTimeoutMs,
                       long soloGraceMs, long autoStartMs, long tickMs) {
        this.transport = transport;
        this.rules = rules == null ? GameRules.standard() : rules;
        this.userTimeoutMs = userTimeoutMs;
        this.soloGraceMs = soloGraceMs;
        this.autoStartMs = autoStartMs;
        // tickMs = 0 表示不自动跑调度线程，由调用方（测试）手动 tickOnce(now) 推进时间
        this.tickMs = Math.max(0, tickMs);
    }

    public RoomManager(ServerTransport transport, GameRules rules, long userTimeoutMs) {
        this(transport, rules, userTimeoutMs, DEFAULT_SOLO_GRACE_MS, DEFAULT_AUTO_START_MS, DEFAULT_TICK_MS);
    }

    // ==================== 生命周期 ====================

    public void setEvents(ServerEvents e) {
        this.events = e;
    }

    public void start() {
        running = true;
        if (tickMs > 0) {
            ticker.scheduleAtFixedRate(this::safeTick, tickMs, tickMs, TimeUnit.MILLISECONDS);
        }
        log("INFO", "房间管理器已启动（心跳超时 " + userTimeoutMs + "ms，单人宽限 " + soloGraceMs
                + "ms，自动开局 " + autoStartMs + "ms，tick " + tickMs + "ms）");
    }

    public void shutdown() {
        running = false;
        ticker.shutdownNow();
        for (GameRoom r : rooms.values()) {
            r.shutdown();
        }
    }

    /** 服务器整体停止前通知所有客户端（先通知再断传输） */
    public void announceShutdown() {
        for (GameRoom r : rooms.values()) {
            r.announceShutdown();
        }
        GameMessage bye = new GameMessage(GameMessage.Command.DISCONNECT, "server", "服务器已停止");
        for (Endpoint ep : lobby.values()) {
            transport.send(bye, ep);
        }
    }

    // ==================== 报文入口（传输层调用） ====================

    @Override
    public void onPacket(GameMessage msg, Endpoint from) {
        if (!running) {
            return;
        }
        try {
            String name = Names.normalize(msg.getSender());
            switch (msg.getCommand()) {
                case ROOM_LIST_REQUEST:
                    registerLobby(from);
                    sendRoomList(from);
                    break;
                case ROOM_CREATE:
                    handleCreate(msg, name, from);
                    break;
                case JOIN:
                    handleJoin(msg, name, from);
                    break;
                case LEAVE:
                    handleLeave(name, from);
                    break;
                case GUESS:
                case STATE_REQUEST:
                case HEARTBEAT:
                    routeToRoom(msg, name, from);
                    break;
                default:
                    log("WARN", "忽略服务器不支持的命令: " + msg.getCommand());
                    break;
            }
        } catch (Exception e) {
            log("ERROR", "处理报文失败: " + e.getMessage());
        }
    }

    @Override
    public void onLog(String level, String text) {
        log(level, text);
    }

    // ==================== 创建 / 加入 / 退出 ====================

    private void handleCreate(GameMessage msg, String name, Endpoint from) {
        if (name.isEmpty()) {
            sendJoinFail(from, "", "昵称不能为空");
            return;
        }
        // 先抢占“玩家→房间”这一格，再真的建房：同名并发建房时只有一个能抢到，
        // 否则会建出两个房间、同一个人同时出现在两局里。
        String roomId = nextRoomId();
        String roomName = msg.getContent();
        String prev = playerRoom.putIfAbsent(name, roomId);
        if (prev != null) {
            sendJoinFail(from, prev, "你已在房间 " + prev + "，请先退出再加入别的房间");
            return;
        }
        GameRoom room = new GameRoom(roomId, roomName, transport, rules, userTimeoutMs, autoStartMs);
        room.setHost(this);
        rooms.put(roomId, room);
        room.start();
        StringBuilder reason = new StringBuilder();
        if (!room.join(name, from, reason)) {
            rooms.remove(roomId);
            playerRoom.remove(name, roomId);
            sendJoinFail(from, roomId, reason.length() == 0 ? "无法加入自己刚创建的房间" : reason.toString());
            return;
        }
        lobby.remove(from.id());
        log("INFO", name + " 创建房间 " + roomId + "（" + roomName + "）");
        broadcastRoomList();
    }

    private void handleJoin(GameMessage msg, String name, Endpoint from) {
        String roomId = Names.normalize(msg.getRoom());
        if (name.isEmpty()) {
            sendJoinFail(from, roomId, "昵称不能为空");
            return;
        }
        String current = playerRoom.get(name);
        if (current != null && current.equals(roomId)) {
            // 反复加入同一个房间：幂等。仍然回 JOIN_OK（客户端可能是在超时重发），
            // 否则客户端会一直停在“加入中…”。
            GameRoom same = rooms.get(current);
            if (same != null) {
                same.rebind(name, from);   // 同名重连：把广播目标换成新端点
                GameMessage ok = new GameMessage(GameMessage.Command.JOIN_OK, "server",
                        "你已在房间 " + roomId + " 中");
                ok.setReceiver(name);
                same.sendTo(name, ok);
                same.sendTo(name, new GameMessage(GameMessage.Command.STATE, "server", "已同步"));
                return;
            }
            // 房间刚好在这期间被回收：路由已过期，按“不在任何房间”重新走一遍
            playerRoom.remove(name, current);
            current = null;
        }
        if (current != null) {
            sendJoinFail(from, current, "你已在房间 " + current + "，请先退出再加入别的房间");
            return;
        }
        GameRoom room = roomId.isEmpty() ? null : rooms.get(roomId);
        if (room == null) {
            sendJoinFail(from, roomId, "房间 " + (roomId.isEmpty() ? "" : roomId + " ") + "不存在或已解散");
            return;
        }
        StringBuilder reason = new StringBuilder();
        if (!room.join(name, from, reason)) {
            sendJoinFail(from, roomId, reason.toString());
            return;
        }
        // 同名玩家同时点“加入不同房间”时只有一个能占住路由表；
        // 抢输的那个要从刚进的房间退出来，避免一个人同时出现在两局里。
        String prev = playerRoom.putIfAbsent(name, roomId);
        if (prev != null && !prev.equals(roomId)) {
            room.leaveInternal(name);
            sendJoinFail(from, prev, "你已在房间 " + prev + "，请先退出再加入别的房间");
            return;
        }
        lobby.remove(from.id());
        broadcastRoomList();
    }

    private void handleLeave(String name, Endpoint from) {
        String roomId = playerRoom.get(name);
        if (roomId == null) {
            transport.send(ack(name, "LEAVE", "server", "你不在任何房间", false), from);
            return;
        }
        GameRoom room = rooms.get(roomId);
        if (room != null) {
            room.leaveInternal(name);
        }
        playerRoom.remove(name);
        registerLobby(from);
        GameMessage bye = ack(name, "LEAVE", "server", "已离开房间 " + roomId, true);
        bye.setRoom(roomId);
        transport.send(bye, from);
        log("INFO", name + " 离开房间 " + roomId);
        broadcastRoomList();
    }

    /** 把“只属于某个房间内部”的报文投递过去 */
    private void routeToRoom(GameMessage msg, String name, Endpoint from) {
        String roomId = playerRoom.get(name);
        if (roomId == null) {
            switch (msg.getCommand()) {
                case GUESS:
                    // 必须回 GUESS_ACK（客户端按 seq 匹配），否则它会一直重发
                    GameMessage ack = new GameMessage(GameMessage.Command.GUESS_ACK, "server",
                            "你不在任何房间，无法猜测");
                    ack.setReceiver(name);
                    ack.setSeq(msg.getSeq());
                    ack.setAckOk(false);
                    ack.setNumber(msg.getNumber());
                    transport.send(ack, from);
                    break;
                case STATE_REQUEST:
                    transport.send(new GameMessage(GameMessage.Command.SYSTEM, "server", "你不在任何房间"), from);
                    break;
                default:
                    break;   // HEARTBEAT 没有目标时安静丢弃
            }
            return;
        }
        GameRoom room = rooms.get(roomId);
        if (room == null) {
            playerRoom.remove(name);   // 房间已被回收，路由过期了
            return;
        }
        room.onPacket(msg, from);
    }

    // ==================== 房间列表（大厅） ====================

    /** 当前所有房间的列表（按房间号排序） */
    public List<RoomInfo> roomList() {
        long now = System.currentTimeMillis();
        List<RoomInfo> list = new ArrayList<>();
        for (GameRoom r : rooms.values()) {
            list.add(r.getRoomInfo(now));
        }
        // 房间号补零到 4 位，字典序即编号序；ConcurrentHashMap 本身无序，这里显式排序
        list.sort((x, y) -> x.getId().compareTo(y.getId()));
        return list;
    }

    public int roomCount() {
        return rooms.size();
    }

    public int totalPlayerCount() {
        return playerRoom.size();
    }

    public Collection<GameRoom> rooms() {
        return rooms.values();
    }

    /**
     * 房间列表发生变化时推给所有在大厅里的客户端。
     *
     * onRoomChanged 在每次猜测后都会触发，但列表内容通常没变；用内容签名去抖，
     * 避免大厅客户端被高频 ROOM_LIST 淹没（界面仍然每次都拿到最新列表）。
     */
    private void broadcastRoomList() {
        List<RoomInfo> list = roomList();
        ServerEvents e = events;
        if (e != null) {
            e.onRooms(new ArrayList<>(list));
        }
        StringBuilder sig = new StringBuilder();
        for (RoomInfo r : list) {
            sig.append(r.getId()).append(':').append(r.getPlayerCount()).append(':')
                    .append(r.getPhase()).append(':').append(r.getStartsInSeconds()).append(';');
        }
        String signature = sig.toString();
        if (signature.equals(lastListSignature)) {
            return;
        }
        lastListSignature = signature;
        GameMessage msg = new GameMessage(GameMessage.Command.ROOM_LIST, "server", "房间列表");
        msg.setRooms(new ArrayList<>(list));
        for (Endpoint ep : lobby.values()) {
            if (ep.isAlive()) {
                transport.send(msg, ep);
            }
        }
    }

    private void sendRoomList(Endpoint ep) {
        GameMessage msg = new GameMessage(GameMessage.Command.ROOM_LIST, "server", "房间列表");
        msg.setRooms(roomList());
        transport.send(msg, ep);
    }

    private void registerLobby(Endpoint ep) {
        lobby.put(ep.id(), ep);
        lobbySeen.put(ep.id(), System.currentTimeMillis());
    }

    // ==================== 定时驱动 ====================

    /** 手动推进一次 tick（测试用；正常由内部调度线程按 tickMs 调用） */
    public void tickOnce(long nowMillis) {
        tick(nowMillis);
    }

    private void safeTick() {
        try {
            tick(System.currentTimeMillis());
        } catch (Exception e) {
            log("ERROR", "房间 tick 失败: " + e.getMessage());
        }
    }

    private void tick(long now) {
        for (GameRoom r : rooms.values()) {
            r.tick(now);
        }
        // 解散：空房立即收，只剩一人且超过宽限也收
        List<String> dissolved = new ArrayList<>();
        for (GameRoom r : rooms.values()) {
            int players = r.getPlayerCount();
            if (players == 0) {
                dissolved.add(r.getId());
            } else if (players == 1 && r.getSoloMillis(now) > soloGraceMs) {
                dissolved.add(r.getId());
            }
        }
        for (String id : dissolved) {
            dissolve(id);
        }
        // 房间内踢掉的人（掉线/对端断开）也要从路由表里清掉，否则会一直算在线、
        // 而且再建房时会被误判成“你已在房间 X”。
        playerRoom.entrySet().removeIf(en -> {
            GameRoom r = rooms.get(en.getValue());
            return r == null || !r.getPlayerNames().contains(en.getKey());
        });
        // 大厅里的客户端长时间不活跃就清掉
        lobbySeen.entrySet().removeIf(en -> {
            Endpoint ep = lobby.get(en.getKey());
            if (ep == null || !ep.isAlive() || now - en.getValue() > userTimeoutMs) {
                lobby.remove(en.getKey());
                return true;
            }
            return false;
        });
    }

    private void dissolve(String roomId) {
        GameRoom room = rooms.remove(roomId);
        if (room == null) {
            return;
        }
        String why = room.getPlayerCount() == 0 ? "空房" : "只剩一人";
        for (String p : new ArrayList<>(room.getPlayerNames())) {
            playerRoom.remove(p);
        }
        room.shutdown();   // 给房内成员发 ROOM_CLOSED，客户端回到大厅
        log("INFO", "房间 " + roomId + "（" + room.getName() + "）已解散：" + why);
        broadcastRoomList();
    }

    // ==================== 对外操作 ====================

    /** 让所有能立刻开始的房间开一局（服务器界面按钮 / 测试调用） */
    public int startAll() {
        int n = 0;
        for (GameRoom r : rooms.values()) {
            if (r.startNewGame()) {
                n++;
            }
        }
        return n;
    }

    /** 所有房间改用同一套规则：新房间立即生效，已有房间在两局之间生效 */
    public int setRules(GameRules newRules) {
        if (newRules == null) {
            return 0;
        }
        this.rules = newRules;
        int ok = 0;
        for (GameRoom r : rooms.values()) {
            if (r.setRules(newRules)) {
                ok++;
            }
        }
        return ok;
    }

    public GameRules getRules() {
        return rules;
    }

    public long getUserTimeoutMs() {
        return userTimeoutMs;
    }

    public long getSoloGraceMs() {
        return soloGraceMs;
    }

    public long getAutoStartMs() {
        return autoStartMs;
    }

    // ==================== GameRoom.Host ====================

    @Override
    public void onRoomChanged(GameRoom room) {
        broadcastRoomList();
    }

    @Override
    public void onSnapshot(GameRoom room, GameSnapshot snapshot) {
        ServerEvents e = events;
        if (e != null) {
            e.onSnapshot(room.getId(), snapshot);
        }
    }

    // ==================== 小工具 ====================

    private String nextRoomId() {
        // 补零到 4 位：房间号按字典序排，列表顺序就稳定了
        return "R" + String.format("%04d", roomSeq.incrementAndGet());
    }

    private void sendJoinFail(Endpoint ep, String roomId, String reason) {
        GameMessage m = new GameMessage(GameMessage.Command.JOIN_FAIL, "server", reason);
        m.setAckOk(false);
        if (roomId != null) {
            m.setRoom(roomId);
        }
        transport.send(m, ep);
    }

    private GameMessage ack(String toUser, String command, String from, String text, boolean ok) {
        GameMessage m = new GameMessage(GameMessage.Command.valueOf(command), from, text);
        m.setReceiver(toUser);
        m.setAckOk(ok);
        return m;
    }

    private void log(String level, String text) {
        ServerEvents e = events;
        if (e != null) {
            e.onLog(level, text);
        }
    }
}
