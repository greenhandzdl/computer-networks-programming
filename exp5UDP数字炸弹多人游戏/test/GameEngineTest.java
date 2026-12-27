import java.util.Random;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import utils.game.GameEngine;
import utils.protocol.GameSnapshot;

/**
 * 实验五：数字炸弹核心逻辑 GameEngine 单元测试（JUnit 5）。
 *
 * 用固定炸弹数字（forcedBomb）构造确定性对局，覆盖：
 * 回合轮转、太大/太小反馈、命中淘汰、赢家判定、猜测统计、
 * 非法输入拒绝、加入/退出规则、炸弹保密与揭示时机、多局重置。
 *
 * 运行：python3 run.py --test（JUnit Platform Console Standalone）
 */
@DisplayName("数字炸弹核心逻辑 GameEngine 测试")
class GameEngineTest {

    private GameEngine engine(int bomb) {
        return new GameEngine(new Random(42), bomb);
    }

    @Test
    @DisplayName("初始为大堂阶段；玩家按加入顺序获得回合")
    void lobbyAndTurnOrder() {
        GameEngine e = engine(500);
        assertEquals(GameSnapshot.Phase.LOBBY, e.getPhase());
        assertNull(e.getCurrentPlayer());
        assertEquals(GameEngine.JoinResult.OK, e.join("A"));
        assertEquals(GameEngine.JoinResult.OK, e.join("B"));
        assertEquals(GameEngine.StartResult.OK, e.startGame());
        assertEquals(GameSnapshot.Phase.PLAYING, e.getPhase());
        assertEquals("A", e.getCurrentPlayer(), "先加入者先猜");
    }

    @Test
    @DisplayName("太大/太小反馈正确，回合在玩家间轮转")
    void tooHighTooLowAndRotation() {
        GameEngine e = engine(500);
        e.join("A");
        e.join("B");
        e.startGame();

        GameEngine.GuessOutcome o1 = e.guess("A", 250);
        assertTrue(o1.isSuccess());
        assertEquals(GameSnapshot.Verdict.TOO_LOW, o1.getVerdict());
        assertEquals("B", e.getCurrentPlayer(), "A 猜完轮到 B");

        GameEngine.GuessOutcome o2 = e.guess("B", 750);
        assertEquals(GameSnapshot.Verdict.TOO_HIGH, o2.getVerdict());
        assertEquals("A", e.getCurrentPlayer(), "回合回到 A");

        // 公开反馈推算的范围应收窄为 [251, 749]
        GameSnapshot s = e.snapshot();
        assertEquals(251, s.getLowHint());
        assertEquals(749, s.getHighHint());
    }

    @Test
    @DisplayName("命中炸弹即淘汰，回合顺延，剩唯一玩家为赢家")
    void bombEliminatesAndWinnerDecided() {
        GameEngine e = engine(500);
        e.join("A");
        e.join("B");
        e.join("C");
        e.startGame();

        e.guess("A", 500); // A 命中炸弹 → 淘汰，轮到 B
        assertEquals(GameSnapshot.Phase.PLAYING, e.getPhase());
        assertEquals("B", e.getCurrentPlayer());
        assertFalse(e.snapshot().findPlayer("A").isAlive());

        e.guess("B", 250); // 太小 → 轮到 C
        assertEquals("C", e.getCurrentPlayer());

        e.guess("C", 500); // C 命中炸弹 → 淘汰，只剩 B
        GameSnapshot s = e.snapshot();
        assertEquals(GameSnapshot.Phase.OVER, s.getPhase());
        assertEquals("B", s.getWinner());
        assertEquals(500, s.getBomb(), "结束后公开炸弹");
    }

    @Test
    @DisplayName("猜测次数统计：有效猜测（含命中那次）一律计数")
    void guessCounting() {
        GameEngine e = engine(500);
        e.join("A");
        e.join("B");
        e.startGame();

        e.guess("A", 250);          // A 第 1 次（太小）
        e.guess("B", 300);          // B 第 1 次（太小，仍在当前有效范围内）
        e.guess("A", 750);          // A 第 2 次（太大）
        e.guess("B", 500);          // B 第 2 次：命中炸弹（也计入）
        assertEquals(2, e.getGuessCount("B"));
        // A 还在游戏里（B 已淘汰，A 唯一存活 → 游戏其实已结束）
        assertEquals(GameSnapshot.Phase.OVER, e.getPhase());
        assertEquals("A", e.getWinner());
        assertEquals(2, e.getGuessCount("A"));
    }

