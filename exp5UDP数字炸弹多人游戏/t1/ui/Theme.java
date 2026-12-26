package ui;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/**
 * 全局主题：配色、字体与通用绘制助手。
 *
 * 设计风格“深夜街机”：深蓝底 + 靛紫渐变标题栏 + 多彩强调色
 * （天蓝=主行动、紫=辅助、绿=成功、琥珀=回合提示、红=炸弹/危险、金=赢家）。
 * 服务器与客户端界面共用本主题，保证整体视觉统一。
 */
public final class Theme {
    private Theme() {
    }

    // ---- 背景与面板 ----
    // 页面深底 #0B1220、面板 #131D33 由两个 .form 的 <background> 直接定义
    //（表单是配色的唯一来源，见 BombGameServerGUI.form / BombGameClient.form），
    // 这里只保留自绘组件用得到的颜色。
    public static final Color CARD      = new Color(0x1B2A47); // 卡片
    public static final Color CARD_LINE = new Color(0x2C3E66); // 卡片描边/分隔
    public static final Color FIELD_BG  = new Color(0x0E1729); // 输入框/日志底

    // ---- 文字 ----
    public static final Color TEXT      = new Color(0xE9EEF8);
    public static final Color TEXT_DIM  = new Color(0x8CA0C4);

    // ---- 强调色 ----
    public static final Color INDIGO = new Color(0x4F46E5);
    public static final Color VIOLET = new Color(0x7C3AED);
    public static final Color SKY    = new Color(0x38BDF8);
    public static final Color GREEN  = new Color(0x34D399);
    public static final Color AMBER  = new Color(0xFBBF24);
    public static final Color ORANGE = new Color(0xFB923C);
    public static final Color RED    = new Color(0xF43F5E);
    public static final Color GOLD   = new Color(0xFACC15);
    public static final Color GRAY   = new Color(0x64748B);

    private static final Color[] AVATAR_COLORS = {
            SKY, VIOLET, GREEN, ORANGE, new Color(0xF472B6), new Color(0x22D3EE), GOLD, new Color(0xA3E635)
    };

    /** 按默认字体派生指定风格/字号的字体（中文环境自动落到系统中文字体） */
    public static Font font(int style, float size) {
        Font base = new Font(Font.SANS_SERIF, Font.PLAIN, 13);
        return base.deriveFont(style, size);
    }

    /** 由昵称稳定地映射一个头像颜色（同名玩家颜色一致） */
    public static Color avatarColor(String name) {
        int h = 0;
        for (char ch : name.toCharArray()) {
            h = h * 31 + ch;
        }
        return AVATAR_COLORS[Math.abs(h) % AVATAR_COLORS.length];
    }

    /** 开启抗锯齿（自绘组件统一调用） */
    public static void antialias(Graphics2D g2) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    }

    /** 提亮（f>0）或加深（f<0）颜色 */
    public static Color shade(Color c, float f) {
        int r = clamp255((int) Math.round(c.getRed() * (1 + f)));
        int g = clamp255((int) Math.round(c.getGreen() * (1 + f)));
        int b = clamp255((int) Math.round(c.getBlue() * (1 + f)));
        int a = c.getAlpha();
        return new Color(r, g, b, a);
    }

    /** 带透明度的颜色副本 */
    public static Color withAlpha(Color c, int alpha) {
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), alpha);
    }

    private static int clamp255(int v) {
        return Math.max(0, Math.min(255, v));
    }
}
