import java.util.Random;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import utils.game.GameEngine;
import utils.game.GameRules;
import utils.protocol.GameSnapshot;

/**
 * 实验五：GameEngine 的边界与极端情形。
 *
 * 这里只测纯逻辑（不碰网络/界面），因此可以把“只剩一人”“所有人退出”“范围只剩一个数”
 * “固定炸弹越界”这类现实中很难复现的状态精确摆出来。
 */
@DisplayName("引擎边界与极端情形")
class GameEngineBoundaryTest {

    /** 建一个已开局的引擎：炸弹固定，最少人数设为 1（房间侧才强制 2 人） */
    private static GameEngine playing(Integer bomb, String... names) {
        GameEngine e = new GameEngine(new Random(7), bomb, new GameRules(1, 1000, 1, 16));
        for (String n : names) {
            e.join(n);
        }
        assertEquals(GameEngine.StartResult.OK, e.startGame(), "应当能开局");
        return e;
    }

    // ==================== 淘汰与回合顺序 ====================

    @Test
    @DisplayName("两人局：当前玩家命中炸弹即结束，另一人获胜，炸弹公开")
    void bombEndsTwoPlayerRound() {
        GameEngine e = playing(500, "甲", "乙");
        assertEquals("甲", e.getCurrentPlayer());
        assertEquals(GameSnapshot.Verdict.BOMB, e.guess("甲", 500).getVerdict());
        assertEquals(GameSnapshot.Phase.OVER, e.getPhase());
        assertEquals("乙", e.getWinner());
        assertEquals(1, e.getAliveCount());
        assertEquals(Integer.valueOf(500), e.snapshot().getBomb(), "结束后应公开炸弹");
        assertEquals(1, e.getGuessCount("甲"), "命中炸弹的那一次也要计数");
    }

    @Test
    @DisplayName("淘汰后回合交给下一位，而不是跳过一人")
    void eliminationHandsTurnToNextPlayer() {
        GameEngine e = playing(500, "甲", "乙", "丙", "丁");
        e.guess("甲", 1);
        assertEquals("乙", e.getCurrentPlayer());
        e.guess("乙", 500);
        assertEquals("丙", e.getCurrentPlayer(), "应由丙接手，不能跳过丙");
        assertEquals(3, e.getAliveCount());
    }

    @Test
    @DisplayName("末位玩家被淘汰时回合回绕到第一位")
    void eliminationAtLastIndexWrapsToFirst() {
        GameEngine e = playing(500, "甲", "乙", "丙");
        e.guess("甲", 1);
        e.guess("乙", 2);
        assertEquals("丙", e.getCurrentPlayer());
        e.guess("丙", 500);
        assertEquals("甲", e.getCurrentPlayer());
        assertEquals(2, e.getAliveCount());
    }

    @Test
    @DisplayName("当前玩家中途退出：回合交给下一位")
    void leaveCurrentPlayerHandsOver() {
        GameEngine e = playing(500, "甲", "乙", "丙");
        assertTrue(e.leave("甲"));
        assertEquals("乙", e.getCurrentPlayer());
    }

    @Test
    @DisplayName("当前玩家之前的玩家退出：当前回合不受影响")
    void leaveEarlierPlayerKeepsTurn() {
        GameEngine e = playing(500, "甲", "乙", "丙");
        e.guess("甲", 1);
        e.guess("乙", 2);
        assertEquals("丙", e.getCurrentPlayer());
        assertTrue(e.leave("甲"));
        assertEquals("丙", e.getCurrentPlayer());
    }

    @Test
    @DisplayName("对局中只剩一人立即结束")
    void leavingDownToOneEndsRound() {
        GameEngine e = playing(500, "甲", "乙");
        assertTrue(e.leave("甲"));
        assertEquals(GameSnapshot.Phase.OVER, e.getPhase());
        assertEquals("乙", e.getWinner());
    }

