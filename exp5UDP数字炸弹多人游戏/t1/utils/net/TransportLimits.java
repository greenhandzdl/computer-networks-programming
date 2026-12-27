package utils.net;

/**
 * 传输层的大小上限（UDP 与 TCP 的规则不同，集中在一处，避免四个实现各写一份数字）。
 *
 * - UDP：一个数据报最多 {@link #MAX_DATAGRAM_BYTES} 字节。超过上限的报文在发送端直接丢弃，
 *   因为 UDP 大包会被 IP 分片，任何一片丢了整包就没了；接收端缓冲区也按这个大小开，
 *   超过的部分本来就会被内核截断。
 * - TCP：一帧 = 4 字节大端长度 + 负载，长度必须落在 (0, {@link #MAX_FRAME_BYTES}]。
 *   0 和负数属于协议错误；超大长度是对端在撒谎（内存炸弹），不能照着它去分配内存，
 *   只能把这条连接当作坏连接断开。
 *
 * 这两个判断都是纯函数，边界值有单元测试守着（TransportLimitsTest）。
 */
public final class TransportLimits {

    /** UDP 单个数据报上限（字节） */
    public static final int MAX_DATAGRAM_BYTES = 8192;

    /** TCP 单帧上限（字节）：防止对端谎报长度导致一次性分配过大内存 */
    public static final int MAX_FRAME_BYTES = 8 * 1024 * 1024;

    private TransportLimits() {
    }

    /** 这个大小的报文能否作为数据报发出（UDP） */
    public static boolean fitsInDatagram(int bytes) {
        return bytes > 0 && bytes <= MAX_DATAGRAM_BYTES;
    }

    /** 这个帧长度是否合法（TCP）：0、负数与超上限一律视为非法帧 */
    public static boolean isValidFrameLength(int len) {
        return len > 0 && len <= MAX_FRAME_BYTES;
    }
}
