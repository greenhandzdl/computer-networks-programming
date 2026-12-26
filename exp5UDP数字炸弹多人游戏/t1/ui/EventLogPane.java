package ui;

import javax.swing.*;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.Style;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.Color;
import java.awt.Font;
import java.awt.Insets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.EnumMap;
import java.util.Map;

/**
 * 事件日志窗格：按消息类型着色的滚动日志（深色底 + 彩色富文本）。
 *
 * 类型与配色：
 * - SYSTEM  系统通知（灰、斜体）      - JOIN/LEAVE 加入/退出（绿/橙）
 * - MY_GUESS 我的猜测（天蓝）         - TOO_LOW/TOO_HIGH 太小/太大（蓝/琥珀）
 * - BOMB    命中炸弹（红、加粗）      - WIN 赢家（金、加粗）
 * - ERROR   错误（玫红）              - INFO 普通信息（默认色）
 */
public class EventLogPane extends JTextPane {
    private static final long serialVersionUID = 1L;
    private static final int MAX_LENGTH = 60000;

    public enum LogType { SYSTEM, INFO, WARN, JOIN, LEAVE, MY_GUESS, GUESS, TOO_LOW, TOO_HIGH, BOMB, WIN, ERROR }

    private final Map<LogType, Style> styles = new EnumMap<>(LogType.class);
    private final Style timeStyle;
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm:ss");

    public EventLogPane() {
        setEditable(false);
        setBackground(Theme.FIELD_BG);
        setForeground(Theme.TEXT);
        setCaretColor(Theme.FIELD_BG);
        setFont(Theme.font(Font.PLAIN, 13));
        setMargin(new Insets(10, 12, 10, 12));

        StyledDocument doc = getStyledDocument();
        timeStyle = doc.addStyle("time", null);
        StyleConstants.setForeground(timeStyle, Theme.TEXT_DIM);
        StyleConstants.setFontSize(timeStyle, 12);

        styles.put(LogType.SYSTEM,  style(doc, Theme.TEXT_DIM, Font.ITALIC, 13));
        styles.put(LogType.INFO,    style(doc, Theme.TEXT, Font.PLAIN, 13));
        styles.put(LogType.WARN,    style(doc, Theme.AMBER, Font.PLAIN, 13));
        styles.put(LogType.JOIN,    style(doc, Theme.GREEN, Font.BOLD, 13));
        styles.put(LogType.LEAVE,   style(doc, Theme.ORANGE, Font.PLAIN, 13));
        styles.put(LogType.MY_GUESS, style(doc, Theme.SKY, Font.BOLD, 13));
        styles.put(LogType.GUESS,   style(doc, Theme.TEXT, Font.PLAIN, 13));
        styles.put(LogType.TOO_LOW, style(doc, Theme.SKY, Font.PLAIN, 13));
        styles.put(LogType.TOO_HIGH, style(doc, Theme.AMBER, Font.PLAIN, 13));
        styles.put(LogType.BOMB,    style(doc, Theme.RED, Font.BOLD, 14));
        styles.put(LogType.WIN,     style(doc, Theme.GOLD, Font.BOLD, 14));
        styles.put(LogType.ERROR,   style(doc, new Color(0xFB7185), Font.BOLD, 13));
    }

    private Style style(StyledDocument doc, Color color, int style, float size) {
        Style s = doc.addStyle("log", null);
        StyleConstants.setForeground(s, color);
        StyleConstants.setBold(s, style == Font.BOLD);
        StyleConstants.setItalic(s, style == Font.ITALIC);
        StyleConstants.setFontSize(s, Math.round(size));
        return s;
    }

    /** 追加一条带时间戳的彩色日志（自动滚动到底部） */
    public void append(String text, LogType type) {
        try {
            StyledDocument doc = getStyledDocument();
            if (doc.getLength() > MAX_LENGTH) {
                doc.remove(0, MAX_LENGTH / 2); // 防止长时间运行无限增长
            }
            String time = "[" + timeFormat.format(new Date()) + "] ";
            doc.insertString(doc.getLength(), time, timeStyle);
            doc.insertString(doc.getLength(), text + "\n", styles.get(type));
            setCaretPosition(doc.getLength());
        } catch (BadLocationException e) {
            // 理论上不会发生（只追加不删除光标处内容）
        }
    }

    public void system(String text)  { append(text, LogType.SYSTEM); }
    public void info(String text)    { append(text, LogType.INFO); }
    public void warn(String text)     { append(text, LogType.WARN); }
    public void join(String text)    { append(text, LogType.JOIN); }
    public void leave(String text)   { append(text, LogType.LEAVE); }
    public void myGuess(String text) { append(text, LogType.MY_GUESS); }
    public void guess(String text)   { append(text, LogType.GUESS); }
    public void tooLow(String text)  { append(text, LogType.TOO_LOW); }
    public void tooHigh(String text) { append(text, LogType.TOO_HIGH); }
    public void bomb(String text)    { append(text, LogType.BOMB); }
    public void win(String text)     { append(text, LogType.WIN); }
    public void error(String text)   { append(text, LogType.ERROR); }

    public void clearLog() {
        try {
            getStyledDocument().remove(0, getStyledDocument().getLength());
        } catch (BadLocationException e) {
            // ignore
        }
    }
}