    @Test
    @DisplayName("全员退出：先走的判负、赢家已记录，最后一个退出不会清空名单里的赢家记录")
    void everyoneLeavesKeepsWinnerRecord() {
        GameEngine e = playing(500, "甲", "乙");
        assertTrue(e.leave("甲"));
        assertEquals("乙", e.getWinner(), "甲退出后只剩乙，乙获胜");
        assertTrue(e.leave("乙"));
        assertEquals(GameSnapshot.Phase.OVER, e.getPhase());
        assertEquals(0, e.getPlayerCount(), "名单应已清空");
        assertEquals("乙", e.getWinner(), "赢家是已经发生的事实，不随退出抹掉");
        assertNull(e.getCurrentPlayer());
        assertEquals(GameEngine.GuessError.NOT_PLAYING, e.guess("甲", 1).getError());
    }

    // ==================== 数字边界 ====================

    @Test
    @DisplayName("固定范围的两个端点都能猜，提示跟着收窄")
    void bothBoundsAccepted() {
        GameEngine e = playing(1000, "甲", "乙");
        assertEquals(GameSnapshot.Verdict.TOO_LOW, e.guess("甲", 1).getVerdict());
        assertEquals(2, e.snapshot().getLowHint(), "猜过 1 之后下界应收窄到 2");
        assertEquals(GameSnapshot.Verdict.BOMB, e.guess("乙", 1000).getVerdict());
    }

    @Test
    @DisplayName("范围只剩一个数（1–2 猜过 1 之后）：有效范围收敛为单个数字，下一猜必中")
    void rangeConvergesToSingleNumber() {
        GameEngine e = new GameEngine(new Random(1), 2, new GameRules(1, 2, 1, 16));
        e.join("甲");
        e.join("乙");
        assertEquals(GameEngine.StartResult.OK, e.startGame());
        e.guess("甲", 1);
        assertEquals(2, e.snapshot().getLowHint());
        assertEquals(2, e.snapshot().getHighHint());
        assertEquals(GameSnapshot.Verdict.BOMB, e.guess("乙", 2).getVerdict());
    }

