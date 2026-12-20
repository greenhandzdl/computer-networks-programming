package util;

import java.util.*;

public class UserManager {
    private final Map<String, User> onlineUsers = new LinkedHashMap<>();

    private final Map<String, String> registeredUsers = new LinkedHashMap<>();

    private final Object lock = new Object();

    public static class User {
        private final String username;
        private final String password;
        private volatile boolean online;
        private volatile long lastActiveTime;

        public User(String username, String password) {
            this.username = username;
            this.password = password;
            this.online = false;
            this.lastActiveTime = System.currentTimeMillis();
        }

        public String getUsername() { return username; }
        public String getPassword() { return password; }
        public boolean isOnline() { return online; }
        public void setOnline(boolean online) { this.online = online; }
        public long getLastActiveTime() { return lastActiveTime; }
        public void touch() { this.lastActiveTime = System.currentTimeMillis(); }
    }

    public boolean register(String username, String password) {
        if (username == null || username.trim().isEmpty()
                || password == null || password.trim().isEmpty()) {
            return false;
        }
        synchronized (lock) {
            if (registeredUsers.containsKey(username)) {
                return false;
            }
            registeredUsers.put(username, password);
            return true;
        }
    }

    public User login(String username, String password) {
        synchronized (lock) {
            String pwd = registeredUsers.get(username);
            if (pwd == null || !pwd.equals(password)) {
                return null;
            }
            User user = onlineUsers.get(username);
            if (user != null && user.isOnline()) {
                return null;
            }
            if (user == null) {
                user = new User(username, password);
                onlineUsers.put(username, user);
            }
            user.setOnline(true);
            user.touch();
            return user;
        }
    }

    public void logout(String username) {
        synchronized (lock) {
            User user = onlineUsers.get(username);
            if (user != null) {
                user.setOnline(false);
                onlineUsers.remove(username);
            }
        }
    }

    public boolean isOnline(String username) {
        synchronized (lock) {
            User user = onlineUsers.get(username);
            return user != null && user.isOnline();
        }
    }

    public List<String> getOnlineUserList() {
        synchronized (lock) {
            List<String> list = new ArrayList<>();
            for (User u : onlineUsers.values()) {
                if (u.isOnline()) {
                    list.add(u.getUsername());
                }
            }
            return list;
        }
    }

    /** 返回在线但已超时（最近一次活跃距今超过 timeoutMs）的用户名，供服务端清理僵尸连接 */
    public List<String> getTimedOutUsers(long timeoutMs) {
        synchronized (lock) {
            List<String> timedOut = new ArrayList<>();
            long now = System.currentTimeMillis();
            for (User u : onlineUsers.values()) {
                if (u.isOnline() && now - u.getLastActiveTime() > timeoutMs) {
                    timedOut.add(u.getUsername());
                }
            }
            return timedOut;
        }
    }

    public void touch(String username) {
        synchronized (lock) {
            User user = onlineUsers.get(username);
            if (user != null) {
                user.touch();
            }
        }
    }
}
