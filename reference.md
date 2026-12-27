# 0. 通用 import 速查

```java
// 网络
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

// 并发
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

// Swing
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import javax.swing.event.*;
import java.awt.*;
import java.awt.event.*;
import java.util.List;   // ⚠ 与 java.awt.List 冲突，别同时 import java.awt.*  和 java.util.*
```

---

# 1. Java UDP（DatagramSocket / DatagramPacket）

## 1.1 核心概念

| 要点 | 说明 |
|---|---|
| 无连接 | 没有 `accept()`/`connect()` 的握手，双方都是 `DatagramSocket`，只是"谁先 send"的区别 |
| 报文边界保留 | 一次 `send` = 一次 `receive`，**不存在 TCP 的粘包问题** |
| 不可靠 | 可能丢包、乱序、重复；需要自己做超时重传/序号 |
| 最大载荷 | 理论 65507 字节 = 65535 − 20(IP头) − 8(UDP头)，实际建议 ≤ 1472（避免 IP 分片） |
| 阻塞点 | `receive()` 阻塞直到收到一个包；用 `setSoTimeout()` 设超时 |
| 端口 | `new DatagramSocket()` 随机端口（客户端）；`new DatagramSocket(9999)` 绑定端口（服务端） |

## 1.2 发送端

```java
public class UdpSender {
    public static void main(String[] args) throws Exception {
        try (DatagramSocket socket = new DatagramSocket()) {       // 随机本地端口
            socket.setSoTimeout(3000);                             // 只影响 receive
            byte[] data = "HELLO UDP".getBytes(StandardCharsets.UTF_8);
            InetAddress ip = InetAddress.getByName("127.0.0.1");

            DatagramPacket packet = new DatagramPacket(data, data.length, ip, 9999);
            socket.send(packet);                                   // 发出去就不管了

            // 等对方回一个 ACK（可选）
            byte[] buf = new byte[1024];
            DatagramPacket ack = new DatagramPacket(buf, buf.length);
            try {
                socket.receive(ack);
                System.out.println("ACK: " + new String(ack.getData(), 0, ack.getLength(), StandardCharsets.UTF_8));
            } catch (SocketTimeoutException e) {
                System.out.println("超时，可在此重传");
            }
        }
    }
}
```

## 1.3 接收端（循环服务器）

```java
public class UdpReceiver {
    public static void main(String[] args) throws Exception {
        try (DatagramSocket socket = new DatagramSocket(9999)) {
            byte[] buf = new byte[65535];
            DatagramPacket packet = new DatagramPacket(buf, buf.length);

            while (true) {
                packet.setLength(buf.length);   // ⚠ 关键！每次 receive 前必须重置长度
                socket.receive(packet);         // 阻塞

                String msg = new String(packet.getData(), packet.getOffset(),
                                        packet.getLength(), StandardCharsets.UTF_8);
                InetAddress from = packet.getAddress();
                int port = packet.getPort();
                System.out.printf("[%s:%d] %s%n", from.getHostAddress(), port, msg);

                // 回包：直接复用 packet 里的来源地址
                byte[] reply = ("ACK:" + msg).getBytes(StandardCharsets.UTF_8);
                socket.send(new DatagramPacket(reply, reply.length, from, port));
            }
        }
    }
}
```

> **考点陷阱**：`packet.getData()` 返回的是**整个缓冲区**，必须用 `getLength()` 截取有效长度，否则会带上一轮的脏数据。

## 1.4 广播 / 组播

```java
// ---- 广播 ----
DatagramSocket bs = new DatagramSocket();
bs.setBroadcast(true);                                       // 必须开
byte[] d = "DISCOVER".getBytes(StandardCharsets.UTF_8);
bs.send(new DatagramPacket(d, d.length,
        InetAddress.getByName("255.255.255.255"), 9999));    // 或子网广播 192.168.1.255

// ---- 组播（MulticastSocket 是 DatagramSocket 的子类）----
try (MulticastSocket ms = new MulticastSocket(8888)) {
    InetAddress group = InetAddress.getByName("230.0.0.1");  // 224.0.0.0 ~ 239.255.255.255
    NetworkInterface ni = NetworkInterface.getByName("eth0"); // Windows 上如 "wlan0"/用 getByInetAddress
    SocketAddress ga = new InetSocketAddress(group, 8888);
    ms.joinGroup(ga, ni);                                    // 新 API（旧的 joinGroup(InetAddress) 已过时）
    ms.setTimeToLive(1);                                     // 跳数限制

    byte[] buf = new byte[1024];
    DatagramPacket p = new DatagramPacket(buf, buf.length);
    ms.receive(p);

    ms.leaveGroup(ga, ni);
}
```

## 1.5 UDP 常用 API 表

| 类 / 方法 | 说明 |
|---|---|
| `new DatagramSocket()` | 绑定随机可用端口 |
| `new DatagramSocket(int port)` | 绑定指定端口，占用抛 `BindException` |
| `new DatagramSocket(int port, InetAddress laddr)` | 绑定指定网卡 |
| `send(DatagramPacket p)` | 发送数据报 |
| `receive(DatagramPacket p)` | 阻塞接收，填充 p |
| `setSoTimeout(int ms)` | receive 超时，抛 `SocketTimeoutException`（0=永久） |
| `setBroadcast(boolean)` | 允许广播 |
| `close()` / `isClosed()` | 关闭；关闭阻塞中的 socket 会抛 `SocketException` |
| `getLocalPort()` / `getLocalAddress()` | 本地端点 |
| `setReuseAddress(boolean)` | 端口复用 |
| `new DatagramPacket(byte[] buf, int len, InetAddress addr, int port)` | **发送**用构造器 |
| `new DatagramPacket(byte[] buf, int len)` | **接收**用构造器 |
| `getData()/getOffset()/getLength()` | 数据、偏移、有效长度 |
| `getAddress()/getPort()/getSocketAddress()` | 对端地址（接收后有效） |
| `setData/setLength/setSocketAddress` | 复用 packet |
| `InetAddress.getByName(host)` | 域名解析，抛 `UnknownHostException` |
| `InetAddress.getLocalHost()` | 本机地址 |

---

# 2. Java TCP（ServerSocket / Socket）

## 2.1 核心概念