    @Test
    @DisplayName("固定范围之外一律拒绝（0、越界 1、int 极值），且不计次、不推进回合")
    void outsideFixedRangeRejected() {
        GameEngine e = playing(500, "甲", "乙");
        for (int bad : new int[]{0, -1, 1001, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            assertEquals(GameEngine.GuessError.OUT_OF_RANGE, e.guess("甲", bad).getError(),
                    "数字 " + bad + " 应被拒绝");
        }
        assertEquals(0, e.getGuessCount("甲"));
        assertEquals("甲", e.getCurrentPlayer(), "被拒绝不应推进回合");
    }

    @Test
    @DisplayName("当前有效范围之外（但仍在固定范围内）被判“超出当前有效范围”，不计次")
    void outsideCurrentRangeRejected() {
        GameEngine e = playing(500, "甲", "乙");
        e.guess("甲", 100);
        assertEquals(GameEngine.GuessError.OUT_OF_CURRENT_RANGE, e.guess("乙", 50).getError());
        assertEquals(0, e.getGuessCount("乙"));
    }

    // ==================== 回合与身份 ====================

    @Test
    @DisplayName("被淘汰的玩家不能再猜")
    void eliminatedPlayerCannotGuess() {
        GameEngine e = playing(500, "甲", "乙", "丙");
        e.guess("甲", 500);
        assertEquals("乙", e.getCurrentPlayer());
        assertEquals(GameEngine.GuessError.NOT_IN_GAME, e.guess("甲", 600).getError());
    }

    @Test
    @DisplayName("同一位玩家连续猜两次：第二次被判“还没轮到你”")
    void samePlayerCannotGuessTwice() {
        GameEngine e = playing(500, "甲", "乙");
        e.guess("甲", 1);
        assertEquals(GameEngine.GuessError.NOT_YOUR_TURN, e.guess("甲", 2).getError());
    }

    @Test
    @DisplayName("不在名单里的名字猜测：判 NOT_IN_GAME，不抛异常")
    void unknownPlayerRejected() {
        GameEngine e = playing(500, "甲", "乙");
        assertEquals(GameEngine.GuessError.NOT_IN_GAME, e.guess("路人", 500).getError());
        assertEquals(GameEngine.GuessError.NOT_IN_GAME, e.guess(null, 500).getError());
    }

    // ==================== 多局与开局 ====================

    @Test
    @DisplayName("新一局：全员复活、计数清零、局数递增、炸弹重新隐藏")
    void newRoundRevivesEveryone() {
        GameEngine e = playing(500, "甲", "乙");
        e.guess("甲", 500);
        assertEquals(GameSnapshot.Phase.OVER, e.getPhase());
        int round = e.getRoundNumber();
        assertEquals(GameEngine.StartResult.OK, e.startGame());
        assertEquals(round + 1, e.getRoundNumber());
        assertEquals(GameSnapshot.Phase.PLAYING, e.getPhase());
        assertEquals(2, e.getAliveCount());
        assertEquals(0, e.getGuessCount("甲"));
        assertEquals(0, e.getGuessCount("乙"));
        assertNull(e.snapshot().getBomb(), "对局进行中不公开炸弹");
    }

    @Test
    @DisplayName("连点两次开始：第二次被拒绝，本局统计不被清零")
    void startingTwiceIsRejected() {
        GameEngine e = playing(500, "甲", "乙");
        e.guess("甲", 1);
        assertEquals(GameEngine.StartResult.ALREADY_PLAYING, e.startGame());
        assertEquals(1, e.getGuessCount("甲"));
    }

    @Test
    @DisplayName("开局人数边界：差一人不行，刚好就开")
    void minPlayersBoundary() {
        GameEngine e = new GameEngine(new Random(1), 500, new GameRules(1, 1000, 3, 16));
        e.join("甲");
        e.join("乙");
        assertEquals(GameEngine.StartResult.NOT_ENOUGH_PLAYERS, e.startGame());
        e.join("丙");
        assertEquals(GameEngine.StartResult.OK, e.startGame());
    }

    @Test
    @DisplayName("只有一人也能开局（最少人数设为 1）：命中后无人获胜")
    void singlePlayerRoundEndsWithoutWinner() {
        GameEngine e = playing(7, "独狼");
        assertEquals(GameSnapshot.Verdict.BOMB, e.guess("独狼", 7).getVerdict());
        assertEquals(GameSnapshot.Phase.OVER, e.getPhase());
        assertNull(e.getWinner(), "没有其他幸存者时赢家为空");
    }

    @Test
    @DisplayName("换成更小的范围后，旧的固定炸弹越界时回退为随机（否则这一局永远结束不了）")
    void staleForcedBombFallsBackToRandom() {
        GameEngine e = new GameEngine(new Random(7), 500, new GameRules(1, 1000, 1, 16));
        e.join("甲");
        e.join("乙");
        assertTrue(e.setRules(new GameRules(1, 10, 1, 16)));
        assertEquals(GameEngine.StartResult.OK, e.startGame());

        int guard = 0;
        while (e.getPhase() == GameSnapshot.Phase.PLAYING && guard++ < 40) {
            GameSnapshot s = e.snapshot();
            e.guess(e.getCurrentPlayer(), s.getLowHint());
        }
        assertEquals(GameSnapshot.Phase.OVER, e.getPhase(),
                "炸弹若仍停在 500，有效范围 1–10 永远猜不中，这一局结束不了");
        assertNotNull(e.snapshot().getBomb());
        int bomb = e.snapshot().getBomb();
        assertTrue(bomb >= 1 && bomb <= 10, "炸弹应落在新范围 1–10 内，实际 " + bomb);
    }
}
