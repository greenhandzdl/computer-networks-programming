package utils.net;


import utils.protocol.GameMessage;
/**
 * 客户端传输层接口：只负责“把报文可靠地送出去 / 把报文交回来”，
 * 不包含任何游戏规则（加入、回合、猜测合法性都由上层决定）。
 *
 * 现有实现：
 *   utils.udp.UdpClientTransport —— 无连接 + ACK/重发/去重（应用层可靠化）
 *   utils.tcp.TcpClientTransport —— 长连接 + 长度前缀分帧（由 TCP 保证可靠与有序）
 * 由 configure.PROTOCOL 选择。
 */
public interface ClientTransport extends AutoCloseable {

    /** 收到服务器报文时的回调（在接收线程调用，实现方需自行切回 EDT） */
    interface Handler {
        void onMessage(GameMessage msg);
    }

    void setHandler(Handler handler);

    /** 当前客户端昵称，用于心跳/重发时标识自己 */
    void setMyName(String name);

    /** 启动接收线程 */
    void start();

    /** 发送一条报文（不等待确认） */
    void send(GameMessage msg);

    /**
     * 发送一次猜测。UDP 实现会负责 ACK/重发与去重，失败时合成一条 ackOk=false 的
     * GUESS_ACK 交给 Handler；TCP 实现直接发送（连接可靠）。
     * 两种实现都保证：每个 seq 最终一定会有一条 GUESS_ACK 回调。
     */
    void sendGuess(int number, int seq);

    /** 分配一个递增的猜测序号 */
    int nextSeq();

    /** 释放连接与线程（幂等） */
    @Override
    void close();
}
