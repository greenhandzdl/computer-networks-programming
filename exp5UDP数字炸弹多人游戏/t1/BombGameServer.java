import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import utils.game.GameRules;
import utils.net.ServerTransport;
import utils.protocol.GameSnapshot;
import utils.protocol.RoomInfo;
import utils.room.GameRoom;
import utils.room.RoomManager;
import utils.room.ServerEvents;

/**
 * 实验五：数字炸弹服务器。
 *
 * 本类只是“外壳”：把 utils.room.RoomManager（房间与多局）与
 * configure 选出的传输层（UDP / TCP）拼起来，所以换传输、
 * 改房间生命周期、改加房间/退出/开局/猜测逻辑都不用动这里。
 *
 * 运行：java BombGameServer [端口]   （默认 9900；端口 0 = 自动分配，供测试使用）
 */
public class BombGameServer {

    /** 服务器事件监听器：GUI 或命令行控制台实现，用于日志、房间列表与状态推送 */
    public interface Listener extends ServerEvents {
    }

    public static final int DEFAULT_PORT = configure.DEFAULT_PORT;

    /** 默认玩家超时：超过此时长无心跳/消息则视为掉线（可经 -Dbomb.user.timeout.ms 覆盖） */
    private static final long DEFAULT_USER_TIMEOUT_MS = Long.getLong("bomb.user.timeout.ms", 45000L);

    private final ServerTransport transport;
    private final RoomManager rooms;

    public BombGameServer(int port) {
        this(port, DEFAULT_USER_TIMEOUT_MS);
    }

    /** 可指定玩家超时（便于测试用短超时快速验证掉线清理） */
    public BombGameServer(int port, long userTimeoutMs) {
        this(port, userTimeoutMs, RoomManager.DEFAULT_AUTO_START_MS, RoomManager.DEFAULT_SOLO_GRACE_MS);
    }

    /**
     * 完整参数（测试用）：可以关掉自动开局与单人房宽限，让场景完全由测试驱动。
     *   autoStartMs —— 人数够了之后多久自动开局（给一个很大的值 = 只能手动 startNewGame）
     *   soloGraceMs —— 房间只剩一个人多久后解散（给一个很大的值 = 不解散）
     */
    public BombGameServer(int port, long userTimeoutMs, long autoStartMs, long soloGraceMs) {
        this.transport = configure.newServerTransport(port);
        this.rooms = new RoomManager(transport, configure.RULES, userTimeoutMs, soloGraceMs,
                autoStartMs, RoomManager.DEFAULT_TICK_MS);
        // 收到报文先交给房间管理器路由，再由它投递给具体房间
        transport.setListener(rooms);
    }

    public void setListener(Listener l) {
        rooms.setEvents(l);
    }

    /** 启动服务器（阻塞直到停止）。端口绑定失败抛 IllegalStateException。 */
    public void start() {
        rooms.start();
        try {
            transport.start();
        } catch (RuntimeException e) {
            throw e;                       // 端口绑定失败（IllegalStateException）原样上抛，界面据此提示
        } catch (Exception e) {
            throw new IllegalStateException("传输层启动失败: " + e.getMessage(), e);
        } finally {
            rooms.shutdown();
        }
    }

    /** 停止服务器（幂等；接收线程退出时也会调用） */
    public void stop() {
        rooms.announceShutdown();   // 先通知客户端，再断传输
        transport.stop();
        rooms.shutdown();
    }

    /** 等待传输层完成端口绑定 */
    public boolean awaitStarted(long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (transport.isRunning() && transport.getBoundPort() > 0) {
                return true;
            }
            Thread.sleep(10);
        }
        return transport.isRunning() && transport.getBoundPort() > 0;
    }

    public boolean isRunning() {
        return transport.isRunning();
    }

    public int getBoundPort() {
        return transport.getBoundPort();
    }

    /** 在线玩家名（跨所有房间去重） */
    public Collection<String> getPlayerNames() {
        java.util.Set<String> s = new java.util.LinkedHashSet<>();
        for (utils.room.GameRoom r : rooms.rooms()) {
            s.addAll(r.getPlayerNames());
        }
        return new ArrayList<>(s);
    }

    /** 房间视图：id / 名字 / 玩家名 / 阶段，供界面汇总显示 */
    public static final class RoomView {
        public final String id;
        public final String name;
        public final List<String> names;
        public final utils.protocol.GameSnapshot.Phase phase;

        public RoomView(String id, String name, List<String> names, utils.protocol.GameSnapshot.Phase phase) {
            this.id = id;
            this.name = name;
            this.names = names;
            this.phase = phase;
        }
    }

    public List<RoomView> getRoomViews() {
        List<RoomView> out = new ArrayList<>();
        for (utils.room.GameRoom r : rooms.rooms()) {
            out.add(new RoomView(r.getId(), r.getName(),
                    new ArrayList<>(r.getPlayerNames()), r.getPhase()));
        }
        return out;
    }

    public int roomCount() {
        return rooms.roomCount();
    }

    public int totalPlayerCount() {
        return rooms.totalPlayerCount();
    }

    /** 更换游戏规则：两局之间生效，对局进行中返回 false（所有房间都生效才算成功） */
    public boolean setRules(GameRules rules) {
        return rooms.setRules(rules) == rooms.roomCount();
    }

    public GameRules getRules() {
        return rooms.getRules();
    }

    /** 开始新一局（服务器界面按钮）：所有满足条件的房间都立即开始。成功返回 true */
    public boolean startNewGame() {
        return rooms.startAll() > 0;
    }

    /** 当前协议名（UDP / TCP），供界面显示 */
    public String protocolName() {
        return configure.protocolName();
    }

    public static void main(String[] args) {
        int port = DEFAULT_PORT;
        for (String arg : args) {
            if (arg.startsWith("--")) {
                continue; // 兼容 --headless 等标志位
            }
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
