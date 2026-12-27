import java.util.Collection;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import utils.net.Endpoint;
import utils.room.GameRoom;
import utils.room.RoomMembers;

/**
 * 房间会话表的边界：谁在线、心跳、掉线巡检、报文去重。
 *
 * 这些语义原本散在 GameRoom 里（三张 map 直接暴露给房间逻辑），抽成 RoomMembers 之后
 * 单独测，房间层只要相信它就行。
 */
@DisplayName("房间会话表 RoomMembers")
class RoomMembersTest {

    @Test
    @DisplayName("加入后能查到对端；离开后三张表一起清空（重进不会带着旧序号）")
    void bindAndRemove() {
        RoomMembers m = new RoomMembers();
        FakeEndpoint ep = new FakeEndpoint("udp:1");
        m.bind("甲", ep, 1000);

        assertNotNull(m.endpointOf("甲"), "加入后成员表里有他");
        assertSame(ep, m.endpointOf("甲"), "对端就是加入时给的那个");

        assertFalse(m.seen("甲", 7), "这个序号还没执行过");
        m.record("甲", 7);
        assertTrue(m.seen("甲", 7), "执行过之后，重发的同一个序号能识别出来");

        m.remove("甲");
        assertNull(m.endpointOf("甲"), "离开后成员表清空");
        assertFalse(m.seen("甲", 7), "离开后序号历史也要清空，重进从干净状态开始");
    }

    @Test
    @DisplayName("换端点只对已存在的玩家生效：陌生人不能借名字混进来")
    void rebindOnlyExisting() {
        RoomMembers m = new RoomMembers();
        assertFalse(m.rebind("陌生人", new FakeEndpoint("tcp:9"), 1000), "不在册的玩家 rebind 失败");

        FakeEndpoint old = new FakeEndpoint("tcp:1");
        m.bind("甲", old, 1000);
        FakeEndpoint now = new FakeEndpoint("tcp:2");
        assertTrue(m.rebind("甲", now, 2000), "已存在的玩家可以换端点");
        assertSame(now, m.endpointOf("甲"), "广播会发给新端点");
    }

    @Test
    @DisplayName("心跳只刷新已在册的玩家，不会凭空加人")
    void touchOnlyExisting() {
        RoomMembers m = new RoomMembers();
        m.touch("幽灵", 5000);
        assertNull(m.endpointOf("幽灵"), "没加进来的人，心跳不能把他加进来");

        FakeEndpoint ep = new FakeEndpoint("udp:1");
        m.bind("甲", ep, 1000);
        m.touch("甲", 9000);
        assertEquals(0, m.sweep(9000, 1000).size(), "刚心跳过的玩家不算掉线");
    }

    @Test
    @DisplayName("掉线巡检：连接断开与长时间静默都算掉线，刚活跃的不算")
    void sweepDeadOrSilent() {
        RoomMembers m = new RoomMembers();
        FakeEndpoint dead = new FakeEndpoint("udp:1");
        m.bind("断线", dead, 1000);
        dead.kill();
        m.bind("静默", new FakeEndpoint("udp:2"), 1000);
        m.bind("活跃", new FakeEndpoint("udp:3"), 9000);

        var gone = m.sweep(9000, 5000);
        assertEquals(2, gone.size(), "断线 + 静默两条都该被清");
        assertTrue(gone.contains("断线"), "连接断了算掉线");
        assertTrue(gone.contains("静默"), "超过超时时间没心跳也算掉线");
    }

    @Test
    @DisplayName("序号去重只保留最近 128 个：窗口外的旧序号会被遗忘")
    void dedupWindowIsBounded() {
        RoomMembers m = new RoomMembers();
        m.bind("甲", new FakeEndpoint("udp:1"), 1000);
        for (int seq = 0; seq < 130; seq++) {
            m.record("甲", seq);
        }
        assertTrue(m.seen("甲", 129), "刚执行过的序号还在窗口里");
        assertFalse(m.seen("甲", 0), "超出窗口的旧序号已被遗忘（宁可再执行一次也不无限涨内存）");
    }

    @Test
    @DisplayName("被拒绝的猜测不占序号：否则重复报文会拿到假成功，那次猜测就丢了")
    void rejectedGuessDoesNotConsumeSeq() {
        RoomMembers m = new RoomMembers();
        m.bind("甲", new FakeEndpoint("udp:1"), 1000);

        // 网络把同一份报文复制成两份：第一份被拒绝（没轮到他 / 超出范围），此时不能占号
        assertFalse(m.seen("甲", 3), "被拒绝的报文没有执行，序号仍算首次出现");
        assertFalse(m.seen("甲", 3), "第二份副本还能正常参与判定，不会被当成重复直接 ACK");

        m.record("甲", 3);   // 真的执行成功了才占号
        assertTrue(m.seen("甲", 3), "执行过之后，再来一份才是重复");
    }

    @Test
    @DisplayName("广播拿到的是一份拷贝：遍历时新增成员不会触发并发修改")
    void endpointsAreSnapshot() {
        RoomMembers m = new RoomMembers();
        m.bind("甲", new FakeEndpoint("udp:1"), 1000);
        Collection<Endpoint> snapshot = m.endpoints();
        m.bind("乙", new FakeEndpoint("udp:2"), 1000);
        assertEquals(1, snapshot.size(), "拿到的是当时的快照");
        assertEquals(2, m.endpoints().size(), "再取一次才是最新成员");
    }
}
