package utils.game;


import utils.room.GameRoom;
/**
 * 可调的游戏规则。
 *
 * 想改玩法（数字范围、最少人数、昵称长度上限）只改这里或 configure.RULES，
 * 不需要动 GameEngine / GameRoom / 传输层任何代码。
 */
public final class GameRules {

    /** 默认数字下界 */
    public static final int DEFAULT_MIN = 1;
    /** 默认数字上界 */
    public static final int DEFAULT_MAX = 1000;
    /** 默认最少开局人数 */
    public static final int DEFAULT_MIN_PLAYERS = 2;
    /** 默认昵称最大长度 */
    public static final int DEFAULT_MAX_NAME = 16;

    public final int minNumber;
    public final int maxNumber;
    public final int minPlayers;
    public final int maxNameLength;

    public GameRules(int minNumber, int maxNumber, int minPlayers, int maxNameLength) {
        if (minNumber >= maxNumber) {
            throw new IllegalArgumentException("minNumber 必须小于 maxNumber");
        }
        // 跨度超过 int 时 max - min + 1 会溢出成负数，炸弹随机数直接抛异常；
        // 与其在开局时炸得很晚，不如在构造规则时就拒绝。
        if ((long) maxNumber - minNumber + 1 > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("数字范围跨度过大（max - min + 1 超出 int 表示范围）");
        }
        if (minPlayers < 1) {
            throw new IllegalArgumentException("minPlayers 至少为 1");
        }
        if (maxNameLength < 1) {
            throw new IllegalArgumentException("maxNameLength 至少为 1");
        }
        this.minNumber = minNumber;
        this.maxNumber = maxNumber;
        this.minPlayers = minPlayers;
        this.maxNameLength = maxNameLength;
    }

    /** 默认规则：1–1000，至少 2 人，昵称 ≤12 字符 */
    public static GameRules standard() {
        return new GameRules(DEFAULT_MIN, DEFAULT_MAX, DEFAULT_MIN_PLAYERS, DEFAULT_MAX_NAME);
    }

    @Override
    public String toString() {
        return "范围 " + minNumber + "–" + maxNumber + "，至少 " + minPlayers + " 人，昵称 ≤" + maxNameLength;
    }
}
