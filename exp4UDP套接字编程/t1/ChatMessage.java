import java.io.Serializable;

/**
 * 实验四：UDP 套接字编程
 * 聊天程序消息协议类
 *
 * 使用 UDP 传输，DatagramPacket 携带的对象需要可序列化。
 * 一条消息由：协议类型 + 发送者 + 接收者 + 内容 + 时间戳 组成。
 */
public class ChatMessage implements Serializable {

    private static final long serialVersionUID = 1L;

    // 协议命令
    public static final String CMD_LOGIN = "LOGIN";       // 注册/登录请求
    public static final String CMD_LOGIN_OK = "LOGIN_OK"; // 登录成功
    public static final String CMD_LOGIN_FAIL = "LOGIN_FAIL"; // 登录失败（用户名已存在）
    public static final String CMD_LOGOUT = "LOGOUT";     // 注销
    public static final String CMD_PUBLIC = "PUBLIC";     // 群聊
    public static final String CMD_PRIVATE = "PRIVATE";   // 私聊
    public static final String CMD_USERLIST = "USERLIST"; // 在线用户列表（内容为逗号分隔用户名）
    public static final String CMD_HISTORY = "HISTORY";   // 历史记录查询（请求与响应）

    // 聊天室管理命令
    public static final String CMD_CREATE_ROOM = "CREATE_ROOM"; // 创建聊天室（content=房间名）
    public static final String CMD_JOIN_ROOM = "JOIN_ROOM";     // 加入聊天室（content=房间名）
    public static final String CMD_LEAVE_ROOM = "LEAVE_ROOM";   // 退出聊天室（content=房间名）
    public static final String CMD_DELETE_ROOM = "DELETE_ROOM"; // 删除聊天室（content=房间名，仅房主）
    public static final String CMD_ROOM_LIST = "ROOM_LIST";     // 查询聊天室列表
    public static final String CMD_ROOM_MSG = "ROOM_MSG";       // 聊天室消息（receiver=房间名）
    public static final String CMD_ROOM_OK = "ROOM_OK";         // 聊天室操作成功
    public static final String CMD_ROOM_FAIL = "ROOM_FAIL";     // 聊天室操作失败
    public static final String CMD_SYSTEM = "SYSTEM";           // 服务器系统通知

    private String command;   // 命令类型
    private String sender;    // 发送者用户名
    private String receiver;  // 接收者用户名（群聊时为 null 或 "ALL"）
    private String content;   // 消息内容
    private long timestamp;   // 发送时间戳

    public ChatMessage() {
        this.timestamp = System.currentTimeMillis();
    }

    public ChatMessage(String command, String sender, String receiver, String content) {
        this.command = command;
        this.sender = sender;
        this.receiver = receiver;
        this.content = content;
        this.timestamp = System.currentTimeMillis();
    }

    public String getCommand() { return command; }
    public void setCommand(String command) { this.command = command; }

    public String getSender() { return sender; }
    public void setSender(String sender) { this.sender = sender; }

    public String getReceiver() { return receiver; }
    public void setReceiver(String receiver) { this.receiver = receiver; }

    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }

    public long getTimestamp() { return timestamp; }
    public void setTimestamp(long timestamp) { this.timestamp = timestamp; }

    /**
     * 生成用于历史记录文件名的日期分组键，例如 2026-11-24
     */
    public String dateKey() {
        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd");
        return sdf.format(new java.util.Date(timestamp));
    }

    /**
     * 生成用于聊天记录显示的时间字符串，例如 14:30:05
     */
    public String timeString() {
        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("HH:mm:ss");
        return sdf.format(new java.util.Date(timestamp));
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("[").append(timeString()).append("] ");
        sb.append(sender == null ? "系统" : sender);
        if (receiver != null && !receiver.equals("ALL")) {
            sb.append(" -> ").append(receiver);
        }
        sb.append(": ").append(content);
        return sb.toString();
    }
}
