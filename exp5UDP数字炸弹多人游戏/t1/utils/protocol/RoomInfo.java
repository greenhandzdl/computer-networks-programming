package utils.protocol;

import java.io.Serializable;

/**
 * 房间列表里的一行。
 *
 * 客户端据此展示“有哪些房间、各有多少人、能不能加入”，服务器在房间增删、
 * 人数变化、开局倒计时变化时把整张列表推给大厅里的客户端。
 *
 * 只放“展示用”的信息：加入需要的房间号在 {@link #getId()}，其余都是给人看的。
 */
public class RoomInfo implements Serializable {
    private static final long serialVersionUID = 1L;

    private final String id;              // 房间号（服务器分配，加入时回传）
    private final String name;            // 房间名（创建者填的，留空则用房间号）
    private final int playerCount;
    private final int minPlayers;
    private final GameSnapshot.Phase phase;
    private final int roundNumber;
    private final Integer startsInSeconds;  // 开局倒计时（null = 还没开始倒计时）

    public RoomInfo(String id, String name, int playerCount, int minPlayers,
                    GameSnapshot.Phase phase, int roundNumber, Integer startsInSeconds) {
        this.id = id;
        this.name = (name == null || name.trim().isEmpty()) ? id : name.trim();
        this.playerCount = playerCount;
        this.minPlayers = minPlayers;
        this.phase = phase;
        this.roundNumber = roundNumber;
        this.startsInSeconds = startsInSeconds;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public int getPlayerCount() {
        return playerCount;
    }

    public int getMinPlayers() {
        return minPlayers;
    }

    public GameSnapshot.Phase getPhase() {
        return phase;
    }

    public int getRoundNumber() {
        return roundNumber;
    }

    public Integer getStartsInSeconds() {
        return startsInSeconds;
    }

    /** 现在能不能加入：对局进行中不行（不允许中途加入） */
    public boolean isJoinable() {
        return phase != GameSnapshot.Phase.PLAYING;
    }

    /** 表格里显示的状态文字 */
    public String statusText() {
        if (phase == GameSnapshot.Phase.PLAYING) {
            return "对局中（第 " + roundNumber + " 局）";
        }
        if (startsInSeconds != null) {
            return startsInSeconds <= 0 ? "即将开始" : startsInSeconds + " 秒后开始";
        }
        return playerCount < minPlayers ? "等人（至少 " + minPlayers + " 人）" : "可开始";
    }

    @Override
    public String toString() {
        return name + "（" + id + "）· " + playerCount + " 人 · " + statusText();
    }
}
