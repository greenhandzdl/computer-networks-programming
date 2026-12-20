package util;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class ChatRoomManager {
    private final Map<String, ChatRoom> rooms = new ConcurrentHashMap<>();

    private final Object lock = new Object();

    public static class ChatRoom {
        private final String roomId;
        private final String roomName;
        private final String owner;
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

    public ChatRoom createRoom(String roomName, String owner) {
        String roomId = UUID.randomUUID().toString().substring(0, 8);
        ChatRoom room = new ChatRoom(roomId, roomName, owner);
        rooms.put(roomId, room);
        return room;
    }

    public ChatRoom createRoomIfAbsent(String roomName, String owner) {
        synchronized (lock) {
            if (findRoomByName(roomName) != null) {
                return null;
            }
            return createRoom(roomName, owner);
        }
    }

    public boolean deleteRoom(String roomId, String requester) {
        synchronized (lock) {
            ChatRoom room = rooms.get(roomId);
            if (room == null || !room.getOwner().equals(requester)) {
                return false;
            }
            return rooms.remove(roomId) != null;
        }
    }

    public boolean joinRoom(String roomId, String username) {
        ChatRoom room = rooms.get(roomId);
        if (room == null) {
            return false;
        }
        return room.addMember(username);
    }

    public boolean leaveRoom(String roomId, String username) {
        synchronized (lock) {
            ChatRoom room = rooms.get(roomId);
            if (room == null) {
                return false;
            }
            boolean removed = room.removeMember(username);

            if (room.size() == 0) {
                rooms.remove(roomId);
            }
            return removed;
        }
    }

    public ChatRoom findRoomByName(String roomName) {
        for (ChatRoom room : rooms.values()) {
            if (room.getRoomName().equals(roomName)) {
                return room;
            }
        }
        return null;
    }

    public List<String> getRoomMembers(String roomId) {
        ChatRoom room = rooms.get(roomId);
        if (room == null) {
            return Collections.emptyList();
        }
        return new ArrayList<>(room.getMembers());
    }

    public List<ChatRoom> listRooms() {
        return new ArrayList<>(rooms.values());
    }

    public boolean isMember(String roomId, String username) {
        ChatRoom room = rooms.get(roomId);
        return room != null && room.getMembers().contains(username);
    }

    public int removeUserFromAllRooms(String username) {
        synchronized (lock) {
            int count = 0;
            Iterator<Map.Entry<String, ChatRoom>> it = rooms.entrySet().iterator();
            while (it.hasNext()) {
                ChatRoom room = it.next().getValue();
                if (room.removeMember(username)) {
                    count++;

                    if (room.size() == 0) {
                        it.remove();
                    }
                }
            }
            return count;
        }
    }
}
