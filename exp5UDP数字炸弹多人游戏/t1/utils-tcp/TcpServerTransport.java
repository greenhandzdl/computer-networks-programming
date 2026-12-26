package utils.tcp;

import utils.Endpoint;
import utils.GameMessage;
import utils.ServerTransport;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * TCP 版服务器传输层：一条长连接对应一个 Endpoint，报文按 4 字节长度前缀分帧。
 *
 * 与 UDP 实现的差别：
 * - TCP 是有序可靠字节流，没有“报文”边界，因此必须自己定界：每帧 = [4 字节大端长度][对象字节]；
 * - 不能用 ObjectInputStream 直接包 Socket：序列化流自己带 4 字节头，
 *   若外层再套长度前缀，两个流头会互相干扰导致读错位，所以每帧单独反序列化；
 * - 不需要应用层 ACK/重发/去重（那些是 UDP 的补丁），收到即已确认。
 *
 * 线程模型：start() 所在线程阻塞在 accept()；每个连接一个读线程负责收帧并回调 listener；
 * 所有写操作按连接加锁，避免多线程同时写同一个流导致帧交叉。
 */
public class TcpServerTransport implements ServerTransport {

    /** 单帧上限：防止对端谎报长度导致一次性分配过大内存 */
    private static final int MAX_FRAME_BYTES = 8 * 1024 * 1024;

    private final int requestedPort;
    private final Map<String, TcpEndpoint> connections = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger connSeq = new AtomicInteger(0);
    private volatile Listener listener;
    private volatile ServerSocket serverSocket;
    private volatile int boundPort;

    public TcpServerTransport(int port) {
        this.requestedPort = port;
    }

    @Override
    public void setListener(Listener listener) { this.listener = listener; }

    // ==================== 生命周期 ====================

    /** 绑定端口并阻塞在 accept 循环，直到 stop()。绑定失败抛 IllegalStateException（上层据此报错）。 */
    @Override
    public void start() throws Exception {
        try {
            serverSocket = new ServerSocket();
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new InetSocketAddress(requestedPort));
        } catch (IOException e) {
            log("ERROR", "端口 " + requestedPort + " 绑定失败: " + e.getMessage());
            throw new IllegalStateException("端口绑定失败: " + requestedPort, e);
        }
        boundPort = serverSocket.getLocalPort();
        running.set(true);
        log("INFO", "TCP 数字炸弹服务器已启动，监听端口 " + boundPort);

