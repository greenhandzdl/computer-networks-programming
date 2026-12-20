package util;

import java.io.Serializable;

/**
 * 实验四：UDP 套接字编程
 * 聊天程序消息协议类
 *
 * 使用 UDP 传输，DatagramPacket 携带的对象需要可序列化。
 * 一条消息由：协议类型 + 发送者 + 接收者 + 内容 + 时间戳 组成。
 *
 * 协议类型原为一组 public static final String 常量（CMD_*），现改为枚举 {@link Command}：
 * 类型安全、杜绝拼写错误、switch 可直接对枚举分支（case 标签无需类名前缀）。
 * 枚举本身可序列化，UDP 传输不受影响。
 */
public class ChatMessage implements Serializable {

    private static final long serialVersionUID = 2L;

    /**
     * 消息命令类型（取代原先的 CMD_* 字符串常量）
     */
    public enum Command {
        LOGIN,          // 注册/登录请求
        LOGIN_OK,       // 登录成功
        LOGIN_FAIL,     // 登录失败（用户名已在线）
        LOGOUT,         // 注销
        PUBLIC,         // 群聊
        PRIVATE,        // 私聊
        USERLIST,       // 在线用户列表（内容为逗号分隔用户名）
        HISTORY,        // 历史记录查询（请求与响应）
        CREATE_ROOM,    // 创建聊天室（content=房间名）
        JOIN_ROOM,      // 加入聊天室（content=房间名）
        LEAVE_ROOM,     // 退出聊天室（content=房间名）
        DELETE_ROOM,    // 删除聊天室（content=房间名，仅房主）
        ROOM_LIST,      // 查询聊天室列表
        ROOM_MSG,       // 聊天室消息（receiver=房间名）
        ROOM_OK,        // 聊天室操作成功
        ROOM_FAIL,      // 聊天室操作失败
        SYSTEM          // 服务器系统通知
    }

    private Command command;   // 命令类型
    private String sender;     // 发送者用户名
    private String receiver;   // 接收者用户名（群聊时为 null 或 "ALL"）
    private String content;    // 消息内容
    private long timestamp;    // 发送时间戳

    public ChatMessage() {
        this.timestamp = System.currentTimeMillis();
    }

    public ChatMessage(Command command, String sender, String receiver, String content) {
        this.command = command;
        this.sender = sender;
        this.receiver = receiver;
        this.content = content;
        this.timestamp = System.currentTimeMillis();
    }

    public Command getCommand() { return command; }
    public void setCommand(Command command) { this.command = command; }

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