| 要点 | 说明 |
|---|---|
| 面向连接 | 服务端 `listen+accept`，客户端 `connect`（三次握手） |
| 字节流 | **无消息边界** → 必须自定义协议：定长 / 分隔符(`\n`) / 长度前缀 |
| 全双工 | 输入输出流可同时使用；读线程 + 写线程互不干扰 |
| `accept()` | 阻塞，返回**新的 Socket**（代表这条连接），原 `ServerSocket` 继续监听 |
| EOF 判定 | `read()` 返回 `-1`；`readLine()` 返回 `null`；再写会 `SocketException: Broken pipe` |
| 半关闭 | `shutdownOutput()` 发 FIN 告诉对方"我写完了"，仍可继续读 |

## 2.2 服务端（多线程 / 线程池版）

```java
public class TcpServer {
    private static final int PORT = 8888;

    public static void main(String[] args) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try (ServerSocket server = new ServerSocket(PORT)) {
            server.setReuseAddress(true);
            System.out.println("Listening on " + PORT);
            while (true) {
                Socket client = server.accept();          // 阻塞
                pool.execute(() -> handle(client));       // 主线程立刻回去 accept
            }
        } finally {
            pool.shutdown();
        }
    }

    private static void handle(Socket socket) {
        // try-with-resources：关 socket 会连带关流
        try (Socket s = socket;
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(
                     new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true)) {

            s.setSoTimeout(60_000);                        // 读超时，防僵尸连接
            s.setTcpNoDelay(true);                         // 关 Nagle，小包低延迟
            System.out.println("客户端接入 " + s.getRemoteSocketAddress());

            String line;
            while ((line = in.readLine()) != null) {       // null = 对端关闭
                if ("bye".equalsIgnoreCase(line)) break;
                out.println("ECHO:" + line);               // println 才触发 autoFlush
            }
        } catch (SocketTimeoutException e) {
            System.out.println("读超时断开");
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}
```

## 2.3 客户端

```java
public class TcpClient {
    public static void main(String[] args) throws Exception {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", 8888), 3000); // 连接超时 3s
            socket.setSoTimeout(5000);                                      // 读超时 5s

            try (PrintWriter out = new PrintWriter(
                         new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
                 BufferedReader in = new BufferedReader(
                         new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedReader console = new BufferedReader(new InputStreamReader(System.in))) {

                String line;
                while ((line = console.readLine()) != null) {
                    out.println(line);
                    String resp = in.readLine();
                    if (resp == null) { System.out.println("服务器已关闭"); break; }
                    System.out.println(resp);
                }
                socket.shutdownOutput();   // 发 FIN，告诉服务器请求结束
            }
        }
    }
}
```

> 简写：`new Socket("127.0.0.1", 8888)` 一步连接（无连接超时控制）。

## 2.4 三种"分帧"协议写法（**必考**）

```java
// ---------- A. 行分隔（文本协议，最简单）----------
PrintWriter out = new PrintWriter(socket.getOutputStream(), true);
BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), UTF_8));
out.println("LOGIN alice");        // 以 \n 结尾
String line = in.readLine();

// ---------- B. 长度前缀（二进制协议，推荐）----------
DataOutputStream dos = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
DataInputStream  dis = new DataInputStream (new BufferedInputStream (socket.getInputStream()));

byte[] body = "hello".getBytes(StandardCharsets.UTF_8);
dos.writeInt(body.length);         // 4 字节大端长度
dos.write(body);
dos.flush();                       // ⚠ Buffered 必须 flush

int len = dis.readInt();
byte[] buf = new byte[len];
dis.readFully(buf);                // ⚠ 一定用 readFully，不能用 read（可能读不满）
String msg = new String(buf, StandardCharsets.UTF_8);

// ---------- C. 定长 ----------
byte[] fixed = new byte[64];
dis.readFully(fixed);
```

**对象序列化（如果考纲有）**

```java
// 发送端（注意：ObjectOutputStream 要先创建，否则双方会死锁在读取序列化头）
ObjectOutputStream oos = new ObjectOutputStream(socket.getOutputStream());
oos.writeObject(new Message("hi"));  oos.flush();
// 接收端
ObjectInputStream ois = new ObjectInputStream(socket.getInputStream());
Message m = (Message) ois.readObject();
// Message implements Serializable { private static final long serialVersionUID = 1L; }
```

## 2.5 TCP 常用 API 表

| 类 / 方法 | 说明 |
|---|---|
| `new ServerSocket(port)` | 绑定并监听 |
| `new ServerSocket(port, backlog)` | backlog = 已完成连接队列长度 |
| `accept()` | 阻塞取一条连接，返回 `Socket` |
| `close()` | 关闭监听 |
| `setSoTimeout(ms)` | accept 超时 |
| `getInetAddress()/getLocalPort()` | 本地监听信息 |
| `new Socket(host, port)` | 直接连接 |
| `socket.connect(SocketAddress, timeout)` | 带超时的连接 |
| `getInputStream()/getOutputStream()` | 字节流 |
| `setSoTimeout(ms)` | 读超时（抛 `SocketTimeoutException`，socket 仍可用） |
| `setTcpNoDelay(true)` | 禁用 Nagle |
| `setKeepAlive(true)` | TCP keepalive |
| `shutdownInput()/shutdownOutput()` | 半关闭 |
| `getRemoteSocketAddress()` | 对端 `InetSocketAddress` |
| `isConnected()/isClosed()/isInputShutdown()` | 状态；**`isConnected()` 只表示曾经连上过**，不能判断当前是否存活 |
| `DataInputStream.readFully/readInt/readUTF` | 二进制读 |
| `DataOutputStream.writeInt/writeUTF/flush` | 二进制写 |
| `BufferedReader.readLine()` | 读一行，EOF 返回 `null` |
| `PrintWriter.println()` | autoFlush=true 时才自动刷新 |

> **PrintWriter 陷阱**：它**吞掉 IOException**，要靠 `out.checkError()` 判断是否写失败；考试想稳妥可用 `BufferedWriter + write(s + "\n") + flush()`。

---

# 3. 线程池 & 虚拟线程

## 3.1 ExecutorService 基本用法

