package utils.game;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import utils.protocol.GameSnapshot;
import utils.room.GameRoom;

/**
 * 数字炸弹核心游戏逻辑（纯逻辑类：无网络、无界面依赖，便于单元测试）。
 *
 * 规则：
 * - 服务器设定 1–1000 的随机目标数字（炸弹）；
 * - 玩家按加入顺序轮流猜测，公开反馈“太大 / 太小 / 命中炸弹”；
 * - 命中炸弹的玩家被淘汰，其余玩家继续，直至只剩一名赢家；
 * - 每次接受的有效猜测（含命中炸弹的那一次）计入该玩家的猜测次数；
 * - “太大 / 太小”是公开信息，据此可推算当前可能范围（lowHint–highHint）并同步给所有客户端。
 *
 * 线程安全：所有公开方法均 synchronized，可被服务器多线程处理器并发调用。
 */
public class GameEngine {

    /** 加入游戏的结果 */
    public enum JoinResult { OK, INVALID_NAME, ALREADY_IN_GAME }

    /** 开始新一局的结果 */
    public enum StartResult { OK, NOT_ENOUGH_PLAYERS, ALREADY_PLAYING }

    /** 猜测被拒绝的原因 */
    public enum GuessError {
        NOT_PLAYING,        // 当前没有进行中的对局
        NOT_IN_GAME,        // 不在本局游戏中或已被淘汰
        OUT_OF_RANGE,       // 超出游戏固定范围 1–1000
        NOT_YOUR_TURN,      // 还没轮到该玩家
        OUT_OF_CURRENT_RANGE // 超出服务器已收窄的当前有效范围
    }

    /** 一次猜测的完整结果：成功时 verdict 非 null，失败时 error 非 null */
    public static class GuessOutcome {
        private final GameSnapshot.Verdict verdict;
        private final GuessError error;
        private final int guessCount;

        private GuessOutcome(GameSnapshot.Verdict verdict, GuessError error, int guessCount) {
            this.verdict = verdict;
            this.error = error;
            this.guessCount = guessCount;
        }

        static GuessOutcome success(GameSnapshot.Verdict verdict, int guessCount) {
            return new GuessOutcome(verdict, null, guessCount);
        }

        static GuessOutcome fail(GuessError error) {
            return new GuessOutcome(null, error, 0);
        }

        public boolean isSuccess() { return error == null; }
        public GameSnapshot.Verdict getVerdict() { return verdict; }
        public GuessError getError() { return error; }
        public int getGuessCount() { return guessCount; }
    }

    /** 玩家记录（引擎内部状态） */
    public static class PlayerRecord {
        public final String name;
        public final int joinOrder;
        public int guessCount;
        public boolean alive;

        PlayerRecord(String name, int joinOrder) {
            this.name = name;
            this.joinOrder = joinOrder;
            this.alive = true;
        }
    }

    private final Map<String, PlayerRecord> players = new LinkedHashMap<>();
    private final List<String> aliveOrder = new ArrayList<>();
    private int turnPointer;
    private GameSnapshot.Phase phase = GameSnapshot.Phase.LOBBY;
    private int roundNumber;
    private Integer bomb;            // PLAYING 期间不对外暴露
    private int lowHint;
    private int highHint;
    private String lastGuesser;
    private Integer lastNumber;
    private String winner;
    private final Random random;
    private final Integer forcedBomb; // 仅测试用：固定炸弹数字（null = 真随机）
    /** 可调规则：范围、最少人数、昵称长度；可在两局之间替换（见 setRules） */
    private GameRules rules;

    public GameEngine() {
        this(null, null, null);
    }

    public GameEngine(Random random, Integer forcedBomb) {
        this(random, forcedBomb, null);
    }

    public GameEngine(Random random, Integer forcedBomb, GameRules rules) {
        this.random = random == null ? new Random() : random;
        this.forcedBomb = forcedBomb;
        this.rules = rules == null ? GameRules.standard() : rules;
        this.lowHint = this.rules.minNumber;
        this.highHint = this.rules.maxNumber;
    }

