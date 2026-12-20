package util;

import java.util.*;

/**
 * 实验四：UDP 套接字编程
 * 用户管理器 - 负责用户的注册、身份验证、注销
 *
 * 本实现采用内存注册表 + 可选文件持久化两种方式，
 * 所有公共方法均加 synchronized，保证多线程安全。
 */
public class UserManager {

    /** 内存中的在线用户表: username -> User */
    private final Map<String, User> onlineUsers = new LinkedHashMap<>();

    /** 已注册用户（用于身份验证），实际项目中可落地为文件/数据库 */
    private final Map<String, String> registeredUsers = new LinkedHashMap<>();

    private final Object lock = new Object();

    /**
     * 用户对象
     */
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

    /**
     * 用户注册
     * @return true 表示注册成功，false 表示用户名已存在
     */
    public boolean register(String username, String password) {
        if (username == null || username.trim().isEmpty()
                || password == null || password.trim().isEmpty()) {
            return false;
        }
        synchronized (lock) {
            if (registeredUsers.containsKey(username)) {
                return false;   // 用户名重复，注册失败
            }
            registeredUsers.put(username, password);
            return true;
        }
    }

    /**
     * 身份验证（登录）
     * @return 验证通过返回 User 对象，否则返回 null
     */
    public User login(String username, String password) {
        synchronized (lock) {
            String pwd = registeredUsers.get(username);
            if (pwd == null || !pwd.equals(password)) {
                return null; // 用户不存在或密码错误
            }
            User user = onlineUsers.get(username);
            if (user != null && user.isOnline()) {
                return null;   // 该用户已在线，拒绝重复登录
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

    /**
     * 注销用户
     */
    public void logout(String username) {
        synchronized (lock) {
            User user = onlineUsers.get(username);
            if (user != null) {
                user.setOnline(false);
                onlineUsers.remove(username);
            }
        }
    }

    /**
     * 判断用户是否在线
     */
    public boolean isOnline(String username) {
        synchronized (lock) {
            User user = onlineUsers.get(username);
            return user != null && user.isOnline();
        }
    }

    /**
     * 获取在线用户列表（用户名数组）
     */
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

    /**
     * 刷新用户活跃时间（心跳）
     */
    public void touch(String username) {
        synchronized (lock) {
            User user = onlineUsers.get(username);
            if (user != null) {
                user.touch();
            }
        }
    }
}
