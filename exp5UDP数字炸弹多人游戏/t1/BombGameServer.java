import utils.GameRoom;
import utils.ServerEvents;
import utils.ServerTransport;

/**
 * 实验五：数字炸弹服务器。
 *
 * 本类只是“外壳”：把 utils.GameRoom（房间与对局逻辑）与
 * configure 选出的传输层（UDP / TCP）拼起来。
 *   - 改规则 → utils.GameRules / configure.RULES
 *   - 换传输 → configure.PROTOCOL
 *   - 改加入/离开/开局/猜测逻辑 → utils.GameRoom
 * 三者互不影响，本类基本不需要改。
 *
 * 运行：java BombGameServer [端口]   （默认 9900；端口 0 = 自动分配，供测试使用）
 */
public class BombGameServer {

    /** 服务器事件监听器：GUI 或命令行控制台实现，用于日志与状态推送 */
    public interface Listener extends ServerEvents {
    }

    public static final int DEFAULT_PORT = configure.DEFAULT_PORT;

    /** 默认玩家超时：超过此时长无心跳/消息则视为掉线（可经 -Dbomb.user.timeout.ms 覆盖） */
    private static final long DEFAULT_USER_TIMEOUT_MS = Long.getLong("bomb.user.timeout.ms", 45000L);
    /** 默认清理线程检查间隔（可经 -Dbomb.janitor.interval.ms 覆盖） */
    private static final long DEFAULT_JANITOR_INTERVAL_MS = Long.getLong("bomb.janitor.interval.ms", 10000L);

    private final GameRoom core;
    private final ServerTransport transport;

    public BombGameServer(int port) {
        this(port, DEFAULT_USER_TIMEOUT_MS, DEFAULT_JANITOR_INTERVAL_MS);
    }

    /** 可指定超时/清理间隔（便于测试用短超时快速验证掉线清理） */
    public BombGameServer(int port, long userTimeoutMs, long janitorIntervalMs) {
        this.transport = configure.newServerTransport(port);
        this.core = new GameRoom(transport, configure.RULES, userTimeoutMs, janitorIntervalMs);
        transport.setListener(core);
    }

    public void setListener(Listener l) {
        core.setEvents(l);
    }

    /** 启动服务器（阻塞直到停止）。端口绑定失败抛 IllegalStateException。 */
    public void start() {
        core.start();
        try {
            transport.start();
        } catch (RuntimeException e) {
            throw e;                       // 端口绑定失败（IllegalStateException）原样上抛，界面据此提示
        } catch (Exception e) {
            throw new IllegalStateException("传输层启动失败: " + e.getMessage(), e);
        } finally {
            core.shutdown();
        }
    }

    /** 停止服务器（幂等；接收线程退出时也会调用） */
    public void stop() {
        core.announceShutdown();   // 先通知客户端，再断传输
        transport.stop();
        core.shutdown();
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

    public java.util.Collection<String> getPlayerNames() {
        return core.getPlayerNames();
    }

    /** 更换游戏规则：两局之间生效，对局进行中返回 false */
    public boolean setRules(utils.GameRules rules) {
        return core.setRules(rules);
    }

    public utils.GameRules getRules() {
        return core.getRules();
    }

    /** 开始新一局（服务器界面按钮 / 测试调用）。成功返回 true。 */
    public boolean startNewGame() {
        return core.startNewGame();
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