    /**
     * 更换规则，只允许在**没有进行中的对局**时调用。
     * 对局中换规则会让已经收窄的有效范围与新的数字区间打架，因此明确拒绝，
     * 由调用方（GameRoom）提示“请等本局结束后再改”。
     *
     * @return 是否已生效
     */
    public synchronized boolean setRules(GameRules newRules) {
        if (newRules == null || phase == GameSnapshot.Phase.PLAYING) {
            return false;
        }
        this.rules = newRules;
        this.lowHint = newRules.minNumber;   // 大厅里显示的有效范围同步更新
        this.highHint = newRules.maxNumber;
        return true;
    }

    /** 本局使用的规则（界面/服务器提示文案可直接读取，避免各处硬编码范围） */
    public GameRules getRules() {
        return rules;
    }

    // ==================== 大厅阶段 ==================== 

    /**
     * 加入游戏。LOBBY / OVER 阶段重复加入同名玩家视为重新连接（记录保留）；
     * PLAYING 阶段同名玩家已被视为在本局中，拒绝加入。
     */
    public synchronized JoinResult join(String rawName) {
        if (rawName == null) return JoinResult.INVALID_NAME;
        String name = rawName.trim();
        if (name.isEmpty() || name.length() > rules.maxNameLength) return JoinResult.INVALID_NAME;
        PlayerRecord existing = players.get(name);
        if (existing != null && phase == GameSnapshot.Phase.PLAYING) {
            return JoinResult.ALREADY_IN_GAME;
        }
        if (existing == null) {
            players.put(name, new PlayerRecord(name, players.size() + 1));
        }
        return JoinResult.OK;
    }

    /**
     * 玩家退出。LOBBY / OVER 阶段仅移出名单；PLAYING 阶段退出等于放弃本局（判出局），
     * 若因此只剩一人则立即结束并宣布该人为赢家。
     */
    public synchronized boolean leave(String name) {
        PlayerRecord removed = players.remove(name);
        if (removed == null) return false;
        int idx = aliveOrder.indexOf(name);
        if (idx < 0) return true; // 已淘汰玩家只是移出观战名单，不影响对局

        boolean wasCurrent = (idx == turnPointer);
        aliveOrder.remove(idx);

        if (phase == GameSnapshot.Phase.PLAYING) {
            if (aliveOrder.size() <= 1) {
                finishRound(aliveOrder.isEmpty() ? null : aliveOrder.get(0));
            } else if (wasCurrent) {
                // 当前猜测者退出：下一位顶到被移除的位置
                turnPointer = idx % aliveOrder.size();
            } else if (idx < turnPointer) {
                // 移除的是当前猜测者之前的玩家：指针前移一位
                turnPointer--;
            }
        }
        return true;
    }

    // ==================== 对局流程 ==================== 

    /** 开始新一局：需要至少 2 名玩家；重置存活状态、猜测次数与公开范围，并掷出新的炸弹。 */
    public synchronized StartResult startGame() {
        if (phase == GameSnapshot.Phase.PLAYING) return StartResult.ALREADY_PLAYING;
        if (players.size() < rules.minPlayers) return StartResult.NOT_ENOUGH_PLAYERS;

        roundNumber++;
        phase = GameSnapshot.Phase.PLAYING;
        // 固定炸弹只用于测试：换了更小的范围后旧值可能越界，越界就回退成随机，
        // 否则这一局的炸弹永远落在有效范围之外，永远结束不了。
        boolean forcedUsable = forcedBomb != null
                && forcedBomb >= rules.minNumber && forcedBomb <= rules.maxNumber;
        bomb = forcedUsable ? forcedBomb
                : (rules.minNumber + random.nextInt(rules.maxNumber - rules.minNumber + 1));
        aliveOrder.clear();
        for (PlayerRecord r : players.values()) {
            r.alive = true;
            r.guessCount = 0;
            aliveOrder.add(r.name);
        }
        turnPointer = 0;
        lowHint = rules.minNumber;
        highHint = rules.maxNumber;
        lastGuesser = null;
        lastNumber = null;
        winner = null;
        return StartResult.OK;
    }

    private void finishRound(String winnerName) {
        phase = GameSnapshot.Phase.OVER;
        winner = winnerName;
        // bomb 保留：OVER 阶段经 snapshot() 公开
    }