```java
ExecutorService pool = Executors.newFixedThreadPool(4);

// 1) 无返回值
pool.execute(() -> System.out.println("task run"));

// 2) 有返回值
Future<Integer> f = pool.submit(() -> { Thread.sleep(100); return 42; });   // Callable<Integer>
Integer r = f.get();                                   // 阻塞
Integer r2 = f.get(2, TimeUnit.SECONDS);               // 限时，抛 TimeoutException

// 3) 批量
List<Callable<String>> jobs = List.of(() -> "a", () -> "b");
List<Future<String>> all = pool.invokeAll(jobs);       // 全部完成才返回
String first = pool.invokeAny(jobs);                   // 任一成功即返回，其余取消

// 4) 优雅关闭（标准套路，背下来）
pool.shutdown();                                       // 不再接新任务，已提交的继续跑
try {
    if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
        pool.shutdownNow();                            // 中断正在跑的
        pool.awaitTermination(5, TimeUnit.SECONDS);
    }
} catch (InterruptedException e) {
    pool.shutdownNow();
    Thread.currentThread().interrupt();
}

// Java 19+ ExecutorService 实现 AutoCloseable，可以：
try (ExecutorService p = Executors.newFixedThreadPool(4)) {
    p.submit(() -> "x");
}   // close() 自动 shutdown + 等待终止
```

## 3.2 Executors 工厂对照表

| 工厂方法 | 核心/最大 | 队列 | 适用 & 风险 |
|---|---|---|---|
| `newFixedThreadPool(n)` | n / n | 无界 `LinkedBlockingQueue` | CPU 密集；任务堆积会 OOM |
| `newCachedThreadPool()` | 0 / `MAX_VALUE` | `SynchronousQueue` | 大量短任务；线程数可能爆炸 |
| `newSingleThreadExecutor()` | 1 / 1 | 无界 | 保证顺序执行 |
| `newScheduledThreadPool(n)` | n / MAX | `DelayedWorkQueue` | 定时/周期任务 |
| `newWorkStealingPool()` | ForkJoinPool | 工作窃取 | 分治任务 |
| `newVirtualThreadPerTaskExecutor()` | 每任务一虚拟线程 | — | **IO 密集**（Java 21+） |
| `newSingleThreadScheduledExecutor()` | 1 | 延迟队列 | 单线程定时 |

## 3.3 ThreadPoolExecutor 七参数（**高频简答题**）

```java
ThreadPoolExecutor pool = new ThreadPoolExecutor(
    4,                                   // corePoolSize 核心线程数（常驻）
    8,                                   // maximumPoolSize 最大线程数
    60L, TimeUnit.SECONDS,               // keepAliveTime 非核心线程空闲存活时间
    new ArrayBlockingQueue<>(100),       // workQueue 任务队列（有界！）
    Executors.defaultThreadFactory(),    // threadFactory 可自定义线程名/优先级/守护
    new ThreadPoolExecutor.CallerRunsPolicy()  // handler 拒绝策略
);
pool.allowCoreThreadTimeOut(true);       // 让核心线程也能超时回收
```

**提交任务的流程**：
`当前线程数 < core` → 新建核心线程；
否则 → 入队；队列满 → 新建非核心线程直到 max；
线程满 + 队列满 → **触发拒绝策略**。

| 拒绝策略 | 行为 |
|---|---|
| `AbortPolicy`（默认） | 抛 `RejectedExecutionException` |
| `CallerRunsPolicy` | 由**提交任务的线程**自己执行（天然反压） |
| `DiscardPolicy` | 静默丢弃新任务 |
| `DiscardOldestPolicy` | 丢队首最老任务，再尝试提交 |

**监控**：`getPoolSize()` / `getActiveCount()` / `getQueue().size()` / `getCompletedTaskCount()`

## 3.4 定时任务

```java
ScheduledExecutorService ses = Executors.newScheduledThreadPool(2);
ses.schedule(() -> System.out.println("3秒后一次"), 3, TimeUnit.SECONDS);
// 固定频率：不管任务多久，按周期起点算（任务超时会串行堆积）
ses.scheduleAtFixedRate(task, 0, 1, TimeUnit.SECONDS);
// 固定间隔：上次结束后再等 delay
ses.scheduleWithFixedDelay(task, 0, 1, TimeUnit.SECONDS);
// ⚠ 周期任务里一定要 try/catch，抛异常会导致后续调度被静默取消
```

## 3.5 CompletableFuture（异步链，加分项）

```java
CompletableFuture.supplyAsync(() -> queryDb(), pool)      // 有返回
    .thenApply(s -> s.toUpperCase())                      // 转换
    .thenAccept(System.out::println)                      // 消费
    .exceptionally(ex -> { ex.printStackTrace(); return null; });

CompletableFuture<Void> f1 = CompletableFuture.runAsync(() -> work1(), pool);
CompletableFuture<Void> f2 = CompletableFuture.runAsync(() -> work2(), pool);
CompletableFuture.allOf(f1, f2).join();                   // 等全部
```

## 3.6 虚拟线程（Java 21 正式，JEP 444）

```java
// 方式 1：直接启动
Thread vt = Thread.ofVirtual()
        .name("worker-", 0)              // worker-0, worker-1...
        .start(() -> System.out.println("virtual!"));
vt.join();

// 方式 2：快捷方法
Thread t = Thread.startVirtualThread(() -> doIo());

// 方式 3：先创建不启动
Thread un = Thread.ofVirtual().unstarted(runnable);
un.start();

// 方式 4：★ 推荐 —— 每任务一虚拟线程的执行器
try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
    for (int i = 0; i < 10_000; i++) {
        int id = i;
        executor.submit(() -> {
            Thread.sleep(Duration.ofSeconds(1));   // 阻塞时自动 unmount，不占 OS 线程
            return "done-" + id;
        });
    }
}   // close() 等所有任务结束

// 判断
System.out.println(Thread.currentThread().isVirtual());

// 对照：平台线程
Thread pt = Thread.ofPlatform().name("p-").daemon(false).start(runnable);
```

**虚拟线程 vs 平台线程（简答背诵）**

