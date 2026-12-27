package utils.game;


import utils.protocol.GameSnapshot;
/**
 * 面向用户的文案集中处。
 *
 * 服务器把“猜测结果 / 拒绝原因 / 入房提示”直接写进报文与日志，客户端原样显示，
 * 因此这些措辞是全系统共用的：集中到一个类，改口吻只需动这里；
 * 也保证文案里的数字范围取自**当前规则**，而不是写死 1–1000。
 */
public final class Texts {

    private Texts() {
    }

    /** 猜测结果（太大 / 太小 / 命中） */
    public static String verdict(GameSnapshot.Verdict v) {
        if (v == null) {
            return "";
        }
        switch (v) {
            case TOO_HIGH: return "太大了";
            case TOO_LOW:  return "太小了";
            case BOMB:     return "💥 命中炸弹！";
            default:       return "";
        }
    }

    /** 猜测被拒绝的原因；范围取自当前规则，自定义规则时文案不会说谎 */
    public static String guessError(GameEngine.GuessError e, GameSnapshot s, GameRules rules) {
        GameRules r = rules == null ? GameRules.standard() : rules;
        if (e == null) {
            return "猜测被拒绝";
        }
        switch (e) {
            case NOT_PLAYING:   return "当前没有进行中的对局";
            case NOT_IN_GAME:   return "你不在本局游戏中或已被淘汰";
            case OUT_OF_RANGE:  return "数字必须在 " + r.minNumber + "–" + r.maxNumber + " 之间";
            case NOT_YOUR_TURN: return "还没轮到你猜测";
            case OUT_OF_CURRENT_RANGE:
                return s == null ? "超出当前有效范围"
                        : "超出当前有效范围（" + s.getLowHint() + "–" + s.getHighHint() + "）";
            default:            return "猜测被拒绝";
        }
    }

    /** 轮到你的横幅文案；范围取自当前规则，自定义规则时文案不会说谎 */
    public static String bannerTurn(GameRules rules) {
        GameRules r = rules == null ? GameRules.standard() : rules;
        return "🎯 轮到你了！输入 " + r.minNumber + "–" + r.maxNumber + " 的数字";
    }

    /** 入房成功提示（对局进行中不允许加入，因此只有这一种欢迎语） */
    public static String welcome(String name, GameRules rules) {
        GameRules r = rules == null ? GameRules.standard() : rules;
        return "欢迎 " + name + " 加入数字炸弹！轮流猜 " + r.minNumber + "–" + r.maxNumber
                + "，命中炸弹者淘汰，最后存活者获胜。";
    }

    /** 入房被拒的原因 */
    public static String joinRejected(GameEngine.JoinResult r, GameRules rules) {
        GameRules g = rules == null ? GameRules.standard() : rules;
        if (r == GameEngine.JoinResult.INVALID_NAME) {
            return "昵称不能为空，且不超过 " + g.maxNameLength + " 个字符";
        }
        if (r == GameEngine.JoinResult.ALREADY_IN_GAME) {
            return "你已在本局游戏中，请等待本局结束再加入";
        }
        return "加入被拒绝";
    }
}
