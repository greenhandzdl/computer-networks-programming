package util;

import java.io.Serializable;

public class ChatMessage implements Serializable {
    private static final long serialVersionUID = 2L;

    public enum Command {
        LOGIN,
        LOGIN_OK,
        LOGIN_FAIL,
        LOGOUT,
        PUBLIC,
        PRIVATE,
        USERLIST,
        HISTORY,
        CREATE_ROOM,
        JOIN_ROOM,
        LEAVE_ROOM,
        DELETE_ROOM,
        ROOM_LIST,
        ROOM_MSG,
        ROOM_OK,
        ROOM_FAIL,
        SYSTEM,
        HEARTBEAT
    }

    private Command command;
    private String sender;
    private String receiver;
    private String content;
    private long timestamp;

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

    public String dateKey() {
        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd");
        return sdf.format(new java.util.Date(timestamp));
    }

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