    @Test
    @DisplayName("超出当前有效范围的猜测被拒绝，而不是回复太大/太小")
    void outOfCurrentRangeRejected() {
        GameEngine e = engine(500);
        e.join("A");
        e.join("B");
        e.startGame();

        e.guess("A", 250);                        // 太小 → 有效范围收窄为 251–1000
        GameEngine.GuessOutcome low = e.guess("B", 100);
        assertFalse(low.isSuccess(), "范围外的数字必须被拒绝");
        assertEquals(GameEngine.GuessError.OUT_OF_CURRENT_RANGE, low.getError());
        assertEquals(0, e.getGuessCount("B"), "被拒绝的猜测不计入统计");

        // 边界内的数字仍然正常处理（251 是收窄后的下界）
        assertEquals(GameSnapshot.Verdict.TOO_LOW, e.guess("B", 251).getVerdict());
        assertEquals(1, e.getGuessCount("B"));
    }

    @Test
    @DisplayName("对局中炸弹数字绝不泄露，结束后才公开")
    void bombHiddenUntilGameOver() {
        GameEngine e = engine(777);
        e.join("A");
        e.join("B");
        assertNull(e.snapshot().getBomb(), "大堂阶段无炸弹");
        e.startGame();
        assertNull(e.snapshot().getBomb(), "对局中不泄露炸弹");
        e.guess("A", 100);
        assertNull(e.snapshot().getBomb(), "猜测后仍不泄露");
        e.guess("B", 777);
        assertNotNull(e.snapshot().getBomb(), "结束后公开炸弹");
        assertEquals(777, e.snapshot().getBomb());
    }

    @Test
    @DisplayName("非法猜测被拒绝且不计数：范围外 / 非己回合 / 不在游戏中 / 非对局中")
    void invalidGuessesRejected() {
        GameEngine e = engine(500);
        assertEquals(GameEngine.GuessError.NOT_PLAYING, e.guess("A", 100).getError(), "大堂阶段不能猜");

        e.join("A");
        e.join("B");
        e.startGame();

        assertEquals(GameEngine.GuessError.OUT_OF_RANGE, e.guess("A", 0).getError());
        assertEquals(GameEngine.GuessError.OUT_OF_RANGE, e.guess("A", 1001).getError());
        assertEquals(GameEngine.GuessError.OUT_OF_RANGE, e.guess("A", -5).getError());
        assertEquals(GameEngine.GuessError.NOT_YOUR_TURN, e.guess("B", 100).getError());
        assertEquals(GameEngine.GuessError.NOT_IN_GAME, e.guess("Z", 100).getError());
        assertEquals(0, e.getGuessCount("A"), "被拒绝的猜测不计数");
        assertEquals(0, e.getGuessCount("B"));

        // 对局结束后也不能再猜
        e.guess("A", 500);
        e.guess("B", 100);
        assertEquals(GameSnapshot.Phase.OVER, e.getPhase());
        assertEquals(GameEngine.GuessError.NOT_PLAYING, e.guess("A", 250).getError());
    }

    @Test
    @DisplayName("加入规则：空昵称拒绝；对局中同名拒绝；大堂可重复加入")
    void joinRules() {
        GameEngine e = engine(500);
        assertEquals(GameEngine.JoinResult.INVALID_NAME, e.join(null));
        assertEquals(GameEngine.JoinResult.INVALID_NAME, e.join("   "));
        assertEquals(GameEngine.JoinResult.INVALID_NAME, e.join("这个名字太长了超过十六个字符的限制了")); // 17+ 字符
        assertEquals(GameEngine.JoinResult.OK, e.join("A"));
        assertEquals(GameEngine.JoinResult.OK, e.join("A"), "大堂阶段重复加入视为重连");
        e.join("B");
        e.startGame();
        assertEquals(GameEngine.JoinResult.ALREADY_IN_GAME, e.join("A"), "对局中同名拒绝");
        assertEquals(GameEngine.JoinResult.ALREADY_IN_GAME, e.join("B"));
    }

