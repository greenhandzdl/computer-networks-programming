package utils.net;

/**
 * 传输层对“一个对端”的抽象。
 *
 * 服务器/客户端的游戏逻辑只认 Endpoint，不关心底层是 UDP 数据报还是 TCP 连接：
 *   - UDP 实现里它包装一个 SocketAddress（无连接，永远“可用”）；
 *   - TCP 实现里它包装一条 Socket 连接（断开后 isAlive() 变 false）。
 * 这样加入房间、离开、踢人、广播等逻辑不需要为两种传输各写一份。
 */
public interface Endpoint {

    /** 稳定标识，用于日志、去重与地址表（同一对端多次调用返回相同值） */
    String id();

    /** 对端是否仍然可用（UDP 恒为 true；TCP 在连接断开后变为 false） */
    boolean isAlive();
}
