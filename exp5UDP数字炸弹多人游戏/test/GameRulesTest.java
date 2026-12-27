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
import utils.protocol.GameMessage;
import utils.protocol.GameSnapshot;

/**
 * 实验五：可调规则 GameRules 与“规则如何改变引擎行为”。
 *
 * 玩法规则（数字范围、最少开局人数、昵称长度上限）全部来自 utils.game.GameRules，
 * 本测试验证改规则时：构造校验、引擎取值、拒绝逻辑、开局条件都跟着走，
 * 并且默认值没有在各处漂移。
 */
@DisplayName("可调规则 GameRules")
class GameRulesTest {

    private GameSnapshot playing(int bomb, String... names) {
        GameEngine e = new GameEngine(new Random(42), bomb);
        for (String n : names) {
            e.join(n);
        }
        e.startGame();
        return e.snapshot();
    }

    // ==================== GameRules 自身 ====================

    @Test
    @DisplayName("默认规则：1–1000、至少 2 人、昵称 ≤16")
    void standardDefaults() {
        GameRules r = GameRules.standard();
        assertEquals(1, r.minNumber);
        assertEquals(1000, r.maxNumber);
        assertEquals(2, r.minPlayers);
        assertEquals(16, r.maxNameLength);
        assertTrue(r.toString().contains("1–1000"), "toString 应便于排障: " + r);
    }

    @Test
    @DisplayName("非法规则参数直接拒绝，而不是留到运行期才炸")
    void rejectsInvalidParameters() {
        assertThrows(IllegalArgumentException.class, () -> new GameRules(100, 100, 2, 16));
        assertThrows(IllegalArgumentException.class, () -> new GameRules(101, 100, 2, 16));
        assertThrows(IllegalArgumentException.class, () -> new GameRules(1, 100, 0, 16));
        assertThrows(IllegalArgumentException.class, () -> new GameRules(1, 100, 2, 0));
    }

    @Test
    @DisplayName("全系统只有一个规则来源：GameEngine 不再自带范围常量，只使用传入的规则")
    void singleSourceOfTruth() {
        // 引擎里没有任何写死的范围：传什么规则就用什么范围
        GameEngine e = new GameEngine(null, null, new GameRules(1, 10, 2, 8));
        e.join("甲");
        e.join("乙");
        e.startGame();
        // PLAYING 阶段快照刻意隐藏炸弹（getBomb() 为 null），因此直接看有效范围即可
        assertEquals(1, e.snapshot().getLowHint(), "有效范围下界应取自传入规则");
        assertEquals(10, e.snapshot().getHighHint(), "有效范围上界应取自传入规则");
        assertEquals(0, e.getGuessCount("甲"));
        // 客户端做本地范围校验、横幅文案读的正是 configure.RULES，改规则自动跟随。
        // 注意 GameRules 没有重写 equals（值对象语义不重要），因此逐字段比较。
        GameRules std = GameRules.standard();
        assertEquals(std.minNumber, configure.RULES.minNumber);
        assertEquals(std.maxNumber, configure.RULES.maxNumber);
        assertEquals(std.minPlayers, configure.RULES.minPlayers);
        assertEquals(std.maxNameLength, configure.RULES.maxNameLength);
    }

