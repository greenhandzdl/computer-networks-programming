package util;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * 实验四：UDP 套接字编程
 * 聊天记录保存管理器 - 选择实现的功能（功能4）
 *
 * 支持：
 * 1. 按日期查看历史记录（history/2026-11-24）
 * 2. 按好友查看历史记录（history/USERNAME，表示与该用户的私聊记录）
 * 3. 群聊历史按房间维度保存（history/ROOM:roomName）
 */

/**
 * 文件系统模拟的输出
 * ./history_logs/
 * ├── PUBLIC/                          # 1. 公共广播记录目录
 * │   ├── 2026-11-24.log               # 2026年11月24日的公共消息
 * │   └── 2026-11-25.log               # 2026年11月25日的公共消息
 * │
 * ├── PRIVATE:alice_bob/               # 2. 私聊记录目录 (按用户名首字母排序: alice < bob)
 * │   ├── 2026-11-24.log               # alice 和 bob 在 24号 的私聊
 * │   └── 2026-11-25.log               # alice 和 bob 在 25号 的私聊
 * │
 * ├── PRIVATE:alice_charlie/           # 私聊记录目录 (按用户名首字母排序: alice < charlie)
 * │   └── 2026-11-25.log               # alice 和 charlie 在 25号 的私聊
 * │
 * └── ROOM:general/                    # 3. 群聊/房间记录目录 (以 "ROOM:" 为前缀)
 *     ├── 2026-11-24.log               # general 房间 24号 的聊天记录
 *     └── 2026-11-25.log               # general 房间 25号 的聊天记录
 *
 * 3 directories, 7 files
 *
 * Public:
 * [2026-11-24 10:15:32] [ROOM:general] alice: 大家早上好！
 * [2026-11-24 10:16:05] [ROOM:general] bob: 早啊，今天的任务是什么？
 * [2026-11-24 14:30:00] [ROOM:general] charlie: 下午三点开会，记得参加。
 *
 * Private:
 * [2026-11-24 09:00:00] [PRIVATE] alice -> bob: 昨天的代码你看了吗？
 * [2026-11-24 09:05:12] [PRIVATE] bob -> alice: 看了，有个小bug，我改一下发你。
 */

public class ChatHistory {

    /** 历史记录根目录 */
    private final String baseDir;

    public ChatHistory(String baseDir) {
        this.baseDir = baseDir;
        File dir = new File(baseDir);
        if (!dir.exists()) {
            dir.mkdirs();
        }
    }

    /**
     * 保存一条聊天消息
     * @param msg 聊天消息
     */
    public void save(ChatMessage msg) {
        if (msg == null) {
            return;
        }
        // 私聊按好友名（双方中较小的那个）归档，群聊按房间名归档，群发按日期归档
        String key;
        if (msg.getCommand() == ChatMessage.Command.PRIVATE) {
            String a = msg.getSender() == null ? "" : msg.getSender();
            String b = msg.getReceiver() == null ? "" : msg.getReceiver();
            key = "PRIVATE:" + (a.compareTo(b) < 0 ? a + "_" + b : b + "_" + a);
        } else if (msg.getCommand() == ChatMessage.Command.PUBLIC
                && msg.getReceiver() != null && !"ALL".equals(msg.getReceiver())) {
            key = "ROOM:" + msg.getReceiver();
        } else {
            key = "PUBLIC";
        }
        appendToFile(key + "/" + msg.dateKey() + ".log", msg.toString());
    }

    /**
     * 追加写入文件（线程安全）
     */
    private synchronized void appendToFile(String relativePath, String line) {
        File f = new File(baseDir, relativePath);
        f.getParentFile().mkdirs();
        try (BufferedWriter w = new BufferedWriter(new FileWriter(f, true))) {
            w.write(line);
            w.newLine();
        } catch (IOException e) {
            System.err.println("保存历史记录失败: " + e.getMessage());
        }
    }

    /**
     * 按日期或好友查看历史记录
     * @param query 例如 "2026-11-24"、"alice"、"room:general"
     * @return 历史记录文本，未找到返回提示字符串
     */
    public String query(String query) {
        if (query == null || query.trim().isEmpty()) {
            return "请输入查询关键字：history/<日期> 或 history/<好友用户名>";
        }
        query = query.trim();
        StringBuilder sb = new StringBuilder();

        if (query.startsWith("room:")) {
            // 群聊历史：按日期列出房间当天记录
            String roomName = query.substring("room:".length());
            File roomDir = new File(baseDir, "ROOM:" + roomName);
            appendFiles(roomDir, sb);
            return finish(sb, "群聊 [" + roomName + "] 的历史记录");
        }

        // 先尝试按日期匹配（群聊记录）
        File publicDir = new File(baseDir, "PUBLIC");
        File dateFile = new File(publicDir, query + ".log");
        if (dateFile.exists()) {
            appendFileContent(dateFile, sb);
            return finish(sb, "日期 [" + query + "] 的公共聊天记录");
        }

        // 再尝试按好友名匹配私聊记录
        File privateDir = new File(baseDir);
        boolean found = false;
        File[] subDirs = privateDir.listFiles(File::isDirectory);
        if (subDirs != null) {
            for (File d : subDirs) {
                if (d.getName().startsWith("PRIVATE:") && d.getName().contains(query)) {
                    appendFiles(d, sb);
                    found = true;
                }
            }
        }
        if (found) {
            return finish(sb, "与 [" + query + "] 的私聊记录");
        }

        // 最后：按日期匹配所有 PUBLIC 目录之外的日志文件
        File[] anyFiles = privateDir.listFiles(File::isFile);
        if (anyFiles != null) {
            for (File f : anyFiles) {
                if (f.getName().equals(query + ".log")) {
                    appendFileContent(f, sb);
                    found = true;
                }
            }
        }
        if (found) {
            return finish(sb, "[" + query + "] 的历史记录");
        }
        return "未找到与 [" + query + "] 相关的历史记录";
    }

    private void appendFiles(File dir, StringBuilder sb) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        File[] files = dir.listFiles(File::isFile);
        if (files == null) {
            return;
        }
        Arrays.sort(files);
        for (File f : files) {
            appendFileContent(f, sb);
        }
    }

    private void appendFileContent(File f, StringBuilder sb) {
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append("\n");
            }
        } catch (IOException ignored) {
        }
    }

    private String finish(StringBuilder sb, String title) {
        if (sb.length() == 0) {
            return title + "：暂无记录";
        }
        return "===== " + title + " =====\n" + sb;
    }
}
