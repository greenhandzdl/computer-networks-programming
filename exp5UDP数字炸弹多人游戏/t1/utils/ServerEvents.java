package utils;

/** 上层（GUI / 控制台）关心的服务器事件：日志与状态快照 */
public interface ServerEvents {
    /** level: INFO / WARN / ERROR */
    void onLog(String level, String text);

    void onSnapshot(GameSnapshot snapshot);
}
