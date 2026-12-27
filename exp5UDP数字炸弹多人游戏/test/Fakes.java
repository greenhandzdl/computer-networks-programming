import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import utils.net.Endpoint;
import utils.net.ServerTransport;
import utils.protocol.GameMessage;
import utils.protocol.GameSnapshot;
import utils.room.GameRoom;

/**
 * 测试共用的假传输层与假对端：不碰 socket，只记录“谁收到了什么”，并支持手动投递。
 *
 * 文件名不以 Test 结尾，run.py 不会把它当成测试类；两个测试类共用，避免各写一份。
 */
class FakeTransport implements ServerTransport {

    /** 按发送顺序记录的所有报文 */
    final List<GameMessage> sent = new CopyOnWriteArrayList<>();
    /** 端点 id → 该端点收到的报文（用来验证“只发给本房间的人”） */
    final Map<String, List<GameMessage>> byEndpoint = new ConcurrentHashMap<>();

    private Listener listener;
    private volatile boolean running;

    @Override
    public void setListener(Listener listener) {
        this.listener = listener;
    }

    @Override
    public void start() {
        running = true;
    }

    @Override
    public void stop() {
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getBoundPort() {
        return 1;
    }

    @Override
    public void send(GameMessage msg, Endpoint to) {
        sent.add(msg);
        if (to != null) {
            byEndpoint.computeIfAbsent(to.id(), k -> new CopyOnWriteArrayList<>()).add(msg);
        }
    }

    @Override
    public void broadcast(GameMessage msg) {
        sent.add(msg);
    }

    /** 模拟“收到一条报文”（服务器侧入口） */
    void deliver(GameMessage msg, Endpoint from) {
        listener.onPacket(msg, from);
    }

    /** 某个端点收到的报文 */
    List<GameMessage> sentTo(String endpointId) {
        return byEndpoint.getOrDefault(endpointId, List.of());
    }

    /** 最近一条某命令的报文（没有则 null） */
    GameMessage last(GameMessage.Command command) {
        for (int i = sent.size() - 1; i >= 0; i--) {
            if (sent.get(i).getCommand() == command) {
                return sent.get(i);
            }
        }
        return null;
    }

    /** 取该 seq 的最后一个 GUESS_ACK */
    GameMessage lastAck(int seq) {
        for (int i = sent.size() - 1; i >= 0; i--) {
            GameMessage m = sent.get(i);
            if (m.getCommand() == GameMessage.Command.GUESS_ACK && m.getSeq() == seq) {
                return m;
            }
        }
        return null;
    }

    /** 只关心后续报文时清空记录（不影响已建立的连接关系） */
    void clear() {
        sent.clear();
        byEndpoint.clear();
    }
}

class FakeEndpoint implements Endpoint {
    private final String id;
    private volatile boolean alive = true;

    FakeEndpoint(String id) {
        this.id = id;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public boolean isAlive() {
        return alive;
    }

    /** 模拟 TCP 断开 / 对端不可达 */
    void kill() {
        alive = false;
    }
}

/** 不打印日志的房间 Host（房间默认会往控制台打日志，测试里没必要） */
class QuietHost implements GameRoom.Host {
    @Override
    public void onRoomChanged(GameRoom room) {
    }

    @Override
    public void onSnapshot(GameRoom room, GameSnapshot snapshot) {
    }

    @Override
    public void onLog(String level, String text) {
    }
}
