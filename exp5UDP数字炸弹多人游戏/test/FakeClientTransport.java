import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import utils.net.ClientTransport;
import utils.protocol.GameMessage;

/**
 * 假的客户端传输层：不碰 socket，只记录“客户端发了什么”，服务器回执由测试手动投递。
 * 这样 ClientSession 的每条分支都能同步、确定地测到，不靠 sleep 等网络。
 */
class FakeClientTransport implements ClientTransport {

    /** 按发送顺序记录的所有报文 */
    final List<GameMessage> sent = new CopyOnWriteArrayList<>();
    private final AtomicInteger seqGenerator = new AtomicInteger();
    private volatile Handler handler;
    private volatile String myName;
    volatile boolean closed;

    @Override
    public void setHandler(Handler handler) {
        this.handler = handler;
    }

    @Override
    public void setMyName(String name) {
        this.myName = name;
    }

    @Override
    public void start() {
    }

    @Override
    public void send(GameMessage msg) {
        sent.add(msg);
    }

    @Override
    public void sendGuess(int number, int seq) {
        GameMessage m = new GameMessage(GameMessage.Command.GUESS, myName, "");
        m.setNumber(number);
        m.setSeq(seq);
        sent.add(m);
    }

    @Override
    public int nextSeq() {
        return seqGenerator.incrementAndGet();
    }

    @Override
    public void close() {
        closed = true;
    }

    String myName() {
        return myName;
    }

    /** 模拟服务器发来一条报文（在调用线程同步回调，等价于收报线程） */
    void deliver(GameMessage msg) {
        handler.onMessage(msg);
    }

    /** 最近一条某命令的报文（没有则 null） */
    GameMessage last(GameMessage.Command command) {
        for (int i = sent.size() - 1; i >= 0; i--) {
            if (sent.get(i).getCommand() == command) {
                return sent.get(i);
            }
        }
        return null;
    }

    int count(GameMessage.Command command) {
        int n = 0;
        for (GameMessage m : sent) {
            if (m.getCommand() == command) {
                n++;
            }
        }
        return n;
    }
}
