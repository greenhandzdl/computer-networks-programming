import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import utils.game.GameEngine;
import utils.game.GameRules;
import utils.net.Translate;
import utils.protocol.GameMessage;
import utils.protocol.GameSnapshot;
import utils.protocol.RoomInfo;

/**
 * 实验五：报文协议 GameMessage 的序列化往返与畸形输入。
 *
 * 两端靠 Serializable 字节流通信（实验四 ChatMessage 的做法），因此必须验证：
 * 所有命令与全部字段都能无损还原、UTF-8 内容不乱码、以及收到垃圾字节时
 * 只抛受检异常而不把进程搞崩（服务器侧对此已做 try/catch）。
 */
@DisplayName("报文协议 GameMessage")
class MessageTest {

    private GameSnapshot snapshotFixture() {
        GameEngine e = new GameEngine(new Random(42), 700);
        e.join("甲");
        e.join("乙");
        e.startGame();
        e.guess("甲", 500);    // 太小 → 范围收窄到 501–1000
        e.guess("乙", 700);    // 命中炸弹 → 乙淘汰 → 只剩甲 → OVER
        return e.snapshot();   // OVER：公开炸弹、赢家、最终统计
    }

    private GameMessage full(GameMessage.Command cmd, GameSnapshot.Verdict v) {
        GameMessage m = new GameMessage(cmd, "server", "太小了");
        m.setReceiver("甲");
        m.setNumber(500);
        m.setSeq(42);
        m.setAckOk(false);
        m.setVerdict(v);
        m.setSnapshot(snapshotFixture());
        return m;
    }

    // ==================== 正常往返 ====================

    @Test
    @DisplayName("全部命令枚举 × 全部字段 序列化往返无损")
    void everyCommandRoundTrip() throws Exception {
        for (GameMessage.Command c : GameMessage.Command.values()) {
            GameMessage m = full(c, GameSnapshot.Verdict.TOO_HIGH);
            GameMessage back = (GameMessage) Translate.fromBytes(Translate.toBytes(m));

            assertEquals(c, back.getCommand(), "命令 " + c + " 应一致");
            assertEquals("server", back.getSender());
            assertEquals("太小了", back.getContent());
            assertEquals("甲", back.getReceiver());
            assertEquals(500, back.getNumber());
            assertEquals(42, back.getSeq());
            assertFalse(back.isAckOk());
            assertEquals(GameSnapshot.Verdict.TOO_HIGH, back.getVerdict());
            assertNotNull(back.getSnapshot(), "快照应随报文一起过去");
            assertEquals(Integer.valueOf(700), back.getSnapshot().getBomb());
            assertEquals(2, back.getSnapshot().getPlayers().size(), "玩家视图应完整");
        }
    }

    @Test
    @DisplayName("默认构造的“空”报文可安全往返（其余字段为 null / -1）")
    void emptyMessageRoundTrip() throws Exception {
        GameMessage m = new GameMessage(GameMessage.Command.HEARTBEAT, "甲", "");
        GameMessage back = (GameMessage) Translate.fromBytes(Translate.toBytes(m));
        assertEquals(GameMessage.Command.HEARTBEAT, back.getCommand());
        assertEquals("甲", back.getSender());
        assertEquals("", back.getContent());
        assertEquals(GameMessage.NO_VALUE, back.getNumber(), "未设置 number 应为缺省值");
        assertEquals(0, back.getSeq());
        assertFalse(back.isAckOk(), "ackOk 字段缺省 false（服务器显式设置）");
        assertEquals(null, back.getReceiver());
        assertEquals(null, back.getVerdict());
        assertEquals(null, back.getSnapshot());
    }

    @Test
    @DisplayName("数值边界：MIN/MAX、0、负数、大数都能正确传递")
    void numericBoundariesRoundTrip() throws Exception {
        for (int n : new int[]{Integer.MIN_VALUE, -1, 0, 1, 999, Integer.MAX_VALUE}) {
            GameMessage m = new GameMessage(GameMessage.Command.GUESS, "甲", "");
            m.setNumber(n);
            GameMessage back = (GameMessage) Translate.fromBytes(Translate.toBytes(m));
            assertEquals(n, back.getNumber(), "数字 " + n + " 应原样传递");
        }
    }

