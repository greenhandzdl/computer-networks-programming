package utils.udp;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import utils.net.Endpoint;
import utils.net.ServerTransport;
import utils.net.Translate;
import utils.net.TransportLimits;
import utils.protocol.GameMessage;
import utils.room.GameRoom;

/**
 * UDP 服务器传输层：单个 DatagramSocket 收包，交给工作线程池处理。
 *
 * 只负责收发与对端管理，不含任何游戏规则（规则在 utils.room.GameRoom）。
 * UDP 无连接，因此 Endpoint 恒为“可用”，掉线只能靠上层的心跳超时判定。
 */
public class UdpServerTransport implements ServerTransport {

    private static final int WORKER_THREADS = 8;
    /** 超过该时长没有任何报文的对端视为失联，广播时不再投递（避免向已关闭的端口狂发） */
    private static final long STALE_MS = 60000;

    private final int requestedPort;
    private final ExecutorService workers = Executors.newFixedThreadPool(WORKER_THREADS, r -> {
        Thread t = new Thread(r, "bomb-worker");
        t.setDaemon(true);
        return t;
    });
    /** 见过的对端 → 最近收包时间 */
    private final Map<Endpoint, Long> peers = new ConcurrentHashMap<>();

    private DatagramSocket socket;
    private volatile boolean running;
    private volatile boolean stopped;
    private volatile int boundPort;
    private volatile Listener listener;

    public UdpServerTransport(int port) {
        this.requestedPort = port;
    }

    @Override
    public void setListener(Listener listener) {
        this.listener = listener;
    }

    @Override
    public void start() {
        try {
            socket = new DatagramSocket(requestedPort);
        } catch (SocketException e) {
            log("ERROR", "端口 " + requestedPort + " 绑定失败: " + e.getMessage());
            throw new IllegalStateException("端口绑定失败: " + requestedPort, e);
        }
        boundPort = socket.getLocalPort();
        running = true;
        log("INFO", "UDP 传输层已启动，监听端口 " + boundPort);

        try {
            byte[] buf = new byte[TransportLimits.MAX_DATAGRAM_BYTES];
            while (running) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                socket.receive(p);
                final byte[] data = Arrays.copyOf(p.getData(), p.getLength());
                final Endpoint from = new UdpEndpoint(p.getSocketAddress());
                peers.put(from, System.currentTimeMillis());
                workers.submit(() -> deliver(data, from)); // 多线程处理，接收线程不阻塞在业务上
            }
        } catch (IOException e) {
            if (running) {
                log("ERROR", "接收循环异常: " + e.getMessage());
            }
        } finally {
            stop();
        }
    }

    private void deliver(byte[] data, Endpoint from) {
        Listener l = listener;
        if (l == null) {
            return;
        }
        try {
            Object obj = Translate.fromBytes(data);
            if (obj instanceof GameMessage) {
                l.onPacket((GameMessage) obj, from);
            }
        } catch (Exception e) {
            log("ERROR", "报文解析失败: " + e.getMessage());
        }
    }

    @Override
    public synchronized void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        running = false;
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
        workers.shutdownNow();
        log("INFO", "UDP 传输层已停止");
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getBoundPort() {
        return boundPort;
    }

    @Override
    public void send(GameMessage msg, Endpoint to) {
        if (!(to instanceof UdpEndpoint) || socket == null) {
            return;
        }
        SocketAddress addr = ((UdpEndpoint) to).address;
        try {
            byte[] data = Translate.toBytes(msg);
            if (!TransportLimits.fitsInDatagram(data.length)) {
                log("ERROR", "报文过大（" + data.length + " 字节），已丢弃");
                return;
            }
            socket.send(new DatagramPacket(data, data.length, addr));
        } catch (IOException e) {
            log("ERROR", "发送消息失败: " + e.getMessage());
        }
    }

    @Override
    public void broadcast(GameMessage msg) {
        long now = System.currentTimeMillis();
        peers.entrySet().removeIf(e -> now - e.getValue() > STALE_MS);
        List<Endpoint> targets = new ArrayList<>(peers.keySet());
        for (Endpoint ep : targets) {
            send(msg, ep);
        }
    }

    private void log(String level, String text) {
        Listener l = listener;
        if (l != null) {
            l.onLog(level, text);
        } else {
            System.out.println("[" + level + "] " + text);
        }
    }

    /** UDP 对端：包装一个 SocketAddress。无连接，因此永远“可用”。 */
    private static final class UdpEndpoint implements Endpoint {
        final SocketAddress address;
        final String id;

        UdpEndpoint(SocketAddress address) {
            this.address = address;
            this.id = "udp:" + address;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public boolean isAlive() {
            return true;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof UdpEndpoint && ((UdpEndpoint) o).id.equals(id);
        }

        @Override
        public int hashCode() {
            return id.hashCode();
        }

        @Override
        public String toString() {
            return id;
        }
    }
}
