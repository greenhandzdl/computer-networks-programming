import java.io.Serializable;


public class GameProtocol implements Serializable {
    private static final long serialVersionUID = 1L;

    // 游戏选项常量
    public static final int DICE = 0;      // 骰子

    public static enum DICE_NUM{
        One(1), Two(2), Three(3), Four(4), Five(5), Six(6);
        private final int value;
        DICE_NUM(int value) {
            this.value = value;
        }
        public int getValue() {
            return value;
        }
    }

    // 游戏对局次数
    public static final int Total_Rounds = 3; // 三局两胜制


    // 游戏结果常量
    public static final int WIN = 1;       // 赢
    public static final int LOSE = -1;     // 输
    public static final int DRAW = 0;      // 平局

    // 消息类型常量
    public static final int MSG_TYPE_CHOICE = 1;    // 客户端发送选择
    public static final int MSG_TYPE_RESULT = 2;    // 服务器返回结果
    public static final int MSG_TYPE_JOIN = 3;      // 客户端加入，线程池接收会自动使用
    public static final int MSG_TYPE_LEAVE = 4;     // 客户端离开
    public static final int MSG_TYPE_SERVER_SHUTDOWN = 5; // 服务端离开
    public static final int MSG_TYPE_ERROR = 6;
    public static final int MSG_TYPE_GAME_OVER = 7; // 游戏结束，无法继续出拳
    // 错误消息

    /**
     * 将选择转换为字符串
     */
    public static String choiceToString(DICE_NUM choice) {
        return choice.value + "点";
    }

    /**
     * 将结果转换为字符串
     */
    public static String resultToString(int result) {
        switch (result) {
            case WIN: return "你赢了！";
            case LOSE: return "你输了！";
            case DRAW: return "平局！";
            default: return "未知";
        }
    }

    /**
     * 获取选项数组（用于客户端选择）
     */
    public static final String[] CHOICE_NAMES = {"骰子"};

    /**
     * 验证选择是否有效
     */
    public static boolean isValidChoice(int choice) {
        return choice >= DICE && choice <= DICE;
    }
}
