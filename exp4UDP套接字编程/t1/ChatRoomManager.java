import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 实验四：UDP 套接字编程
 * 聊天室管理器 - 负责聊天室的建立、删除和用户的加入/退出
 *
 * 一个聊天室维护一个成员集合；用户可以创建房间、加入房间、退出房间、解散房间。
 * 所有操作均为线程安全。
 */
public class ChatRoomManager {

    private final Map<String, ChatRoom> rooms = new ConcurrentHashMap<>();

    /**
     * 聊天室对象
     */
    public static class ChatRoom {
        private final String roomId;
        private final String roomName;
        private final String owner;                 // 房主
        private final Set<String> members = ConcurrentHashMap.newKeySet();

        public ChatRoom(String roomId, String roomName, String owner) {
            this.roomId = roomId;
            this.roomName = roomName;
            this.owner = owner;
            this.members.add(owner);
        }

        public String getRoomId() { return roomId; }
        public String getRoomName() { return roomName; }
        public String getOwner() { return owner; }
        public Set<String> getMembers() { return members; }

        public boolean addMember(String username) { return members.add(username); }
        public boolean removeMember(String username) { return members.remove(username); }
        public int size() { return members.size(); }

        @Override
        public String toString() {
            return roomName + " (成员数: " + members.size() + ", 房主: " + owner + ")";
        }
    }

    /**
     * 建立聊天室
     */
    public ChatRoom createRoom(String roomName, String owner) {
        String roomId = UUID.randomUUID().toString().substring(0, 8);
        ChatRoom room = new ChatRoom(roomId, roomName, owner);
        rooms.put(roomId, room);
        return room;
    }

    /**
     * 删除聊天室（仅房主可删除）
     */
    public boolean deleteRoom(String roomId, String requester) {
        ChatRoom room = rooms.get(roomId);
        if (room == null || !room.getOwner().equals(requester)) {
            return false;
        }
        return rooms.remove(roomId) != null;
    }

    /**
     * 加入聊天室
     */
    public boolean joinRoom(String roomId, String username) {
        ChatRoom room = rooms.get(roomId);
        if (room == null) {
            return false;
        }
        return room.addMember(username);
    }

    /**
     * 退出聊天室
     */
    public boolean leaveRoom(String roomId, String username) {
        ChatRoom room = rooms.get(roomId);
        if (room == null) {
            return false;
        }
        boolean removed = room.removeMember(username);
        // 房间无人时自动销毁
        if (room.size() == 0) {
            rooms.remove(roomId);
        }
        return removed;
    }

    /**
     * 根据房间名查找房间（模糊匹配，返回第一个）
     */
    public ChatRoom findRoomByName(String roomName) {
        for (ChatRoom room : rooms.values()) {
            if (room.getRoomName().equals(roomName)) {
                return room;
            }
        }
        return null;
    }

    /**
     * 获取指定房间内的成员列表
     */
    public List<String> getRoomMembers(String roomId) {
        ChatRoom room = rooms.get(roomId);
        if (room == null) {
            return Collections.emptyList();
        }
        return new ArrayList<>(room.getMembers());
    }

    /**
     * 获取全部房间列表
     */
    public List<ChatRoom> listRooms() {
        return new ArrayList<>(rooms.values());
    }

    /**
     * 判断用户是否在某房间中
     */
    public boolean isMember(String roomId, String username) {
        ChatRoom room = rooms.get(roomId);
        return room != null && room.getMembers().contains(username);
    }

    /**
     * 将用户从所有聊天室中移除（用户注销时调用）
     * @return 实际退出的房间数量
     */
    public int removeUserFromAllRooms(String username) {
        int count = 0;
        Iterator<Map.Entry<String, ChatRoom>> it = rooms.entrySet().iterator();
        while (it.hasNext()) {
            ChatRoom room = it.next().getValue();
            if (room.removeMember(username)) {
                count++;
                // 房间无人时自动销毁
                if (room.size() == 0) {
                    it.remove();
                }
            }
        }
        return count;
    }
}
