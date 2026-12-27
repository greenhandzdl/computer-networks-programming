package utils.protocol;

import java.io.Serializable;

/**
 * UDP 报文协议对象：客户端 <-> 服务器之间的所有消息都序列化为此对象传输
 * （沿用实验四 ChatMessage 的做法：Serializable + 命令类型嵌套枚举，类型安全）。
 */
public class GameMessage implements Serializable {
    private static final long serialVersionUID = 1L;

    /** number 字段缺省值（表示本报文不携带数字） */
    public static final int NO_VALUE = -1;

    public enum Command {
        JOIN, JOIN_OK, JOIN_FAIL,      // 请求加入 / 加入成功 / 加入被拒
        LEAVE,                          // 主动退出（对局中退出判负离场）
        GUESS, GUESS_ACK,               // 猜测数字 / 服务器确认（携带 seq，供去重与重发）
        RESULT,                         // 猜测结果广播（太大 / 太小 / 命中炸弹）
        STATE, STATE_REQUEST,           // 状态快照广播 / 客户端请求同步
        GAME_OVER,                      // 对局结束（含最终统计与炸弹答案）
        SYSTEM,                         // 系统通知
        DISCONNECT,                     // 服务器即将停止，通知客户端释放连接（避免客户端卡在“已加入”）
        HEARTBEAT,                      // 心跳保活（刷新服务器侧的活跃时间）

        ROOM_LIST_REQUEST,              // 客户端请求房间列表（连上服务器后的第一条）
        ROOM_LIST,                      // 服务器推送房间列表（rooms 字段）
        ROOM_CREATE,                    // 创建房间（content = 房间名，sender = 昵称）
        ROOM_CLOSED,                    // 房间已解散（空房 / 长时间只剩一人），客户端回到大厅
    }

    private Command command;
    private String sender;              // 发送者昵称（服务器消息为 server）
    private String receiver;            // 目标昵称（广播为 ALL 或 null）
    private String content;             // 人类可读文本 / 拒绝原因
    private int number = NO_VALUE;      // 猜测的数字
    private int seq;                    // GUESS / GUESS_ACK 的序号（客户端生成，用于去重）
    private boolean ackOk;              // GUESS_ACK 是否处理成功
    private GameSnapshot.Verdict verdict; // RESULT 报文携带的猜测反馈
    private GameSnapshot snapshot;      // STATE / GAME_OVER 报文携带的状态快照
    private String room;                // 房间号：房间内的所有报文都带上，客户端据此丢弃别的房间的消息
    private java.util.List<RoomInfo> rooms;   // ROOM_LIST 报文携带的房间列表

    public String getRoom() {
        return room;
    }

    public GameMessage setRoom(String room) {
        this.room = room;
        return this;
    }

    public java.util.List<RoomInfo> getRooms() {
        return rooms;
    }

    public GameMessage setRooms(java.util.List<RoomInfo> rooms) {
        this.rooms = rooms;
        return this;
    }

    public GameMessage(Command command, String sender, String content) {
        this.command = command;
        this.sender = sender;
        this.content = content;
    }

    public Command getCommand() { return command; }
    public String getSender() { return sender; }
    public void setReceiver(String receiver) { this.receiver = receiver; }
    public String getReceiver() { return receiver; }
    public String getContent() { return content; }
    public int getNumber() { return number; }
    public void setNumber(int number) { this.number = number; }
    public int getSeq() { return seq; }
    public void setSeq(int seq) { this.seq = seq; }
    public boolean isAckOk() { return ackOk; }
    public void setAckOk(boolean ackOk) { this.ackOk = ackOk; }
    public GameSnapshot.Verdict getVerdict() { return verdict; }
    public void setVerdict(GameSnapshot.Verdict verdict) { this.verdict = verdict; }
    public GameSnapshot getSnapshot() { return snapshot; }
    public void setSnapshot(GameSnapshot snapshot) { this.snapshot = snapshot; }

    @Override
    public String toString() {
        return "[" + command + "] " + sender + " -> " + receiver + ": " + content;
    }
}
