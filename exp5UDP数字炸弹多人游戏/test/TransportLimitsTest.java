import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import utils.net.TransportLimits;

/**
 * 传输层大小上限的边界：两种传输的规则不一样，这里把边界值钉死。
 *
 * UDP：一个数据报 ≤ 8192 字节，超出的在发送端就丢掉；
 * TCP：一帧长度必须落在 (0, 8MB]，0 与负数都是协议错误，超上限是“对端在撒谎”。
 */
@DisplayName("传输层上限：UDP 数据报 / TCP 帧长度")
class TransportLimitsTest {

    @Test
    @DisplayName("UDP 数据报：8192 可以，8193 不行；0 和负数都不行")
    void datagramLimit() {
        assertTrue(TransportLimits.fitsInDatagram(1), "1 字节可以发");
        assertTrue(TransportLimits.fitsInDatagram(TransportLimits.MAX_DATAGRAM_BYTES), "正好 8192 可以发");
        assertFalse(TransportLimits.fitsInDatagram(TransportLimits.MAX_DATAGRAM_BYTES + 1), "8193 字节要丢掉");
        assertFalse(TransportLimits.fitsInDatagram(0), "空数据报不发");
        assertFalse(TransportLimits.fitsInDatagram(-1), "负数长度不发");
    }

    @Test
    @DisplayName("TCP 帧长度：(0, 8MB] 合法，0、负数、超上限都是非法帧")
    void frameLengthLimit() {
        assertTrue(TransportLimits.isValidFrameLength(1), "1 字节的帧合法");
        assertTrue(TransportLimits.isValidFrameLength(TransportLimits.MAX_FRAME_BYTES), "正好 8MB 合法");
        assertFalse(TransportLimits.isValidFrameLength(TransportLimits.MAX_FRAME_BYTES + 1), "8MB+1 要断开连接");
        assertFalse(TransportLimits.isValidFrameLength(0), "长度 0 是协议错误");
        assertFalse(TransportLimits.isValidFrameLength(-1), "负数长度是协议错误");
        assertFalse(TransportLimits.isValidFrameLength(Integer.MIN_VALUE), "int 最小值不能当成合法长度");
        assertFalse(TransportLimits.isValidFrameLength(Integer.MAX_VALUE), "int 最大值是对端在撒谎（内存炸弹）");
    }

    @Test
    @DisplayName("两种传输的规则确实不同：8193 能放进 TCP 帧，但塞不进 UDP 数据报")
    void transportsDisagree() {
        int size = TransportLimits.MAX_DATAGRAM_BYTES + 1;
        assertTrue(TransportLimits.isValidFrameLength(size), "TCP 帧长度只看自己的上限");
        assertFalse(TransportLimits.fitsInDatagram(size), "同一个大小在 UDP 上必须丢弃");
    }
}