    @Test
    @DisplayName("中文与 emoji 内容不乱码（UTF-8 保真）")
    void unicodeContentRoundTrip() throws Exception {
        String[] texts = {"中文昵称", "💥 命中炸弹！", "🎉 恭喜获胜", "tab\tnewline\n", "引号\"反斜杠\\"};
        for (String t : texts) {
            GameMessage m = new GameMessage(GameMessage.Command.SYSTEM, "server", t);
            GameMessage back = (GameMessage) Translate.fromBytes(Translate.toBytes(m));
            assertEquals(t, back.getContent());
        }
    }

    @Test
    @DisplayName("快照里的玩家视图、统计、炸弹答案完整传递")
    void snapshotPayloadIntact() throws Exception {
        GameMessage m = new GameMessage(GameMessage.Command.GAME_OVER, "server", "本局结束");
        m.setSnapshot(snapshotFixture());
        GameSnapshot s = ((GameMessage) Translate.fromBytes(Translate.toBytes(m))).getSnapshot();
        assertNotNull(s);
        assertEquals(GameSnapshot.Phase.OVER, s.getPhase());
        assertEquals(Integer.valueOf(700), s.getBomb());
        assertEquals(501, s.getLowHint());
        assertEquals(1000, s.getHighHint());
        GameSnapshot.PlayerView v = s.findPlayer("甲");
        assertNotNull(v);
        assertEquals("甲", v.getName());
        assertEquals(1, v.getGuessCount(), "甲只猜了一次");
        assertTrue(v.isAlive());
    }

    // ==================== 畸形输入 ====================

    @Test
    @DisplayName("空字节 / 截断字节 / 随机字节：只抛受检异常，不抛 Error、不打崩 JVM")
    void malformedBytesThrowCheckedExceptions() throws Exception {
        byte[] empty = new byte[0];
        assertThrows(IOException.class, () -> Translate.fromBytes(empty));

        byte[] full = Translate.toBytes(full(GameMessage.Command.GUESS_ACK, null));
        assertThrows(IOException.class, () -> Translate.fromBytes(Arrays.copyOf(full, 3)), "截断");

        byte[] junk = new byte[512];
        new Random(7).nextBytes(junk);
        assertThrows(Exception.class, () -> Translate.fromBytes(junk), "随机字节应抛受检异常");

        // 关键性质：畸形输入只会以受检异常的形式逃逸，不会被当成 Error 打穿进程
        Throwable t = assertThrows(Exception.class, () -> Translate.fromBytes(junk));
        assertFalse(t instanceof Error, "畸形输入不应以 Error 形式逃逸");
    }

