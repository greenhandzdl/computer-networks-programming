package util;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 全局对局状态快照：服务器在每次状态变更后广播给所有客户端，驱动界面刷新。
 *
 * 注意：bomb 字段在 PLAYING 阶段恒为 null（炸弹数字绝不提前泄露），
 * 仅在 OVER 阶段随 GAME_OVER / STATE 报文公开。
 */
public class GameSnapshot implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 对局阶段 */
    public enum Phase { LOBBY, PLAYING, OVER }

    /** 一次猜测的公开反馈 */
    public enum Verdict { TOO_HIGH, TOO_LOW, BOMB }

    /** 单个玩家的可见状态视图 */
    public static class PlayerView implements Serializable {
        private static final long serialVersionUID = 1L;
        private final String name;
        private final int joinOrder;
        private final int guessCount;
        private final boolean alive;

        public PlayerView(String name, int joinOrder, int guessCount, boolean alive) {
            this.name = name;
            this.joinOrder = joinOrder;
            this.guessCount = guessCount;
            this.alive = alive;
        }

        public String getName() { return name; }
        public int getJoinOrder() { return joinOrder; }
        public int getGuessCount() { return guessCount; }
        public boolean isAlive() { return alive; }
    }

    private Phase phase = Phase.LOBBY;
    private int roundNumber;
    private Integer bomb;              // null = 未公开（对局中）
    private String currentPlayer;      // 当前该谁猜（非对局中为 null）
    private String winner;             // 赢家（未结束为 null）
    private List<PlayerView> players = new ArrayList<>();
    private String lastGuesser;
    private Integer lastNumber;
    private Verdict lastVerdict;
    private int lowHint = 1;           // 由公开反馈推算的当前可能范围下界
    private int highHint = 1000;       // 上界
    private long serverTime;

    public Phase getPhase() { return phase; }
    public void setPhase(Phase phase) { this.phase = phase; }
    public int getRoundNumber() { return roundNumber; }
    public void setRoundNumber(int roundNumber) { this.roundNumber = roundNumber; }
    public Integer getBomb() { return bomb; }
    public void setBomb(Integer bomb) { this.bomb = bomb; }
    public String getCurrentPlayer() { return currentPlayer; }
    public void setCurrentPlayer(String currentPlayer) { this.currentPlayer = currentPlayer; }
    public String getWinner() { return winner; }
    public void setWinner(String winner) { this.winner = winner; }
    public List<PlayerView> getPlayers() { return players; }
    public void setPlayers(List<PlayerView> players) { this.players = players; }
    public String getLastGuesser() { return lastGuesser; }
    public void setLastGuesser(String lastGuesser) { this.lastGuesser = lastGuesser; }
    public Integer getLastNumber() { return lastNumber; }
    public void setLastNumber(Integer lastNumber) { this.lastNumber = lastNumber; }
    public Verdict getLastVerdict() { return lastVerdict; }
    public void setLastVerdict(Verdict lastVerdict) { this.lastVerdict = lastVerdict; }
    public int getLowHint() { return lowHint; }
    public void setLowHint(int lowHint) { this.lowHint = lowHint; }
    public int getHighHint() { return highHint; }
    public void setHighHint(int highHint) { this.highHint = highHint; }
    public long getServerTime() { return serverTime; }
    public void setServerTime(long serverTime) { this.serverTime = serverTime; }

    /** 在玩家列表中查找某个玩家的视图（找不到返回 null） */
    public PlayerView findPlayer(String name) {
        if (name == null) return null;
        for (PlayerView v : players) {
            if (v.getName().equals(name)) return v;
        }
        return null;
    }
}
