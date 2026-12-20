package ui;

import util.ChatMessage;

import javax.swing.*;
import javax.swing.text.*;
import java.awt.*;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 聊天面板：消息显示区 + 输入区 + 富文本渲染（时间戳、发送者着色、系统消息灰体）。
 * 直接渲染 util.ChatMessage，不再另定义消息结构体。
 * 发送通过 {@link SendCallback} 回调交给控制器（ChatClientGUI）路由。
 */
public class ChatPanel extends JPanel {

    public interface SendCallback {
        void onSend(String text);
    }

    private static final String NL = System.lineSeparator();

    private final SendCallback callback;
    private final JTextPane chatPane;
    private final JLabel targetLabel;
    private final JTextField inputField;

    private AttributeSet tsAttrs, contentAttrs, mySenderAttrs, sysAttrs;
    private final Map<String, AttributeSet> userSenderAttrs = new HashMap<>();

    public ChatPanel(SendCallback callback) {
        super(new BorderLayout(0, 6));
        this.callback = callback;
        setBorder(BorderFactory.createEmptyBorder(6, 0, 6, 6));
        initStyles();

        targetLabel = new JLabel(" ", SwingConstants.LEFT);
        targetLabel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Color.LIGHT_GRAY),
                BorderFactory.createEmptyBorder(4, 4, 4, 4)));
        add(targetLabel, BorderLayout.NORTH);

        chatPane = new JTextPane();
        chatPane.setEditable(false);
        add(new JScrollPane(chatPane), BorderLayout.CENTER);

        JPanel inputPanel = new JPanel(new BorderLayout(6, 0));
        inputField = new JTextField();
        inputField.addActionListener(e -> submit());
        JButton sendBtn = new JButton("发送");
        sendBtn.addActionListener(e -> submit());
        inputPanel.add(inputField, BorderLayout.CENTER);
        inputPanel.add(sendBtn, BorderLayout.EAST);
        add(inputPanel, BorderLayout.SOUTH);
    }

    private void submit() {
        String text = inputField.getText().trim();
        if (text.isEmpty()) return;
        inputField.setText("");
        callback.onSend(text);
    }

    public void focusInput() {
        inputField.requestFocusInWindow();
    }

    public void setTarget(String title) {
        targetLabel.setText(title);
    }

    /** 渲染整个会话（切换会话时调用） */
    public void renderConversation(List<ChatMessage> messages, String self) {
        StyledDocument d = chatPane.getStyledDocument();
        try {
            d.remove(0, d.getLength());
        } catch (BadLocationException e) {
            // ignore
        }
        if (messages != null) {
            for (ChatMessage m : messages) {
                appendToDoc(m, self);
            }
        }
        chatPane.setCaretPosition(d.getLength());
    }

    /** 追加一条消息（当前会话收到新消息时调用） */
    public void appendMessage(ChatMessage m, String self) {
        appendToDoc(m, self);
        chatPane.setCaretPosition(chatPane.getStyledDocument().getLength());
    }

    private void appendToDoc(ChatMessage m, String self) {
        try {
            StyledDocument d = chatPane.getStyledDocument();
            appendStyled(d, "[" + m.timeString() + "] ", tsAttrs);
            if (isSystem(m)) {
                appendStyled(d, "-- " + m.getContent() + " --" + NL, sysAttrs);
            } else {
                boolean mine = self != null && self.equals(m.getSender());
                String name = mine ? "我" : m.getSender();
                appendStyled(d, name + ": ", mine ? mySenderAttrs : senderAttrsFor(name));
                appendStyled(d, m.getContent() + NL, contentAttrs);
            }
        } catch (BadLocationException e) {
            // ignore
        }
    }

    /**
     * 在文档末尾追加一个带样式的片段。
     * 注意：每段都必须取当前 d.getLength() 作为插入位置；
     * 若复用早先取到的偏移量，多段会插到同一位置、顺序反转（消息显示错乱的根源）。
     */
    private void appendStyled(StyledDocument d, String text, AttributeSet attrs) throws BadLocationException {
        d.insertString(d.getLength(), text, attrs);
    }

    /** 系统类消息（系统通知、聊天室操作结果）以灰体居中样式显示 */
    private boolean isSystem(ChatMessage m) {
        ChatMessage.Command c = m.getCommand();
        return c == ChatMessage.Command.SYSTEM || c == ChatMessage.Command.ROOM_OK;
    }

    private void initStyles() {
        tsAttrs = makeAttrs(Color.GRAY, false, false, 11);
        contentAttrs = makeAttrs(Color.DARK_GRAY, false, false, 13);
        mySenderAttrs = makeAttrs(new Color(0x18, 0x90, 0xFF), true, false, 13);
        sysAttrs = makeAttrs(Color.GRAY, false, true, 12);
    }

    private AttributeSet makeAttrs(Color fg, boolean bold, boolean italic, int size) {
        StyleContext sc = StyleContext.getDefaultStyleContext();
        AttributeSet as = sc.addAttribute(SimpleAttributeSet.EMPTY, StyleConstants.Foreground, fg);
        if (bold) as = sc.addAttribute(as, StyleConstants.Bold, true);
        if (italic) as = sc.addAttribute(as, StyleConstants.Italic, true);
        if (size > 0) as = sc.addAttribute(as, StyleConstants.FontSize, size);
        return as;
    }

    private AttributeSet senderAttrsFor(String user) {
        return userSenderAttrs.computeIfAbsent(user, u -> {
            int h = Math.abs(u.hashCode()) % 360;
            Color c = Color.getHSBColor(h / 360f, 0.62f, 0.62f);
            return makeAttrs(c, true, false, 13);
        });
    }
}