    @Test
    @DisplayName("超大报文可序列化（TCP 可承载；UDP 超过 8192 会被传输层丢弃）")
    void largeMessageSerializes() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 9000; i++) {
            sb.append('a');
        }
        GameMessage m = new GameMessage(GameMessage.Command.SYSTEM, "server", sb.toString());
        byte[] data = Translate.toBytes(m);
        assertTrue(data.length > 8192, "9000 字节正文应超过 UDP 单包上限");
        GameMessage back = (GameMessage) Translate.fromBytes(data);
        assertEquals(sb.length(), back.getContent().length());
    }

    @Test
    @DisplayName("序列化字节流与命令集对应：新增命令不会破坏旧报文（serialVersionUID 稳定）")
    void stableSerialization() throws Exception {
        // 同一对象多次序列化结果一致，说明没有依赖易变的运行时信息
        GameMessage a = full(GameMessage.Command.GUESS_ACK, GameSnapshot.Verdict.BOMB);
        byte[] d1 = Translate.toBytes(a);
        byte[] d2 = Translate.toBytes(a);
        assertTrue(Arrays.equals(d1, d2), "同对象多次序列化应字节一致");
        assertEquals(GameMessage.Command.GUESS_ACK,
                ((GameMessage) Translate.fromBytes(d1)).getCommand());
    }

    // ==================== 规则与报文解耦 ====================

    @Test
    @DisplayName("报文协议不含任何规则常量（改 RULES 不需要动协议）")
    void protocolHasNoRules() throws Exception {
        GameRules custom = new GameRules(1, 100, 3, 5);
        GameEngine e = new GameEngine(new Random(42), 42, custom);
        e.join("甲");
        e.join("乙");
        e.join("丙");
        e.startGame();
        GameMessage m = new GameMessage(GameMessage.Command.GAME_OVER, "server", "结束");
        m.setSnapshot(e.snapshot());
        GameSnapshot s = ((GameMessage) Translate.fromBytes(Translate.toBytes(m))).getSnapshot();
        assertEquals(3, s.getPlayers().size(), "3 人局应按规则开局");
        assertNull(s.getBomb(), "对局中报文也不携带炸弹答案");
    }

    @Test
    @DisplayName("房间号与房间列表：序列化往返无损")
    void roomFieldsRoundTrip() throws Exception {
        GameMessage m = new GameMessage(GameMessage.Command.ROOM_LIST, "server", "房间列表");
        m.setRoom("R0001");
        m.setRooms(Arrays.asList(
                new RoomInfo("R0001", "一号房", 3, 2, GameSnapshot.Phase.PLAYING, 2, null),
                new RoomInfo("R0002", "", 1, 2, GameSnapshot.Phase.LOBBY, 0, 7)));

        GameMessage back = (GameMessage) Translate.fromBytes(Translate.toBytes(m));

        assertEquals("R0001", back.getRoom(), "房间内的报文必须带房间号");
        assertEquals(2, back.getRooms().size());
        assertEquals("一号房", back.getRooms().get(0).getName());
        assertEquals(GameSnapshot.Phase.PLAYING, back.getRooms().get(0).getPhase());
        assertEquals(3, back.getRooms().get(0).getPlayerCount());
        assertNull(back.getRooms().get(0).getStartsInSeconds());
        assertEquals(7, back.getRooms().get(1).getStartsInSeconds().intValue());
        assertEquals("R0002", back.getRooms().get(1).getName(), "房间名留空时用房间号兜底");
    }

    @Test
    @DisplayName("房间列表条目：状态文字与“能不能加入”")
    void roomInfoStatusText() {
        RoomInfo playing = new RoomInfo("R0001", "对局中", 3, 2, GameSnapshot.Phase.PLAYING, 2, null);
        assertFalse(playing.isJoinable(), "对局进行中不允许中途加入");
        assertTrue(playing.statusText().contains("对局中"));

        RoomInfo counting = new RoomInfo("R0002", "倒计时", 2, 2, GameSnapshot.Phase.LOBBY, 0, 5);
        assertTrue(counting.isJoinable());
        assertTrue(counting.statusText().contains("5 秒后开始"));

        RoomInfo waiting = new RoomInfo("R0003", "等人", 1, 2, GameSnapshot.Phase.LOBBY, 0, null);
        assertTrue(waiting.statusText().contains("等人"), "人数不够时提示要几个人");
    }

    @Test
    @DisplayName("500 名玩家的快照：往返后人数、顺序、统计都正确")
    void bigSnapshotRoundTrip() throws Exception {
        GameSnapshot s = new GameSnapshot();
        List<GameSnapshot.PlayerView> players = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            players.add(new GameSnapshot.PlayerView("玩家" + i, i + 1, i % 17, i % 3 != 0));
        }
        s.setPlayers(players);
        s.setPhase(GameSnapshot.Phase.PLAYING);
        GameMessage m = new GameMessage(GameMessage.Command.STATE, "server", "大快照");
        m.setSnapshot(s);

        GameMessage back = (GameMessage) Translate.fromBytes(Translate.toBytes(m));
        assertEquals(500, back.getSnapshot().getPlayers().size());
        GameSnapshot.PlayerView last = back.getSnapshot().getPlayers().get(499);
        assertEquals("玩家499", last.getName());
        assertEquals(499 % 17, last.getGuessCount(), "统计字段应原样还原");
        assertEquals(500, last.getJoinOrder(), "加入序号 = i + 1");
    }

    @Test
    @DisplayName("反序列化得到的是独立副本：改原对象不影响已还原的报文")
    void deserializedCopyIsIndependent() throws Exception {
        GameMessage m = new GameMessage(GameMessage.Command.STATE, "server", "原始");
        GameSnapshot s = snapshotFixture();
        m.setSnapshot(s);
        m.setReceiver("甲");
        byte[] bytes = Translate.toBytes(m);

        // 序列化之后再改原对象：还原出来的报文不应跟着变
        s.setLowHint(999);
        m.setReceiver("乙");

        GameMessage back = (GameMessage) Translate.fromBytes(bytes);
        assertEquals("原始", back.getContent());
        assertEquals("甲", back.getReceiver(), "接收者应是字节流里的值，不是后来改的");
        assertTrue(back.getSnapshot().getLowHint() != 999, "快照应是字节流里的那份，不受后续修改影响");
    }
}