    /**
     * 一名玩家猜测一个数字。只有“当前回合的存活玩家 + 范围内的数字”才会被接受并计数。
     */
    public synchronized GuessOutcome guess(String name, int number) {
        if (phase != GameSnapshot.Phase.PLAYING) {
            return GuessOutcome.fail(GuessError.NOT_PLAYING);
        }
        PlayerRecord r = players.get(name);
        if (r == null || !r.alive) {
            return GuessOutcome.fail(GuessError.NOT_IN_GAME);
        }
        if (number < rules.minNumber || number > rules.maxNumber) {
            return GuessOutcome.fail(GuessError.OUT_OF_RANGE);
        }
        String current = aliveOrder.isEmpty() ? null : aliveOrder.get(turnPointer);
        if (!name.equals(current)) {
            return GuessOutcome.fail(GuessError.NOT_YOUR_TURN);
        }
        // 服务器已通过公开反馈把答案范围收窄到 [lowHint, highHint]，
        // 范围外的数字必然猜错，属于无效输入：直接拒绝，而不是回复“太大/太小”
        if (number < lowHint || number > highHint) {
            return GuessOutcome.fail(GuessError.OUT_OF_CURRENT_RANGE);
        }

        r.guessCount++; // 有效猜测一律计数（含命中炸弹的那一次）

        GameSnapshot.Verdict verdict;
        if (number < bomb) {
            verdict = GameSnapshot.Verdict.TOO_LOW;
            lowHint = Math.max(lowHint, number + 1);
        } else if (number > bomb) {
            verdict = GameSnapshot.Verdict.TOO_HIGH;
            highHint = Math.min(highHint, number - 1);
        } else {
            verdict = GameSnapshot.Verdict.BOMB;
        }
        lastGuesser = name;
        lastNumber = number;

        if (verdict == GameSnapshot.Verdict.BOMB) {
            r.alive = false;
            int idx = aliveOrder.indexOf(name);
            aliveOrder.remove(idx);
            if (aliveOrder.size() <= 1) {
                finishRound(aliveOrder.isEmpty() ? null : aliveOrder.get(0));
            } else {
                // 淘汰者位于 turnPointer：其后一位顶到该位置（取模处理末尾回绕）
                turnPointer = idx % aliveOrder.size();
            }
        } else {
            turnPointer = (turnPointer + 1) % aliveOrder.size();
        }
        return GuessOutcome.success(verdict, r.guessCount);
    }

    // ==================== 状态查询 ==================== 

    /** 生成状态快照。PLAYING 阶段 bomb 恒为 null（不泄露炸弹），OVER 阶段公开炸弹与赢家。 */
    public synchronized GameSnapshot snapshot() {
        GameSnapshot s = new GameSnapshot();
        s.setPhase(phase);
        s.setRoundNumber(roundNumber);
        s.setBomb(phase == GameSnapshot.Phase.OVER ? bomb : null);
        s.setCurrentPlayer(phase == GameSnapshot.Phase.PLAYING && !aliveOrder.isEmpty()
                ? aliveOrder.get(turnPointer) : null);
        s.setWinner(winner);
        List<GameSnapshot.PlayerView> views = new ArrayList<>();
        for (PlayerRecord r : players.values()) {
            views.add(new GameSnapshot.PlayerView(r.name, r.joinOrder, r.guessCount, r.alive));
        }
        s.setPlayers(views);
        s.setLastGuesser(lastGuesser);
        s.setLastNumber(lastNumber);
        s.setLowHint(lowHint);
        s.setHighHint(highHint);
        return s;
    }

    public synchronized GameSnapshot.Phase getPhase() { return phase; }
    public synchronized int getRoundNumber() { return roundNumber; }
    public synchronized String getCurrentPlayer() {
        if (phase != GameSnapshot.Phase.PLAYING || aliveOrder.isEmpty()) return null;
        return aliveOrder.get(turnPointer);
    }
    public synchronized String getWinner() { return winner; }
    public synchronized Collection<String> getPlayerNames() { return new ArrayList<>(players.keySet()); }
    public synchronized int getPlayerCount() { return players.size(); }
    public synchronized int getAliveCount() { return aliveOrder.size(); }
    public synchronized int getGuessCount(String name) {
        PlayerRecord r = players.get(name);
        return r == null ? 0 : r.guessCount;
    }
}