| 维度 | 平台线程 | 虚拟线程 |
|---|---|---|
| 实现 | 1:1 映射 OS 线程 | JVM 调度的轻量线程，跑在少量载体(carrier)线程上 |
| 数量 | 几千个就吃紧 | 可百万级 |
| 创建成本 | 高（~1MB 栈） | 极低（栈在堆上，可增长） |
| 适用 | CPU 密集 | **IO 密集 / 高并发阻塞** |
| 是否池化 | 是（复用昂贵资源） | **不要池化**，用完即弃，用 `newVirtualThreadPerTaskExecutor` |
| 阻塞代价 | 占用 OS 线程 | `sleep`/socket IO 会自动卸载载体线程 |
| 调度 | 抢占式（OS） | 协作式（ForkJoinPool FIFO） |
| 其他 | — | 始终是 daemon，不能设优先级；不支持 `stop/suspend` |

> **Pinning（钉住）陷阱**：JDK 21 中在 `synchronized` 块内阻塞、或调用 native 方法时，虚拟线程会被钉在载体线程上无法卸载 → 高并发下建议用 `ReentrantLock` 替换 `synchronized`。（JDK 24 的 JEP 491 已基本解决 synchronized 的 pinning。）
> 另外：虚拟线程上慎用 `ThreadLocal` 缓存重对象（数量太多）。

## 3.7 同步工具（可能考）

```java
CountDownLatch latch = new CountDownLatch(3);
// 每个 worker 结束时 latch.countDown();
latch.await();                                 // 主线程等全部完成（一次性）

CyclicBarrier barrier = new CyclicBarrier(3, () -> System.out.println("一轮结束"));
barrier.await();                               // 可重复使用

Semaphore sem = new Semaphore(5);              // 限流
sem.acquire(); try { /*...*/ } finally { sem.release(); }

ConcurrentHashMap<String, Socket> clients = new ConcurrentHashMap<>();  // 聊天室在线表
BlockingQueue<String> queue = new LinkedBlockingQueue<>();              // 生产者消费者
queue.put(x);  String s = queue.take();        // 都阻塞
```

---

# 4. Swing 组件速查（含描述，方便你搜）

## 4.0 三条铁律

1. **所有 Swing 组件的创建/修改必须在 EDT（事件分发线程 Event Dispatch Thread）上**。
2. **耗时操作（网络 IO、sleep、大计算）绝不能放在 EDT**，否则界面冻结 → 用 `SwingWorker`（见第 5 节）。
3. Swing **不是线程安全**的；后台线程要更新 UI，用 `SwingUtilities.invokeLater(...)`。

```java
public static void main(String[] args) {
    SwingUtilities.invokeLater(() -> new MyFrame().setVisible(true));  // 标准入口
}
// 判断当前线程
if (SwingUtilities.isEventDispatchThread()) { ... }
```

## 4.1 顶层容器 & 通用容器

| 组件 | 描述（搜索关键词） | 常用 API |
|---|---|---|
| `JFrame` | 主窗口，带标题栏/边框 | `setTitle`, `setSize(w,h)`, `setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE)`, `setLocationRelativeTo(null)`(居中), `setLayout`, `add`, `pack()`, `setVisible(true)`, `setResizable`, `setJMenuBar`, `getContentPane()`, `dispose()`, `setMinimumSize` |
| `JDialog` | 对话框窗口，可模态 | `new JDialog(ownerFrame, "标题", true)` 第三参 modal；`setVisible` |
| `JPanel` | 通用面板/容器，用于分组和嵌套布局 | `new JPanel(new BorderLayout())`, `add`, `setBorder(BorderFactory.createTitledBorder("分组"))`, `setBackground`, `setPreferredSize(new Dimension(w,h))`, `removeAll()`, `revalidate()`, `repaint()` |
| `JScrollPane` | 滚动面板，给文本域/表格/列表加滚动条 | `new JScrollPane(comp)`, `setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_ALWAYS)`, `setPreferredSize` |
| `JSplitPane` | 分割面板，可拖动分隔条 | `new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right)`, `setDividerLocation(0.3)`, `setResizeWeight(0.7)` |
| `JTabbedPane` | 选项卡/标签页 | `addTab("聊天", panel)`, `setSelectedIndex`, `getSelectedIndex`, `removeTabAt` |
| `JToolBar` | 工具栏 | `add(button)`, `setFloatable(false)` |

**最小窗口骨架**

```java
public class MyFrame extends JFrame {
    public MyFrame() {
        super("标题");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(600, 400);
        setLocationRelativeTo(null);              // 屏幕居中
        setLayout(new BorderLayout(5, 5));        // 水平/垂直间距

        add(buildNorth(), BorderLayout.NORTH);
        add(buildCenter(), BorderLayout.CENTER);
        add(buildSouth(), BorderLayout.SOUTH);
    }
}
```

## 4.2 基础控件

| 组件 | 描述 | 常用 API |
|---|---|---|
| `JLabel` | 静态文本/图标标签 | `setText`, `getText`, `setIcon(new ImageIcon("a.png"))`, `setHorizontalAlignment(SwingConstants.CENTER)`, `setFont`, `setForeground(Color.RED)`, `setToolTipText` |
| `JButton` | 按钮，点击触发 `ActionEvent` | `addActionListener(e -> ...)`, `setText`, `setEnabled(false)`, `setMnemonic(KeyEvent.VK_S)`, `setToolTipText`, `doClick()`, `getActionCommand()` |
| `JTextField` | 单行文本输入框 | `getText()`, `setText("")`, `setEditable`, `setColumns(20)`, **`addActionListener`（按回车触发）**, `selectAll()`, `requestFocusInWindow()`, `getDocument().addDocumentListener(...)` |
| `JPasswordField` | 密码框，显示掩码 | **`getPassword()` 返回 `char[]`**（不要用 getText），`setEchoChar('*')` |
| `JTextArea` | 多行文本域（聊天记录区） | `append(str)`, `setText`, `getText`, `setLineWrap(true)`, `setWrapStyleWord(true)`, `setEditable(false)`, `setRows(10)`, `setCaretPosition(getDocument().getLength())`(滚到底) |
| `JCheckBox` | 复选框，多选 | `isSelected()`, `setSelected(true)`, `addItemListener`, `addActionListener` |
| `JRadioButton` + `ButtonGroup` | 单选按钮，同组互斥 | `ButtonGroup g = new ButtonGroup(); g.add(r1); g.add(r2);` 然后 `r1.isSelected()`；⚠ ButtonGroup 不是组件，不用 add 到面板 |
| `JComboBox<String>` | 下拉列表 | `addItem`, `getSelectedItem()`, `getSelectedIndex()`, `setSelectedIndex`, `setEditable(true)`, `addActionListener`, `removeAllItems()` |
| `JList<String>` + `DefaultListModel` | 列表（在线用户列表） | 见下 |
| `JSpinner` | 数字/日期微调器 | `new JSpinner(new SpinnerNumberModel(8888, 1, 65535, 1))`, `getValue()`, `addChangeListener` |
| `JSlider` | 滑块 | `getValue()`, `addChangeListener(e -> ...)`, `setMajorTickSpacing`, `setPaintTicks(true)`, `setPaintLabels(true)` |
| `JProgressBar` | 进度条 | `setValue(int)`, `setMinimum/Maximum`, `setStringPainted(true)`, `setIndeterminate(true)` |
| `JToggleButton` | 可保持按下状态的按钮 | `isSelected()` |

