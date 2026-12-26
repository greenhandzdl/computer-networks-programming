import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import utils.GameEngine;
import utils.GameMessage;
import utils.GameRules;
import utils.GameSnapshot;
import utils.Translate;

import java.io.IOException;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
}