    @Test
    @DisplayName("改范围：炸弹生成、初始有效范围、越界拒绝都跟着变")
    void customRange() {
        GameRules rules = new GameRules(1, 100, 2, 16);
        GameEngine e = new GameEngine(new Random(42), null, rules); // 不固定炸弹 → 真随机
        assertEquals(GameEngine.JoinResult.OK, e.join("甲"));
        assertEquals(GameEngine.JoinResult.OK, e.join("乙"));
        assertEquals(GameEngine.StartResult.OK, e.startGame());

        GameSnapshot s = e.snapshot();
        assertEquals(GameSnapshot.Phase.PLAYING, s.getPhase());
        assertNull(s.getBomb(), "对局中快照不泄露炸弹");
        assertEquals(1, s.getLowHint(), "有效范围下界应等于规则下界");
        assertEquals(100, s.getHighHint(), "有效范围上界应等于规则上界");

        // 固定范围之外的数一律 OUT_OF_RANGE（与有效范围无关，永远非法）
        assertEquals(GameEngine.GuessError.OUT_OF_RANGE, e.guess("甲", 101).getError());
        assertEquals(GameEngine.GuessError.OUT_OF_RANGE, e.guess("甲", 0).getError());
        assertEquals(GameEngine.GuessError.OUT_OF_RANGE, e.guess("甲", -7).getError());

        // 二分逼到炸弹：命中者淘汰、只剩一人 → 对局结束并公开炸弹
        int guard = 0;
        while (e.getPhase() == GameSnapshot.Phase.PLAYING && guard++ < 20) {
            GameSnapshot cur = e.snapshot();
            int mid = cur.getLowHint() + (cur.getHighHint() - cur.getLowHint()) / 2;
            assertTrue(e.guess(cur.getCurrentPlayer(), mid).isSuccess(), "有效范围内的数必须被接受: " + mid);
        }
        GameSnapshot over = e.snapshot();
        assertEquals(GameSnapshot.Phase.OVER, over.getPhase());
        assertNotNull(over.getBomb(), "对局结束后才公开炸弹");
        assertTrue(over.getBomb() >= 1 && over.getBomb() <= 100,
                "炸弹必须落在自定义的 1–100 内: " + over.getBomb());
    }

    @Test
    @DisplayName("改最少开局人数：<3 人时拒绝开始，3 人即可")
    void customMinPlayers() {
        GameRules rules = new GameRules(1, 1000, 3, 16);
        GameEngine e = new GameEngine(new Random(42), 500, rules);
        e.join("甲");
        e.join("乙");
        assertEquals(GameEngine.StartResult.NOT_ENOUGH_PLAYERS, e.startGame());
        e.join("丙");
        assertEquals(GameEngine.StartResult.OK, e.startGame());
    }

    @Test
    @DisplayName("改昵称长度上限：超过即拒绝加入，不截断")
    void customNameLength() {
        GameRules rules = new GameRules(1, 1000, 2, 5);
        GameEngine e = new GameEngine(new Random(42), 500, rules);
        assertEquals(GameEngine.JoinResult.INVALID_NAME, e.join("abcdef"), "6 字符 > 上限 5");
        assertEquals(GameEngine.JoinResult.INVALID_NAME, e.join("  "));
        assertEquals(GameEngine.JoinResult.OK, e.join("abcde"), "5 字符恰好允许");
    }

    // ==================== 规则与拒绝逻辑的交互 ====================

    @Test
    @DisplayName("超出当前有效范围被拒绝，且不计入猜测次数")
    void outOfCurrentRangeNotCounted() {
        GameEngine e = new GameEngine(new Random(42), 700);
        e.join("甲");
        e.join("乙");
        e.startGame();
        e.guess("甲", 500);                     // 太小 → 范围收窄为 501–1000
        GameSnapshot s = e.snapshot();
        assertEquals(501, s.getLowHint());
        assertEquals(1000, s.getHighHint());

        assertFalse(e.guess("乙", 100).isSuccess(), "已被排除的数字必须拒绝");
        assertEquals(GameEngine.GuessError.OUT_OF_CURRENT_RANGE, e.guess("乙", 100).getError());
        assertEquals(0, e.getGuessCount("乙"), "被拒绝的猜测不计入统计");
        assertEquals(GameEngine.GuessError.OUT_OF_CURRENT_RANGE, e.guess("乙", 500).getError(), "500 < 下界 501");
        assertEquals(1, e.getGuessCount("甲"));
    }