```java
// ---- JList 动态增删（在线用户列表标准写法）----
DefaultListModel<String> userModel = new DefaultListModel<>();
JList<String> userList = new JList<>(userModel);
userList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
userList.addListSelectionListener(e -> {
    if (!e.getValueIsAdjusting()) {                 // ⚠ 必须判断，否则一次点击触发两次
        System.out.println("选中: " + userList.getSelectedValue());
    }
});
userModel.addElement("alice");
userModel.removeElement("alice");
userModel.clear();
add(new JScrollPane(userList), BorderLayout.EAST);  // ⚠ JList 要放进 JScrollPane 才有表头和滚动

// ---- JComboBox ----
JComboBox<String> combo = new JComboBox<>(new String[]{"TCP", "UDP"});
combo.addActionListener(e -> System.out.println(combo.getSelectedItem()));

// ---- JTextArea 自动滚到底 ----
area.append(msg + "\n");
area.setCaretPosition(area.getDocument().getLength());
```

## 4.3 表格 JTable

```java
String[] cols = {"学号", "姓名", "成绩"};
DefaultTableModel model = new DefaultTableModel(cols, 0) {
    @Override public boolean isCellEditable(int row, int col) { return false; }  // 禁止编辑
};
JTable table = new JTable(model);
table.setRowHeight(24);
table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
table.getColumnModel().getColumn(0).setPreferredWidth(80);

model.addRow(new Object[]{"001", "张三", 95});
model.setValueAt(100, 0, 2);
Object v = model.getValueAt(0, 1);
int row = table.getSelectedRow();                 // 无选中返回 -1
if (row >= 0) model.removeRow(row);
model.setRowCount(0);                             // 清空
add(new JScrollPane(table), BorderLayout.CENTER); // ⚠ 不加 JScrollPane 看不到列头

// 排序器
table.setAutoCreateRowSorter(true);
// 注意：排序后 getSelectedRow() 是视图行号，转模型行号：
int modelRow = table.convertRowIndexToModel(row);
```

## 4.4 菜单

```java
JMenuBar mb = new JMenuBar();
JMenu file = new JMenu("文件(F)");
file.setMnemonic(KeyEvent.VK_F);

JMenuItem open = new JMenuItem("打开");
open.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_O, InputEvent.CTRL_DOWN_MASK));
open.addActionListener(e -> doOpen());

JMenuItem exit = new JMenuItem("退出");
exit.addActionListener(e -> dispose());

file.add(open);
file.addSeparator();
file.add(exit);
mb.add(file);
setJMenuBar(mb);                                  // JFrame 专有方法

// 右键菜单
JPopupMenu popup = new JPopupMenu();
popup.add(new JMenuItem("删除"));
component.setComponentPopupMenu(popup);
```

## 4.5 对话框 JOptionPane / JFileChooser / 颜色选择

```java
// 消息
JOptionPane.showMessageDialog(this, "连接成功", "提示", JOptionPane.INFORMATION_MESSAGE);
// 确认：返回 YES_OPTION / NO_OPTION / CANCEL_OPTION / CLOSED_OPTION
int r = JOptionPane.showConfirmDialog(this, "确定退出？", "确认",
        JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
if (r == JOptionPane.YES_OPTION) { ... }
// 输入：取消返回 null
String name = JOptionPane.showInputDialog(this, "请输入昵称：", "guest");
// 自定义选项
int c = JOptionPane.showOptionDialog(this, "选择协议", "协议",
        JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE,
        null, new Object[]{"TCP", "UDP"}, "TCP");

// 文件选择
JFileChooser fc = new JFileChooser();
fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("文本文件", "txt", "log"));
if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
    File f = fc.getSelectedFile();
}
fc.showSaveDialog(this);

JColorChooser.showDialog(this, "选颜色", Color.BLACK);
```

> **`parentComponent` 传 `this`**（当前窗口）能让对话框居中于父窗口并模态阻塞；传 `null` 则居中屏幕。

## 4.6 布局管理器

| 布局 | 描述 | 用法要点 |
|---|---|---|
| `BorderLayout` | **JFrame 默认**。东南西北中五区 | `add(comp, BorderLayout.NORTH)`；North/South 拉伸宽度、East/West 拉伸高度、CENTER 吃剩余空间；同区放第二个会覆盖第一个 |
| `FlowLayout` | **JPanel 默认**。从左到右流式，一行满了换行 | `new FlowLayout(FlowLayout.LEFT, 5, 5)`；组件保持首选大小 |
| `GridLayout` | 等大小网格 | `new GridLayout(rows, cols, hgap, vgap)`；rows=0 表示任意行 |
| `BoxLayout` | 单行/单列堆叠 | `new BoxLayout(panel, BoxLayout.Y_AXIS)`；配合 `Box.createVerticalGlue()`、`Box.createRigidArea(new Dimension(0,5))` |
| `GridBagLayout` | 最灵活的网格，可跨行列、权重 | `GridBagConstraints gbc`; `gbc.gridx/y`, `gridwidth`, `weightx/y`, `fill=GridBagConstraints.BOTH`, `insets=new Insets(5,5,5,5)` |
| `CardLayout` | 卡片切换（向导页） | `card.show(panel, "page2")`, `card.next(panel)` |
| `null`（绝对定位） | 手动摆坐标 | `panel.setLayout(null); comp.setBounds(x,y,w,h);` 不随窗口缩放，考试画界面最快 |

