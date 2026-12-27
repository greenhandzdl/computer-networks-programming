import java.util.Random;


public class GameLogic {
    private static final Random random = new Random();

    public static GameProtocol.DICE_NUM getServerChoice() {
        return GameProtocol.DICE_NUM.values()[random.nextInt(6)];
    }

    public static GameProtocol.DICE_NUM getClientChoice() {
        return GameProtocol.DICE_NUM.values()[random.nextInt(6)];
    }

    public static int calculateResult(GameProtocol.DICE_NUM clientChoice, GameProtocol.DICE_NUM serverChoice) {
        int clientValue = clientChoice.getValue();
        int serverValue = serverChoice.getValue();
        return  Integer.compare(clientValue, serverValue);
    }

    public static String getResultDescription(GameProtocol.DICE_NUM clientChoice, GameProtocol.DICE_NUM serverChoice, int result) {
        String clientName = GameProtocol.choiceToString(clientChoice);
        String serverName = GameProtocol.choiceToString(serverChoice);
        String resultName = GameProtocol.resultToString(result);

        return String.format("你的选择: %s | 服务器的选择: %s | %s", clientName, serverName, resultName);
    }
}