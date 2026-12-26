package utils.tcp;

import utils.ClientTransport;
import utils.GameMessage;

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
import java.net.Socket;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * TCP 版客户端传输层：一条到服务器的长连接，报文按 4 字节大端长度前缀分帧。
 *
 * 与 UDP 实现的差别：
 * - TCP 保证可靠与有序，因此不做 ACK 重发与去重，发送一次即可；
 * - 但上层状态机依赖“每个 seq 必有一条 GUESS_ACK”，连接已断时这里合成一条
 *   ackOk=false 的 ACK 交回 Handler，避免界面一直等确认；
 * - 构造时不连（上层要先 setHandler/setMyName 再 start()），连接失败只记日志不抛，
 *   这样界面线程不会因为服务器未启动而卡住。
 *
 * 线程模型：start() 建连并起一个接收线程回调 Handler（在接收线程调用，界面层自行切 EDT）。
 */
public class TcpClientTransport implements ClientTransport {

    /** 单帧上限：与服务器端保持一致 */
    private static final int MAX_FRAME_BYTES = 8 * 1024 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 5000;

    private final String host;
    private final int port;
    private final AtomicInteger seqGenerator = new AtomicInteger(0);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Object writeLock = new Object(); // 多线程并发写同一个流会串帧
    private volatile Handler handler;
    private volatile String myName;
    private volatile Socket socket;
    private volatile DataInputStream in;
    private volatile DataOutputStream out;
    private volatile Thread readThread;

    public TcpClientTransport(String host, int port) {
        this.host = host;
        this.port = port;
    }

    @Override
    public void setHandler(Handler handler) { this.handler = handler; }

    @Override
    public void setMyName(String name) { this.myName = name; }

    // ==================== 生命周期 ====================

    /** 建立连接并启动接收线程；连接失败只记日志，由 sendGuess 合成失败 ACK 兜底 */
    @Override
    public void start() {
        if (closed.get()) return;
        try {
            Socket s = new Socket();
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
            socket = s;
            System.out.println("TCP 已连接 " + host + ":" + port);
        } catch (IOException e) {
            System.err.println("TCP 连接失败 " + host + ":" + port + " - " + e.getMessage());
            close(); // 没连上就没什么可读，直接置为已关闭
            return;
        }
        readThread = new Thread(this::readLoop, "tcp-client-receiver");
        readThread.setDaemon(true);
        readThread.start();
    }

    /** 接收循环：读满一帧 -> 反序列化 -> 回调 Handler */
    private void readLoop() {
        while (!closed.get()) {
            try {
                GameMessage msg = (GameMessage) readFrame();
                Handler h = handler;
                if (h != null) h.onMessage(msg);
            } catch (EOFException e) {
                break; // 服务器正常关闭
            } catch (IOException e) {
                if (!closed.get()) System.err.println("客户端接收异常: " + e.getMessage());
                break;
            } catch (ClassNotFoundException e) {
                System.err.println("报文反序列化失败（类不匹配），已丢弃");
            } catch (Exception e) {
                // 丢弃无法解析的帧，不中断整条连接
            }
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        Socket s = socket;
        if (s != null && !s.isClosed()) {
            try {
                s.close(); // 关闭会让阻塞的 readInt 抛异常，接收线程随之退出
            } catch (IOException ignored) {
            }
        }
        Thread t = readThread;
        if (t != null) t.interrupt();
    }

    public boolean isConnected() {
        Socket s = socket;
        return !closed.get() && s != null && s.isConnected() && !s.isClosed();
    }

    // ==================== 收发 ====================

    /** 分配一个递增的猜测序号 */
    @Override
    public int nextSeq() { return seqGenerator.incrementAndGet(); }

    /** 同步发送一帧；连接已断时静默忽略（只记一次日志），不把异常抛给调用者 */
    @Override
    public void send(GameMessage msg) {
        if (!write(msg)) {
            System.err.println("发送失败（连接已断开），报文已忽略: " + msg.getCommand());
        }
    }

    /**
     * 发送一次猜测。TCP 可靠，只发一次；但上层状态机等的是 GUESS_ACK，
     * 所以连接已断时合成一条 ackOk=false 的 ACK，保证每个 seq 都有回调。
     */
    @Override
    public void sendGuess(int number, int seq) {
        GameMessage msg = new GameMessage(GameMessage.Command.GUESS, myName, "guess " + number);
        msg.setNumber(number);
        msg.setSeq(seq);
        if (!write(msg)) {
            System.err.println("发送猜测失败（连接已断开）: seq=" + seq);
            Handler h = handler;
            if (h != null) h.onMessage(disconnectedAck(seq, number));
        }
    }

    /** 连接断开时的兜底 ACK：让界面状态机从“等待确认”中退出 */
    private GameMessage disconnectedAck(int seq, int number) {
        GameMessage ack = new GameMessage(GameMessage.Command.GUESS_ACK, "server", "连接已断开");
        ack.setSeq(seq);
        ack.setNumber(number);
        ack.setAckOk(false);
        return ack;
    }

    /** 写出并 flush；成功返回 true */
    private boolean write(GameMessage msg) {
        if (!isConnected()) return false;
        byte[] payload;
        try {
            payload = toBytes(msg);
        } catch (IOException e) {
            System.err.println("报文序列化失败: " + e.getMessage());
            return false;
        }
        synchronized (writeLock) {
            DataOutputStream o = out;
            if (o == null) return false;
            try {
                o.writeInt(payload.length);
                o.write(payload);
                o.flush();
                return true;
            } catch (IOException e) {
                close(); // 写失败说明连接已坏，标记关闭并唤醒接收线程
                return false;
            }
        }
    }

    /** 读一帧：4 字节大端长度 + 负载，负载单独反序列化（不能直接包 socket） */
    private Object readFrame() throws IOException, ClassNotFoundException {
        DataInputStream i = in;
        if (i == null) throw new EOFException("连接未建立");
        int len = i.readInt();
        if (len <= 0 || len > MAX_FRAME_BYTES) {
            throw new IOException("非法帧长度: " + len);
        }
        byte[] payload = new byte[len];
        i.readFully(payload);
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(payload))) {
            return ois.readObject();
        }
    }

    // ==================== 工具 ====================

    /** 序列化为字节数组（每帧独立流头，避免跨帧污染） */
    private static byte[] toBytes(Object obj) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(bos)) {
            oos.writeObject(obj);
        }
        return bos.toByteArray();
    }
}