```java
// GridBag 示例
JPanel p = new JPanel(new GridBagLayout());
GridBagConstraints g = new GridBagConstraints();
g.insets = new Insets(4,4,4,4);
g.fill = GridBagConstraints.HORIZONTAL;
g.gridx = 0; g.gridy = 0; p.add(new JLabel("服务器:"), g);
g.gridx = 1; g.gridy = 0; g.weightx = 1; p.add(new JTextField(20), g);
g.gridx = 0; g.gridy = 1; g.gridwidth = 2; g.weightx = 0; p.add(new JButton("连接"), g);
```

**边框 & 字体**

```java
comp.setBorder(BorderFactory.createTitledBorder("设置"));
BorderFactory.createEmptyBorder(10,10,10,10);
BorderFactory.createLineBorder(Color.GRAY);
comp.setFont(new Font("Microsoft YaHei", Font.PLAIN, 14));
comp.setBackground(new Color(245,245,245));
```

## 4.7 事件监听器一览

| 监听器 | 触发场景 | 方法 / 适配器 |
|---|---|---|
| `ActionListener` | 按钮点击、菜单、文本框回车、下拉选择 | `actionPerformed(ActionEvent e)`；`e.getActionCommand()`, `e.getSource()` |
| `ItemListener` | 复选/单选/下拉的选中状态变化 | `itemStateChanged(ItemEvent e)`；`e.getStateChange()==ItemEvent.SELECTED` |
| `MouseListener` / `MouseAdapter` | 鼠标按下/释放/点击/进入/离开 | `mouseClicked/Pressed/Released/Entered/Exited(MouseEvent e)`；`e.getX()/getY()/getClickCount()/getButton()`；`SwingUtilities.isRightMouseButton(e)` |
| `MouseMotionListener` | 移动/拖拽 | `mouseMoved`, `mouseDragged` |
| `MouseWheelListener` | 滚轮 | `mouseWheelMoved` |
| `KeyListener` / `KeyAdapter` | 键盘 | `keyPressed/keyReleased/keyTyped`；`e.getKeyCode()==KeyEvent.VK_ENTER` |
| `WindowListener` / `WindowAdapter` | 窗口开关/最小化 | `windowClosing(WindowEvent e)` → 关连接再 `dispose()` |
| `DocumentListener` | 文本内容变化（实时校验） | `insertUpdate/removeUpdate/changedUpdate(DocumentEvent e)` |
| `ListSelectionListener` | JList/JTable 选中变化 | `valueChanged(ListSelectionEvent e)`；判 `!e.getValueIsAdjusting()` |
| `ChangeListener` | JSlider/JSpinner/JTabbedPane 状态变化 | `stateChanged(ChangeEvent e)` |
| `PropertyChangeListener` | SwingWorker 进度等属性变化 | `propertyChange(PropertyChangeEvent e)` |
| `FocusListener` | 焦点得失 | `focusGained/focusLost` |

> **适配器 Adapter**：`MouseAdapter`、`KeyAdapter`、`WindowAdapter`、`MouseMotionAdapter` 是空实现的抽象类，只重写你要的方法即可（单方法接口如 `ActionListener` 直接用 Lambda）。

```java
// 窗口关闭时优雅断开
addWindowListener(new WindowAdapter() {
    @Override public void windowClosing(WindowEvent e) {
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
        pool.shutdownNow();
        dispose();
    }
});
// 双击列表
list.addMouseListener(new MouseAdapter() {
    @Override public void mouseClicked(MouseEvent e) {
        if (e.getClickCount() == 2) { /* 私聊 */ }
    }
});
```

## 4.8 自定义绘制 & 定时器

```java
// 自定义画布
class Canvas extends JPanel {
    @Override protected void paintComponent(Graphics g) {
        super.paintComponent(g);                       // ⚠ 必须先调，清背景
        Graphics2D g2 = (Graphics2D) g;
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setColor(Color.BLUE);
        g2.fillOval(x, y, 30, 30);
        g2.drawString("hello", 10, 20);
    }
    @Override public Dimension getPreferredSize() { return new Dimension(400, 300); }
}
// 重绘请求（不要直接调 paintComponent）
canvas.repaint();

// javax.swing.Timer：回调在 EDT 执行，可安全更新 UI
javax.swing.Timer timer = new javax.swing.Timer(1000, e -> label.setText(LocalTime.now().toString()));
timer.setRepeats(true);
timer.start();   // timer.stop();
```

---

# 5. Swing 工作线程：SwingWorker / EDT

## 5.1 方法-线程对照表（**必背**）

`SwingWorker<T, V>`：**T = 最终结果类型（`doInBackground` 返回 / `get()` 返回），V = 中间片段类型（`publish` / `process`）**

| 方法 | 运行线程 | 说明 |
|---|---|---|
| `doInBackground()` | **后台工作线程** | 抽象方法，必须实现。干耗时活（网络/IO/计算）。**禁止碰 Swing 组件** |
| `publish(V... chunks)` | 后台线程调用 | 把中间结果推给 EDT |
| `process(List<V> chunks)` | **EDT** | 接收 publish 的数据，更新 UI。**多次 publish 会被合并成一批**，所以收到的是 List |
| `done()` | **EDT** | 任务完成/异常/取消后自动回调。在这里 `get()` 取结果并收尾 |
| `get()` | 调用者线程 | **阻塞**取结果。⚠ 绝不能在 EDT 里对未完成的任务调用 |
| `get(timeout, unit)` | 调用者线程 | 限时阻塞 |
| `execute()` | 调用者线程 | 提交到 SwingWorker 内部线程池，**必须先调它任务才会跑** |
| `setProgress(int 0~100)` | 后台线程 | 触发 `"progress"` 属性变更事件（在 EDT 上通知） |
| `cancel(boolean mayInterruptIfRunning)` | 任意 | 取消；true 会中断后台线程 |
| `isCancelled()` / `isDone()` | 任意 | 长循环里要主动检查 `isCancelled()` |
| `addPropertyChangeListener` | EDT 注册 | 监听进度 |
| `getState()` | 任意 | `PENDING / STARTED / DONE` |

**执行顺序**：`execute()` → `doInBackground()`(后台) → 期间 `publish`→`process`(EDT) → 结束 → `done()`(EDT)。

## 5.2 完整模板（进度条 + 中间结果 + 异常处理）

