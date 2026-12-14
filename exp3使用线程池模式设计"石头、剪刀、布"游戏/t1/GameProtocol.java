import java.io.Serializable;


public class GameProtocol implements Serializable {
    private static final long serialVersionUID = 1L;

    // 游戏选项常量
    public static final int ROCK = 0;      // 石头
    public static final int SCISSORS = 1;  // 剪刀
    public static final int PAPER = 2;     // 布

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
    // 错误消息

    /**
     * 将选择转换为字符串
     */
    public static String choiceToString(int choice) {
        switch (choice) {
            case ROCK: return "石头";
            case SCISSORS: return "剪刀";
            case PAPER: return "布";
            default: return "未知";
        }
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
    public static final String[] CHOICE_NAMES = {"石头", "剪刀", "布"};

    /**
     * 验证选择是否有效
     */
    public static boolean isValidChoice(int choice) {
        return choice >= ROCK && choice <= PAPER;
    }
}
