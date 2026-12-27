package utils.room;

import java.util.List;
import utils.protocol.GameSnapshot;
import utils.protocol.RoomInfo;

/**
 * 上层（GUI / 控制台）关心的服务器事件：日志、房间列表、房间状态快照。
 *
 * 多房间之后一个服务器可能同时有若干局，因此快照要带上房间号，
 * 界面才能按房间分组显示；房间列表则是“有哪些房间、各有多少人、能不能加入”。
 */
public interface ServerEvents {
    /** level: INFO / WARN / ERROR */
    void onLog(String level, String text);

    /** 某个房间的最新状态（房间号来自 GameRoom.getId()） */
    void onSnapshot(String roomId, GameSnapshot snapshot);

    /** 房间列表发生变化（增删、人数变化、开局倒计时等） */
    void onRooms(List<RoomInfo> rooms);
}