```java
import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.concurrent.ExecutionException;

public class WorkerDemo extends JFrame {
    private final JTextArea log = new JTextArea(12, 40);
    private final JProgressBar bar = new JProgressBar(0, 100);
    private final JButton start = new JButton("开始");
    private final JButton cancel = new JButton("取消");
    private DownloadTask task;

    public WorkerDemo() {
        super("SwingWorker 示例");
        log.setEditable(false);
        bar.setStringPainted(true);
        JPanel south = new JPanel();
        south.add(start); south.add(cancel);
        add(new JScrollPane(log), BorderLayout.CENTER);
        add(bar, BorderLayout.NORTH);
        add(south, BorderLayout.SOUTH);

        start.addActionListener(e -> {
            start.setEnabled(false);
            task = new DownloadTask();
            task.addPropertyChangeListener(evt -> {          // 在 EDT 回调
                if ("progress".equals(evt.getPropertyName())) {
                    bar.setValue((Integer) evt.getNewValue());
                }
            });
            task.execute();                                   // ★ 启动
        });
        cancel.addActionListener(e -> { if (task != null) task.cancel(true); });

        setDefaultCloseOperation(EXIT_ON_CLOSE);
        pack(); setLocationRelativeTo(null);
    }

    /** T=String（最终统计），V=String（每行日志） */
    class DownloadTask extends SwingWorker<String, String> {

        @Override
        protected String doInBackground() throws Exception {   // 后台线程
            int total = 20;
            for (int i = 1; i <= total; i++) {
                if (isCancelled()) {                           // ★ 主动检查取消
                    publish("已取消");
                    return "cancelled";
                }
                Thread.sleep(200);                             // 模拟耗时 IO
                publish("第 " + i + " 块下载完成");             // ★ 推给 EDT
                setProgress(i * 100 / total);                  // ★ 更新进度
            }
            return "共下载 " + total + " 块";
        }

        @Override
        protected void process(List<String> chunks) {          // EDT，批量
            for (String s : chunks) log.append(s + "\n");
            log.setCaretPosition(log.getDocument().getLength());
        }

        @Override
        protected void done() {                                // EDT
            start.setEnabled(true);
            try {
                String result = get();                         // 已完成，不会阻塞
                log.append("== " + result + " ==\n");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException ex) {
                // doInBackground 抛的异常被包在 ExecutionException 里
                JOptionPane.showMessageDialog(WorkerDemo.this,
                        "失败: " + ex.getCause().getMessage(), "错误", JOptionPane.ERROR_MESSAGE);
            } catch (java.util.concurrent.CancellationException ex) {
                log.append("任务被取消\n");
            }
        }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new WorkerDemo().setVisible(true));
    }
}
```

> **`done()` 三大坑**：① 一定要 `try/catch`，`get()` 抛 checked 异常；② 任务被 cancel 时 `get()` 抛 `CancellationException`（RuntimeException）；③ 无论成功/失败/取消，`done()` **都会**被调用。

## 5.3 三种更新 UI 的方式对比

```java
// ① SwingUtilities.invokeLater —— 异步，最常用，后台线程里往 EDT 扔任务
new Thread(() -> {
    String data = fetchFromNetwork();                 // 后台
    SwingUtilities.invokeLater(() -> label.setText(data));   // EDT
}).start();

// ② invokeAndWait —— 同步等 EDT 执行完；⚠ 不能在 EDT 里调用（抛 Error）
SwingUtilities.invokeAndWait(() -> label.setText("x"));

// ③ SwingWorker.publish/process —— 结构化、可批量、自带进度和取消，考试首选
```

| 场景 | 推荐方案 |
|---|---|
| 一次性长任务 + 结束更新 UI | `SwingWorker`（`doInBackground` + `done`） |
| 持续流式输出（聊天记录、日志） | `SwingWorker<Void, String>` + `publish/process` |
| 带进度的下载/上传 | `SwingWorker` + `setProgress` + `PropertyChangeListener` |
| 周期性刷新（时钟、心跳） | `javax.swing.Timer`（回调本就在 EDT） |
| 高并发服务端 | `ExecutorService` / 虚拟线程（**与 Swing 无关，别混**） |

## 5.4 反例（考试常考"为什么界面卡死"）

```java
// ❌ 错误：ActionListener 运行在 EDT，这里 sleep/网络 IO 会冻结整个界面
button.addActionListener(e -> {
    Socket s = new Socket("1.2.3.4", 80);      // 阻塞 EDT！按钮不响应、窗口不能拖
    BufferedReader in = ...;
    while (true) { area.append(in.readLine()); }  // 死循环占住 EDT，永远重绘不了
});

// ✅ 正确：监听器里只启动后台任务
button.addActionListener(e -> new ReceiveTask().execute());
```

---

# 6. 综合示例：Swing + TCP 聊天客户端（把 2/3/5 串起来）