        try {
            while (running.get()) {
                Socket socket;
                try {
                    socket = serverSocket.accept();
                } catch (IOException e) {
                    // stop() 关闭 ServerSocket 会让 accept 抛异常，这是正常退出路径
                    if (running.get()) log("ERROR", "accept 异常: " + e.getMessage());
                    break;
                }
                attach(socket);
            }
        } finally {
            stop();
        }
    }

    /** 幂等停止：关闭 ServerSocket 让 accept 退出，并关闭所有连接（读线程随之结束） */
    @Override
    public synchronized void stop() {
        if (!running.getAndSet(false)) return;
        ServerSocket ss = serverSocket;
        if (ss != null && !ss.isClosed()) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
        }
        for (TcpEndpoint ep : connections.values()) ep.close();
        connections.clear();
        log("INFO", "TCP 服务器已停止");
    }

    @Override
    public boolean isRunning() { return running.get(); }

    @Override
    public int getBoundPort() { return boundPort; }

    // ==================== 收发 ====================

    /** 单播：只写给指定对端；对端已断开时静默丢弃（读线程会负责清理连接表） */
    @Override
    public void send(GameMessage msg, Endpoint to) {
        if (!(to instanceof TcpEndpoint)) return;
        TcpEndpoint ep = (TcpEndpoint) to;
        if (!ep.isAlive()) return;
        if (!ep.write(msg)) {
            log("WARN", "发送失败，关闭连接: " + ep.id());
            ep.close();
        }
    }

    /** 广播：先快照连接列表，避免迭代期间被读线程并发移除 */
    @Override
    public void broadcast(GameMessage msg) {
        for (TcpEndpoint ep : snapshot()) {
            send(msg, ep);
        }
    }

    /** 当前所有存活连接（供上层遍历对端，例如停止前通知所有客户端） */
    public List<Endpoint> endpoints() { return new ArrayList<Endpoint>(snapshot()); }

    private List<TcpEndpoint> snapshot() { return new ArrayList<>(connections.values()); }

    // ==================== 连接管理 ====================

    /** 接受一条新连接：建 Endpoint、登记、起读线程 */
    private void attach(Socket socket) {
        TcpEndpoint ep = new TcpEndpoint(socket);
        connections.put(ep.id(), ep);
        log("INFO", "客户端连接: " + ep.id() + "（当前 " + connections.size() + " 个连接）");
        Thread t = new Thread(() -> readLoop(ep), "tcp-server-reader-" + ep.connIndex);
        t.setDaemon(true);
        ep.reader = t;
        t.start();
    }

    /** 单个连接的读循环：读满一帧 -> 反序列化 -> 回调；连接断开只结束本线程 */
    private void readLoop(TcpEndpoint ep) {
        try {
            while (running.get() && ep.isAlive()) {
                GameMessage msg = (GameMessage) ep.readFrame();
                Listener l = listener;
                if (l != null) l.onPacket(msg, ep);
            }
        } catch (EOFException e) {
            // 对端正常关闭，无需报错
        } catch (IOException e) {
            if (running.get() && ep.isAlive()) log("WARN", "连接读取异常 " + ep.id() + ": " + e.getMessage());
        } catch (ClassNotFoundException e) {
            log("ERROR", "报文反序列化失败（类不匹配）: " + ep.id());
        } catch (Exception e) {
            log("ERROR", "连接处理异常 " + ep.id() + ": " + e.getMessage());
        } finally {
            // 只移除自己这条连接，其它连接不受影响
            ep.close();
            connections.remove(ep.id());
            log("INFO", "客户端断开: " + ep.id() + "（剩余 " + connections.size() + " 个连接）");
        }
    }

    /** 一条 TCP 连接的对端实现：持有 socket 与读写流，断开后 isAlive() 变 false */
    private final class TcpEndpoint implements Endpoint {
        final int connIndex = connSeq.incrementAndGet();
        private final Socket socket;
        private final String remote;
        private final String id;
        private final Object writeLock = new Object(); // 多线程并发写同一个流会串帧
        private final DataInputStream in;
        private final DataOutputStream out;
        private final AtomicBoolean alive = new AtomicBoolean(true);
        volatile Thread reader;

        TcpEndpoint(Socket socket) {
            this.socket = socket;
            this.remote = socket.getRemoteSocketAddress().toString().replaceFirst("^/", "");
            this.id = "tcp:" + remote;
            try {
                socket.setTcpNoDelay(true);
                this.in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                this.out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            } catch (IOException e) {
                throw new IllegalStateException("初始化连接流失败: " + id, e);
            }
        }

        @Override
        public String id() { return id; }

        @Override
        public boolean isAlive() { return alive.get() && !socket.isClosed(); }

        /** 读一帧：4 字节大端长度 + 负载，负载单独反序列化（不能直接包 socket） */
        Object readFrame() throws IOException, ClassNotFoundException {
            int len = in.readInt();
            if (len <= 0 || len > MAX_FRAME_BYTES) {
                throw new IOException("非法帧长度: " + len);
            }
            byte[] payload = new byte[len];
            in.readFully(payload);
            try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(payload))) {
                return ois.readObject();
            }
        }

        /** 写一帧；失败返回 false（由调用方决定是否关闭连接） */
        boolean write(GameMessage msg) {
            byte[] payload;
            try {
                payload = toBytes(msg);
            } catch (IOException e) {
                log("ERROR", "报文序列化失败: " + e.getMessage());
                return false;
            }
            synchronized (writeLock) {
                try {
                    out.writeInt(payload.length);
                    out.write(payload);
                    out.flush();
                    return true;
                } catch (IOException e) {
                    return false;
                }
            }
        }

        /** 关闭连接并中断读线程；幂等 */
        synchronized void close() {
            if (!alive.getAndSet(false)) return;
            try {
                socket.close(); // 关闭会让阻塞的 readInt 抛异常，读线程随即退出
            } catch (IOException ignored) {
            }
            Thread t = reader;
            if (t != null) t.interrupt();
        }

        @Override
        public String toString() { return id; }
    }

    // ==================== 工具 ====================

    /** 序列化为字节数组（与 utils.Translate 同做法，但每帧独立流头，避免跨帧污染） */
    private static byte[] toBytes(Object obj) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(bos)) {
            oos.writeObject(obj);
        }
        return bos.toByteArray();
    }

    private void log(String level, String text) {
        Listener l = listener;
        if (l != null) {
            l.onLog(level, text);
        } else {
            System.out.println("[" + level + "] " + timeString() + " " + text);
        }
    }

    private static String timeString() {
        return new SimpleDateFormat("HH:mm:ss").format(new Date());
    }
}
