import utils.game.GameRules;
import utils.net.ClientTransport;
import utils.net.ServerTransport;
import utils.room.GameRoom;

/**
 * 全局配置：客户端与服务器都只认这里。
 *
 * ★ 切换传输层只改下面 PROTOCOL 一行，客户端与服务器同时生效：
 *     Protocol.UDP → utils.udp.UdpClientTransport / UdpServerTransport
 *     Protocol.TCP → utils.tcp.TcpClientTransport / TcpServerTransport
 *   除此之外没有任何地方直接 new 具体传输类——想加第三种传输，只需实现
 *   utils.net.ClientTransport / utils.net.ServerTransport 并在这里加一个分支。
 *
 * ★ 改游戏规则改 RULES（数字范围、最少人数、昵称长度），逻辑层不用动。
 */
public final class configure {

    private configure() {
    }

    /** 支持的传输层 */
    public enum Protocol {
        UDP, TCP
    }

    /** ★ 传输层实现：UDP / TCP。改这一行即可同时切换客户端与服务器；
     *  非 final 是为了让集成测试能在同一进程里把两种实现各跑一遍。 */
    public static Protocol PROTOCOL = Protocol.UDP;

    /** 默认端口（命令行与界面输入框的默认值） */
    public static final int DEFAULT_PORT = 9900;

    /**
     * ★ 游戏规则：改这里即可改玩法（数字范围 / 最少开局人数 / 昵称长度上限）。
     *   非 final：运行期也能换（服务器界面或测试调用 GameRoom.setRules），
     *   换完后**下一局**按新规则开局，对局进行中会被拒绝。
     */
    public static GameRules RULES = GameRules.standard();

    /** 当前协议名，用于界面与日志 */
    public static String protocolName() {
        return PROTOCOL == Protocol.TCP ? "TCP" : "UDP";
    }

    /** 按 PROTOCOL 创建客户端传输层 */
    public static ClientTransport newClientTransport(String host, int port) throws Exception {
        switch (PROTOCOL) {
            case TCP:
                return new utils.tcp.TcpClientTransport(host, port);
            case UDP:
            default:
                return new utils.udp.UdpClientTransport(host, port);
        }
    }

    /** 按 PROTOCOL 创建服务器传输层 */
    public static ServerTransport newServerTransport(int port) {
        switch (PROTOCOL) {
            case TCP:
                return new utils.tcp.TcpServerTransport(port);
            case UDP:
            default:
                return new utils.udp.UdpServerTransport(port);
        }
    }
}
