package util;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

public class ChatHistory {
    private final String baseDir;

    public ChatHistory(String baseDir) {
        this.baseDir = baseDir;
        File dir = new File(baseDir);
        if (!dir.exists()) {
            dir.mkdirs();
        }
    }

    public void save(ChatMessage msg) {
        if (msg == null) {
            return;
        }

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

    public String query(String query) {
        if (query == null || query.trim().isEmpty()) {
            return "请输入查询关键字：history/<日期> 或 history/<好友用户名>";
        }
        query = query.trim();
        StringBuilder sb = new StringBuilder();

        if (query.startsWith("room:")) {
            String roomName = query.substring("room:".length());
            File roomDir = new File(baseDir, "ROOM:" + roomName);
            appendFiles(roomDir, sb);
            return finish(sb, "群聊 [" + roomName + "] 的历史记录");
        }

        File publicDir = new File(baseDir, "PUBLIC");
        File dateFile = new File(publicDir, query + ".log");
        if (dateFile.exists()) {
            appendFileContent(dateFile, sb);
            return finish(sb, "日期 [" + query + "] 的公共聊天记录");
        }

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
