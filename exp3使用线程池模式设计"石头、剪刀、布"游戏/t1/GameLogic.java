import java.util.Random;

/**
 * 实验三：使用线程池模式设计"石头、剪刀、布"游戏
 * 游戏逻辑类 - 计算游戏结果
 * 规则：石头赢剪刀，剪刀赢布，布赢石头
 */
public class GameLogic {
    private static final Random random = new Random();

    /**
     * 获取服务器的随机选择
     * @return 0=石头, 1=剪刀, 2=布
     */
    public static int getServerChoice() {
        return random.nextInt(3);
    }

    /**
     * 计算游戏结果
     * @param clientChoice 客户端选择 (0=石头, 1=剪刀, 2=布)
     * @param serverChoice 服务器选择 (0=石头, 1=剪刀, 2=布)
     * @return 1=客户端赢, -1=客户端输, 0=平局
     */
    public static int calculateResult(int clientChoice, int serverChoice) {
        if (clientChoice == serverChoice) {
            return GameProtocol.DRAW;
        }

        // 石头赢剪刀
        if (clientChoice == GameProtocol.ROCK && serverChoice == GameProtocol.SCISSORS) {
            return GameProtocol.WIN;
        }
        // 剪刀赢布
        if (clientChoice == GameProtocol.SCISSORS && serverChoice == GameProtocol.PAPER) {
            return GameProtocol.WIN;
        }
        // 布赢石头
        if (clientChoice == GameProtocol.PAPER && serverChoice == GameProtocol.ROCK) {
            return GameProtocol.WIN;
        }

        // 其他情况客户端输
        return GameProtocol.LOSE;
    }

    /**
     * 获取游戏结果描述
     */
    public static String getResultDescription(int clientChoice, int serverChoice, int result) {
        String clientName = GameProtocol.choiceToString(clientChoice);
        String serverName = GameProtocol.choiceToString(serverChoice);
        String resultName = GameProtocol.resultToString(result);

        return String.format("你的选择: %s | 服务器的选择: %s | %s", clientName, serverName, resultName);
    }
}
