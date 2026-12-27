package utils.net;


import utils.protocol.GameMessage;
import utils.room.GameRoom;
/**
 * 服务器传输层接口：负责收发报文与维护对端，不含任何游戏规则。
 *
 * 现有实现：
 *   utils.udp.UdpServerTransport —— 单 DatagramSocket 收包 + 线程池处理
 *   utils.tcp.TcpServerTransport —— ServerSocket + 每连接一个读线程，长度前缀分帧
 * 由 configure.PROTOCOL 选择。
 *
 * 游戏逻辑（utils.room.GameRoom）只通过本接口与外界交互，因此换传输不影响规则。
 */
public interface ServerTransport {

    /** 传输层事件回调 */
    interface Listener {
        /** 收到一条报文（在传输层线程调用，核心逻辑内部自行串行化） */
        void onPacket(GameMessage msg, Endpoint from);

        /** 传输层自身的事件（端口绑定失败、连接异常等） */
        void onLog(String level, String text);
    }

    void setListener(Listener listener);

    /** 启动并阻塞直到 stop()（与旧 BombGameServer.start() 语义一致） */
    void start() throws Exception;

    /** 停止（幂等） */
    void stop();

    boolean isRunning();

    /** 实际监听端口（端口 0 = 自动分配时用） */
    int getBoundPort();

    /** 单播 */
    void send(GameMessage msg, Endpoint to);

    /** 广播给所有对端 */
    void broadcast(GameMessage msg);
}