    @Test
    @DisplayName("开始规则：少于 2 人不能开始；对局中不能重复开始")
    void startRules() {
        GameEngine e = engine(500);
        e.join("A");
        assertEquals(GameEngine.StartResult.NOT_ENOUGH_PLAYERS, e.startGame(), "单人不能开始");
        e.join("B");
        assertEquals(GameEngine.StartResult.OK, e.startGame());
        assertEquals(GameEngine.StartResult.ALREADY_PLAYING, e.startGame(), "对局中不能重复开始");
    }

    @Test
    @DisplayName("大堂退出仅移出名单；对局中退出判负，剩余玩家获胜")
    void leaveRules() {
        GameEngine e = engine(500);
        e.join("A");
        e.join("B");
        assertTrue(e.leave("A"));
        assertFalse(e.getPlayerNames().contains("A"));
        assertFalse(e.leave("不存在"));

        e.join("A");
        e.startGame();
        assertTrue(e.leave("B"), "对局中退出");
        GameSnapshot s = e.snapshot();
        assertEquals(GameSnapshot.Phase.OVER, s.getPhase());
        assertEquals("A", s.getWinner(), "B 退出后 A 自动获胜");
    }

    @Test
    @DisplayName("对局中退出当前猜测者后，回合正确顺延")
    void leaveCurrentGuesserAdvancesTurn() {
        GameEngine e = engine(500);
        e.join("A");
        e.join("B");
        e.join("C");
        e.startGame();
        e.leave("A"); // A 是当前猜测者且退出 → 判出局，轮到 B
        assertEquals(GameSnapshot.Phase.PLAYING, e.getPhase());
        assertEquals("B", e.getCurrentPlayer());
        e.guess("B", 250);
        assertEquals("C", e.getCurrentPlayer());
        e.guess("C", 300);
        assertEquals("B", e.getCurrentPlayer(), "回合在 B、C 间轮转");
    }

    @Test
    @DisplayName("新一局重置：全员复活、计数清零、回合按加入顺序、局数递增")
    void newRoundResets() {
        GameEngine e = engine(500);
        e.join("A");
        e.join("B");
        e.startGame();
        e.guess("A", 250);
        e.guess("B", 750);
        e.guess("A", 500); // A 命中 → B 获胜
        assertEquals(GameSnapshot.Phase.OVER, e.getPhase());

        assertEquals(GameEngine.StartResult.OK, e.startGame(), "结束后可开新一局");
        GameSnapshot s = e.snapshot();
        assertEquals(2, s.getRoundNumber());
        assertEquals(GameSnapshot.Phase.PLAYING, s.getPhase());
        assertNull(s.getWinner());
        assertEquals("A", s.getCurrentPlayer(), "新局仍按加入顺序");
        for (GameSnapshot.PlayerView v : s.getPlayers()) {
            assertTrue(v.isAlive());
            assertEquals(0, v.getGuessCount());
        }
        assertEquals(1, s.getLowHint());
        assertEquals(1000, s.getHighHint());
    }

    @Test
    @DisplayName("范围反馈单调收窄且始终包含炸弹")
    void hintsStayConsistent() {
        GameEngine e = engine(500);
        e.join("A");
        e.join("B");
        e.startGame();
        int lo = 1, hi = 1000;
        int turn = 0;
        String[] names = {"A", "B"};
        // 模拟多轮猜测（尽量避开炸弹），验证公开范围单调收窄且始终包含炸弹
        for (int i = 0; i < 200; i++) {
            String name = names[turn];
            int guess = lo;
            if (guess == 500) guess = hi; // 尽量避开炸弹，延长对局
            GameEngine.GuessOutcome o = e.guess(name, guess);
            if (!o.isSuccess()) break;    // 命中炸弹（或异常）→ 对局结束，验证完毕
            assertEquals(GameSnapshot.Phase.PLAYING, e.getPhase());
            if (o.getVerdict() == GameSnapshot.Verdict.TOO_LOW) lo = guess + 1;
            else hi = guess - 1;
            assertTrue(lo <= 500 && hi >= 500, "范围必须包含炸弹");
            GameSnapshot s = e.snapshot();
            assertEquals(lo, s.getLowHint());
            assertEquals(hi, s.getHighHint());
            turn = 1 - turn;
        }
    }
}
