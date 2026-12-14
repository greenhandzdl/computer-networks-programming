import java.util.Random;


public class GameLogic {
    private static final Random random = new Random();

    public static int getServerChoice() {
        return random.nextInt(3);
    }

    public static int calculateResult(int clientChoice, int serverChoice) {
        return Math.floorMod(serverChoice - clientChoice + 1, 3) - 1;
    }

    public static String getResultDescription(int clientChoice, int serverChoice, int result) {
        String clientName = GameProtocol.choiceToString(clientChoice);
        String serverName = GameProtocol.choiceToString(serverChoice);
        String resultName = GameProtocol.resultToString(result);

        return String.format("你的选择: %s | 服务器的选择: %s | %s", clientName, serverName, resultName);
    }
}