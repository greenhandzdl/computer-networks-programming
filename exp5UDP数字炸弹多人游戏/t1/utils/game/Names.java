package utils.game;


import utils.room.GameRoom;
import utils.room.RoomManager;
/**
 * 服务端文本规范化：玩家名、房间号统一按 trim 后的文本比较。
 *
 * 规则只有一条：首尾空白去掉、null 当空串。它不负责长度限制（昵称上限由
 * GameRules 在加入时校验）、也不负责转义 —— 只做“同一个名字”这件事。
 *
 * 为什么单独一个类：GameRoom 和 RoomManager 都在做这件事，规则如果各写一份，
 * 哪天改了一处忘了另一处，玩家就会在「名单里」和「路由表里」变成两个不同的人。
 */
public final class Names {
    private Names() {
    }

    public static String normalize(String raw) {
        return raw == null ? "" : raw.trim();
    }
}
