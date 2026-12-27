package utils.udp;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import utils.net.ClientTransport;
import utils.net.Translate;
import utils.net.TransportLimits;
import utils.protocol.GameMessage;

/**
 * UDP 客户端传输层：DatagramSocket 收发 + 心跳 + 猜测报文的应用层可靠化。
 *
 * UDP 不可靠，因此关键操作（猜数字）做应用层确认重发：
 * - 每个 GUESS 带客户端生成的递增 seq；
 * - 服务器处理后回 GUESS_ACK（同一 seq），并按 seq 去重防止重复执行；
 * - 未收到 ACK 前按固定间隔重发，最多 MAX_ATTEMPTS 次，仍失败则合成一条
 *   ackOk=false 的 GUESS_ACK 交给上层，保证界面状态机不会卡死。
 *
 * 游戏规则不在这里——本类只管“把报文送到/收回来”。
 */
public class UdpClientTransport implements ClientTransport {

    private static final long ACK_TIMEOUT_MS = 1200;
    private static final int MAX_ATTEMPTS = 6;
    public static final long DEFAULT_HEARTBEAT_MS = 15000;

    private final SocketAddress serverAddress;
    private final DatagramSocket socket;
    private final ScheduledExecutorService scheduler;
    private final AtomicInteger seqGenerator = new AtomicInteger(0);
    private final ConcurrentMap<Integer, Integer> pendingAttempts = new ConcurrentHashMap<>();
    private final ConcurrentMap<Integer, Integer> pendingNumbers = new ConcurrentHashMap<>();
    private final ConcurrentMap<Integer, ScheduledFuture<?>> pendingTimers = new ConcurrentHashMap<>();
    private final long heartbeatMs;
    private volatile Handler handler;
    private volatile String myName;
    private volatile boolean closed;
    private Thread receiveThread;

    public UdpClientTransport(String host, int port) throws SocketException, java.net.UnknownHostException {
        this(host, port, DEFAULT_HEARTBEAT_MS);
    }

    public UdpClientTransport(String host, int port, long heartbeatMs) throws SocketException, java.net.UnknownHostException {
        InetAddress addr = InetAddress.getByName(host);
        this.serverAddress = new InetSocketAddress(addr, port);
        this.socket = new DatagramSocket();
        this.socket.setSoTimeout(1000); // 让接收线程能周期性检查 closed 标志
        this.heartbeatMs = heartbeatMs;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "bomb-client-scheduler");
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public void setHandler(Handler h) {
        this.handler = h;
    }

    @Override
    public void setMyName(String name) {
        this.myName = name;
    }

    public int getLocalPort() {
        return socket.getLocalPort();
    }

    @Override
    public void start() {
        receiveThread = new Thread(this::receiveLoop, "bomb-client-receiver");
        receiveThread.setDaemon(true);
        receiveThread.start();
        if (heartbeatMs > 0) {
            scheduler.scheduleAtFixedRate(this::sendHeartbeat, heartbeatMs, heartbeatMs, TimeUnit.MILLISECONDS);
        }
    }

    private void receiveLoop() {
        byte[] buf = new byte[TransportLimits.MAX_DATAGRAM_BYTES];
        while (!closed) {
            try {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                socket.receive(p);
                Object obj = Translate.fromBytes(Arrays.copyOf(p.getData(), p.getLength()));
                if (obj instanceof GameMessage) {
                    GameMessage msg = (GameMessage) obj;
                    if (msg.getCommand() == GameMessage.Command.GUESS_ACK) {
                        clearPending(msg.getSeq());
                    }
                    Handler h = handler;
                    if (h != null) {
                        h.onMessage(msg);
                    }
                }
            } catch (SocketTimeoutException e) {
                // 周期性唤醒检查 closed，无数据时继续等待
            } catch (IOException e) {
                if (!closed) {
                    System.err.println("客户端接收异常: " + e.getMessage());
                }
                break;
            } catch (Exception e) {
                // 丢弃无法解析的报文（UDP 无连接，可能收到杂散数据报）
            }
        }
    }

    @Override
    public int nextSeq() {
        return seqGenerator.incrementAndGet();
    }

    @Override
    public void send(GameMessage msg) {
        try {
            byte[] data = Translate.toBytes(msg);
            if (!TransportLimits.fitsInDatagram(data.length)) {
                System.err.println("报文过大（" + data.length + " 字节），已丢弃");
                return;
            }
            socket.send(new DatagramPacket(data, data.length, serverAddress));
        } catch (IOException e) {
            if (!closed) {
                System.err.println("发送失败: " + e.getMessage());
            }
        }
    }

    /** 发送猜测并启动确认重发：注册 seq -> 重发任务，未收到 ACK 前按超时重发 */
    @Override
    public void sendGuess(int number, int seq) {
        pendingNumbers.put(seq, number);
        pendingAttempts.put(seq, 1);
        // 先登记重发任务、再发包：反过来的话，ACK 可能在 put 之前就到达，
        // clearPending 取消不到这个任务，定时器会一直空转到 close()。
        ScheduledFuture<?> future = scheduler.scheduleWithFixedDelay(
                () -> retryIfLost(seq), ACK_TIMEOUT_MS, ACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        pendingTimers.put(seq, future);
        doSendGuess(number, seq);
    }

    private void doSendGuess(int number, int seq) {
        GameMessage msg = new GameMessage(GameMessage.Command.GUESS, myName, "guess " + number);
        msg.setNumber(number);
        msg.setSeq(seq);
        send(msg);
    }

    private void retryIfLost(int seq) {
        if (closed) {
            return;
        }
        Integer attempts = pendingAttempts.get(seq);
        if (attempts == null) {
            // 已确认或已放弃：顺手摘掉自己的定时任务，避免空转
            ScheduledFuture<?> f = pendingTimers.remove(seq);
            if (f != null) {
                f.cancel(false);
            }
            return;
        }
        if (attempts >= MAX_ATTEMPTS) {
            clearPending(seq);
            Handler h = handler;
            if (h != null) {
                GameMessage timeout = new GameMessage(GameMessage.Command.GUESS_ACK, "server",
                        "发送失败：服务器长时间未确认（请检查服务器是否仍在运行）");
                timeout.setSeq(seq);
                timeout.setAckOk(false);
                h.onMessage(timeout);
            }
            return;
        }
        pendingAttempts.put(seq, attempts + 1);
        Integer number = pendingNumbers.get(seq);
        if (number != null) {
            doSendGuess(number, seq);
        }
    }

    private void clearPending(int seq) {
        pendingAttempts.remove(seq);
        pendingNumbers.remove(seq);
        ScheduledFuture<?> f = pendingTimers.remove(seq);
        if (f != null) {
            f.cancel(false);
        }
    }

    private void sendHeartbeat() {
        if (closed || myName == null) {
            return;
        }
        send(new GameMessage(GameMessage.Command.HEARTBEAT, myName, ""));
    }

    @Override
    public void close() {
        closed = true;
        for (ScheduledFuture<?> f : pendingTimers.values()) {
            f.cancel(false);
        }
        pendingTimers.clear();
        scheduler.shutdownNow();
        socket.close();
        if (receiveThread != null) {
            receiveThread.interrupt();
        }
    }
}