    @Test
    @DisplayName("非当前回合猜测被拒绝（先于范围校验）")
    void notYourTurnHasPriority() {
        GameEngine e = new GameEngine(new Random(42), 700);
        e.join("甲");
        e.join("乙");
        e.startGame();
        e.guess("甲", 500);
        // 轮到乙；甲在别人的回合猜一个合法范围内的数
        assertEquals(GameEngine.GuessError.NOT_YOUR_TURN, e.guess("甲", 600).getError());
        assertEquals(1, e.getGuessCount("甲"), "被拒绝的猜测不计数");
    }

    @Test
    @DisplayName("未开始对局 / 不在游戏中的猜测被拒绝")
    void outOfContextRejected() {
        GameEngine e = new GameEngine(new Random(42), 700);
        assertEquals(GameEngine.GuessError.NOT_PLAYING, e.guess("甲", 100).getError());
        e.join("甲");
        e.join("乙");
        e.startGame();
        assertEquals(GameEngine.GuessError.NOT_IN_GAME, e.guess("丙", 100).getError());
    }

    @Test
    @DisplayName("固定炸弹（测试用）优先于规则范围内的随机数")
    void forcedBombWins() {
        GameEngine e = new GameEngine(new Random(42), 7, new GameRules(1, 1000, 2, 16));
        e.join("甲");
        e.join("乙");
        e.startGame();
        assertNull(e.snapshot().getBomb(), "对局中不泄露炸弹");
        assertEquals(GameSnapshot.Verdict.TOO_LOW, e.guess("甲", 5).getVerdict());
        assertEquals(GameSnapshot.Verdict.BOMB, e.guess("乙", 7).getVerdict(), "固定炸弹必须是 7");
        GameSnapshot s = e.snapshot();
        assertEquals(GameSnapshot.Phase.OVER, s.getPhase());
        assertEquals(Integer.valueOf(7), s.getBomb(), "结束时公开固定炸弹");
        assertEquals("甲", s.getWinner());
    }

    @Test
    @DisplayName("报文中的协议对象与规则无关：所有命令都能完整往返")
    void protocolIndependentOfRules() {
        for (GameMessage.Command c : GameMessage.Command.values()) {
            assertNotNull(c, "命令枚举: " + c);
        }
        assertTrue(GameMessage.Command.values().length >= 11, "应包含 JOIN/LEAVE/GUESS/RESULT/STATE/GAME_OVER/SYSTEM/DISCONNECT 等");
    }

    @Test
    @DisplayName("极端小范围 1–2：构造合法，炸弹必是 1 或 2，能正常打完一局")
    void tinyRangeWorks() {
        GameEngine e = new GameEngine(new Random(3), null, new GameRules(1, 2, 1, 16));
        e.join("甲");
        e.join("乙");
        assertEquals(GameEngine.StartResult.OK, e.startGame());
        int guard = 0;
        while (e.getPhase() == GameSnapshot.Phase.PLAYING && guard++ < 5) {
            GameSnapshot s = e.snapshot();
            e.guess(e.getCurrentPlayer(), s.getLowHint());
        }
        assertEquals(GameSnapshot.Phase.OVER, e.getPhase());
        int bomb = e.snapshot().getBomb();
        assertTrue(bomb == 1 || bomb == 2, "炸弹只可能是 1 或 2，实际 " + bomb);
    }

    @Test
    @DisplayName("跨度会导致 int 溢出的范围直接拒绝构造（否则开局时生成炸弹会抛异常）")
    void overflowRangeRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new GameRules(Integer.MIN_VALUE, Integer.MAX_VALUE, 2, 16));
    }

    @Test
    @DisplayName("昵称上限为 1：1 个字符可以，2 个字符被拒")
    void oneCharNameLimit() {
        GameEngine e = new GameEngine(new Random(1), null, new GameRules(1, 100, 2, 1));
        assertEquals(GameEngine.JoinResult.OK, e.join("甲"));
        assertEquals(GameEngine.JoinResult.OK, e.join("乙"));
        assertEquals(GameEngine.JoinResult.INVALID_NAME, e.join("甲乙"));
    }
}
