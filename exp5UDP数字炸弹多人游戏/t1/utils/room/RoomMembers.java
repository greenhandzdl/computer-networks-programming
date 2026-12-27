package utils.room;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import utils.net.Endpoint;

/**
 * 房间里的“会话表”：谁负责在线、谁是房主、谁刚猜过什么。
 *
 * 为什么从 GameRoom 里抽出来：GameRoom 同时管三件事——成员会话、对局流程、
 * 广播与生命周期上报。成员会话（下面三张表 + 掉线巡检 + 报文去重）是纯状态机，
 * 跟“游戏怎么玩”无关；抽出来之后 GameRoom 只剩对局逻辑，读它的人不用先跳过一屏
 * 网络相关的字段。
 *
 * 三个字段为什么这么选（都有取舍）：
 * - {@link #endpoints}：玩家名 → 对端（UDP 是地址，TCP 是连接）。换房间 / TCP 重连时替换；
 * - {@link #lastSeen}：每玩家最近活跃时间。UDP 没有连接状态，只能靠它判断失联；
 *   TCP 还能用 {@code Endpoint.isAlive()}，两个条件都要看。
 * - {@link #recentSeqs}：每玩家最近执行过的猜测序号。客户端没收到 ACK 会重发同一个 seq，
 *   服务端必须幂等。用“最近 N 个序号”而不是“水位线”：水位线会被一条伪造的超大序号永久污染。
 *
 * 线程安全：所有表都是 ConcurrentHashMap，房间方法用 {@code synchronized} 串起来；
 * 掉线巡检返回名字列表，由调用方（GameRoom.janitorTick）决定“要不要踢”。
 */
public final class RoomMembers {

    /** 序号去重保留的窗口：128 个足够覆盖一次重传风暴，又不会无限增长 */
    private static final int RECENT_SEQ_LIMIT = 128;

    private final Map<String, Endpoint> endpoints = new ConcurrentHashMap<>();
    private final Map<String, Long> lastSeen = new ConcurrentHashMap<>();
    private final Map<String, Set<Integer>> recentSeqs = new ConcurrentHashMap<>();

    /** 玩家名 → 对端（可空）；返回 null 就表示这个人不在本房间 */
    public Endpoint endpointOf(String name) {
        return name == null ? null : endpoints.get(name);
    }

    /** 本房间所有对端（广播用；调用方只读） */
    public Collection<Endpoint> endpoints() {
        return new ArrayList<>(endpoints.values());
    }

    /** 注册一个玩家（加入房间）：清掉旧的序号历史，从干净状态开始 */
    public void bind(String name, Endpoint from, long now) {
        endpoints.put(name, from);
        recentSeqs.remove(name);
        lastSeen.put(name, now);
    }

    /** 换端点（TCP 断线重连 / UDP 换了端口）：只有已存在的玩家才换，陌生人不能借名字混进来 */
    public boolean rebind(String name, Endpoint from, long now) {
        if (!endpoints.containsKey(name)) {
            return false;
        }
        endpoints.put(name, from);
        lastSeen.put(name, now);
        return true;
    }

    /** 心跳：只刷新已存在的玩家 */
    public void touch(String name, long now) {
        if (name != null && endpoints.containsKey(name)) {
            lastSeen.put(name, now);
        }
    }

    /** 移除玩家（退出 / 掉线 / 解散）：三张表一起清 */
    public void remove(String name) {
        endpoints.remove(name);
        recentSeqs.remove(name);
        lastSeen.remove(name);
    }

    /**
     * 掉线巡检：返回本轮掉线的玩家名（连接已断开，或超过 timeoutMs 没有心跳）。
     * 只返回名单，不动任何状态 —— "要不要踢、踢了怎么判" 由 GameRoom 决定。
     */
    public List<String> sweep(long now, long timeoutMs) {
        List<String> gone = new ArrayList<>();
        for (Map.Entry<String, Endpoint> e : endpoints.entrySet()) {
            boolean dead = e.getValue() != null && !e.getValue().isAlive();
            boolean silent = now - lastSeen.getOrDefault(e.getKey(), now) > timeoutMs;
            if (dead || silent) {
                gone.add(e.getKey());
            }
        }
        return gone;
    }

    /** 这个 seq 是否已经**成功执行**过（只读，不记录） */
    public boolean seen(String name, int seq) {
        Set<Integer> handled = recentSeqs.get(name);
        return handled != null && handled.contains(seq);
    }

    /**
     * 记录一个已成功执行的 seq，只保留最近 RECENT_SEQ_LIMIT 个（避免无限增长）。
     *
     * 注意：必须在“真的执行了”之后再调，不能在收到报文时就调 ——
     * 被拒绝的猜测（没轮到他、超出范围）不能占用序号，否则同一份报文被网络复制成两份时，
     * 第一份被拒、第二份会被当成“重复”直接回一个成功 ACK，这次猜测就凭空消失了。
     */
    public void record(String name, int seq) {
        Set<Integer> handled = recentSeqs.computeIfAbsent(name, k -> new LinkedHashSet<>());
        handled.add(seq);
        while (handled.size() > RECENT_SEQ_LIMIT) {
            Iterator<Integer> it = handled.iterator();
            it.next();
            it.remove();
        }
    }
}