```java
import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class ChatClient extends JFrame {
    private final JTextField hostField = new JTextField("127.0.0.1", 10);
    private final JTextField portField = new JTextField("8888", 5);
    private final JTextField inputField = new JTextField();
    private final JTextArea area = new JTextArea(15, 40);
    private final JButton connectBtn = new JButton("连接");
    private final JButton sendBtn = new JButton("发送");

    private Socket socket;
    private PrintWriter out;
    private ReceiveWorker receiver;

    public ChatClient() {
        super("TCP 聊天室");
        area.setEditable(false);
        area.setLineWrap(true);
        sendBtn.setEnabled(false);

        JPanel north = new JPanel(new FlowLayout(FlowLayout.LEFT));
        north.add(new JLabel("服务器:")); north.add(hostField);
        north.add(new JLabel("端口:"));   north.add(portField);
        north.add(connectBtn);

        JPanel south = new JPanel(new BorderLayout(5, 5));
        south.add(inputField, BorderLayout.CENTER);
        south.add(sendBtn, BorderLayout.EAST);

        setLayout(new BorderLayout(5, 5));
        add(north, BorderLayout.NORTH);
        add(new JScrollPane(area), BorderLayout.CENTER);
        add(south, BorderLayout.SOUTH);

        connectBtn.addActionListener(e -> connect());
        sendBtn.addActionListener(e -> send());
        inputField.addActionListener(e -> send());        // 回车发送

        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { disconnect(); }
        });

        setDefaultCloseOperation(EXIT_ON_CLOSE);
        pack();
        setLocationRelativeTo(null);
    }

    private void connect() {
        connectBtn.setEnabled(false);
        new ConnectWorker().execute();
    }

    /** 建连接是阻塞操作 → 放后台 */
    private class ConnectWorker extends SwingWorker<Socket, Void> {
        @Override protected Socket doInBackground() throws Exception {
            Socket s = new Socket();
            s.connect(new InetSocketAddress(hostField.getText().trim(),
                      Integer.parseInt(portField.getText().trim())), 3000);
            return s;
        }
        @Override protected void done() {
            try {
                socket = get();
                out = new PrintWriter(new OutputStreamWriter(
                        socket.getOutputStream(), StandardCharsets.UTF_8), true);
                receiver = new ReceiveWorker();
                receiver.execute();                       // 启动持续读线程
                sendBtn.setEnabled(true);
                area.append("已连接 " + socket.getRemoteSocketAddress() + "\n");
            } catch (Exception ex) {
                connectBtn.setEnabled(true);
                Throwable cause = (ex instanceof java.util.concurrent.ExecutionException)
                        ? ex.getCause() : ex;
                JOptionPane.showMessageDialog(ChatClient.this,
                        "连接失败: " + cause.getMessage(), "错误", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    /** 持续读服务器消息：T=Void，V=String */
    private class ReceiveWorker extends SwingWorker<Void, String> {
        @Override protected Void doInBackground() throws Exception {
            BufferedReader in = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while (!isCancelled() && (line = in.readLine()) != null) {
                publish(line);                            // → process 在 EDT 执行
            }
            return null;
        }
        @Override protected void process(List<String> chunks) {
            for (String s : chunks) area.append(s + "\n");
            area.setCaretPosition(area.getDocument().getLength());
        }
        @Override protected void done() {
            area.append("--- 连接已断开 ---\n");
            sendBtn.setEnabled(false);
            connectBtn.setEnabled(true);
        }
    }

    private void send() {
        String text = inputField.getText().trim();
        if (text.isEmpty() || out == null) return;
        out.println(text);                                // 短小写操作可直接在 EDT；
        inputField.setText("");                           // 严格做法可交给 executor
        inputField.requestFocusInWindow();
    }

    private void disconnect() {
        if (receiver != null) receiver.cancel(true);
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new ChatClient().setVisible(true));
    }
}
```

**改成 UDP 版只需三处**：`DatagramSocket` 替换 `Socket`；`ReceiveWorker` 里换成 `socket.receive(packet)` 循环；`send()` 里 `socket.send(new DatagramPacket(...))`。界面与 SwingWorker 结构完全复用。

**服务端配一个"广播给所有客户端"的骨架**：

```java
static final Map<Socket, PrintWriter> CLIENTS = new ConcurrentHashMap<>();

static void broadcast(String msg) {
    CLIENTS.forEach((s, w) -> {
        w.println(msg);
        if (w.checkError()) { CLIENTS.remove(s); try { s.close(); } catch (IOException ignored) {} }
    });
}
// handle() 里：CLIENTS.put(socket, out);  finally 里 CLIENTS.remove(socket);
```

---

# 7. 考前易错点 Checklist

**网络**
- [ ] UDP 循环 receive 前 `packet.setLength(buf.length)`；取数据用 `getLength()` 而非 `buf.length`
- [ ] `new String(buf, 0, packet.getLength(), UTF_8)`，别忘字符集（中文乱码根源）
- [ ] TCP `readLine()` 要求发送端**必须有换行**且 `flush()`，否则双方互相等待（死锁）
- [ ] `PrintWriter(os, true)` 的 autoFlush 只对 `println/printf/format` 生效，`write()` 不刷新
- [ ] `read()` 可能读不满 → 用 `readFully()` / 循环读
- [ ] `accept()` 返回新 Socket，别把 ServerSocket 当通信 socket
- [ ] `isConnected()` 不代表连接还活着；靠读到 `null`/`-1` 或异常判断断开
- [ ] 用 try-with-resources 关 socket；关 socket 会关掉它的流
- [ ] `setSoTimeout` 是**读超时**，`connect(addr, timeout)` 才是连接超时
- [ ] 服务端一个连接一个线程（或虚拟线程），否则第二个客户端连上后无响应

**并发**
- [ ] `shutdown()` 不等待，`awaitTermination()` 才等待；`shutdownNow()` 返回未执行任务列表
- [ ] `Future.get()` 阻塞，别在 EDT 调
- [ ] `ThreadPoolExecutor` 顺序：core → queue → max → reject（不是先扩线程再入队！）
- [ ] 虚拟线程**不要池化**，用 `newVirtualThreadPerTaskExecutor()`；适合 IO 不适合 CPU
- [ ] `synchronized` 内阻塞会 pin 虚拟线程（JDK21）

**Swing**
- [ ] `main` 里用 `SwingUtilities.invokeLater` 创建窗口
- [ ] 监听器（EDT）里**不做**网络 IO / `Thread.sleep` / 长循环
- [ ] `SwingWorker` 泛型 `<最终结果, 中间片段>`；必须调 `execute()`；一个实例只能 execute 一次
- [ ] `doInBackground` 不碰 UI；`process`/`done` 才碰 UI
- [ ] `done()` 里 `get()` 要 catch `InterruptedException` / `ExecutionException` / `CancellationException`
- [ ] `process(List<V>)` 收到的是**批量合并**结果，要遍历
- [ ] `JTable`/`JList`/`JTextArea` 要包 `JScrollPane`
- [ ] `BorderLayout` 同一区域只保留最后 add 的组件 → 多组件先塞 `JPanel`
- [ ] `setVisible(true)` 放在组件都 add 完之后；动态增删组件后 `revalidate(); repaint();`
- [ ] `ListSelectionListener` 判 `!e.getValueIsAdjusting()`
- [ ] `JPasswordField` 用 `getPassword()`
- [ ] 长循环后台任务里检查 `isCancelled()`，窗口关闭时关 socket + cancel worker

祝考试顺利！有哪一块想再展开（比如 NIO/Selector、HTTP 协议手写、或者 GridBagLayout 详细排布），跟我说我再补一段。