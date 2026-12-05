# 实验二：TCP 协议 Socket 编程（一客户一线程）

## 实验目的
1. 理解并掌握服务器一客户一线程通用技术框架。
2. 理解并掌握 SwingWorker<T,V> 后台线程技术。

## 文件说明

| 文件 | 说明 |
|------|------|
| EchoServer.java | Echo 服务器：listenSocket.accept() 放在无限循环里，每个连接交给一个 ClientHandler 线程处理 |
| ClientThread.java | 继承 SwingWorker<List<String>,String> 的客户端任务线程，重写 doInBackground()/process()/done() |
| EchoClient.java | 带界面的客户端：可填写服务器地址、端口、发送条数，批量发送并显示进度 |
| ClientThreadTest.java | 命令行批量测试客户端（同样走 SwingWorker），用于多客户端压测 |

## 关键技术说明

SwingWorker<T,V> 是 javax.swing 包中的泛型类，实现了 Runnable、Future<T>、RunnableFuture<T> 接口，本质是一个线程类：

- T：doInBackground() 的返回值类型，也是 get() 的返回类型（本例 List<String>，保存所有 ECHO 回来的消息）；
- V：publish()/process() 使用的中间数据类型（本例 String，每条消息的收发状态）。

| 方法 | 执行线程 | 说明 |
|------|---------|------|
| doInBackground() | 后台线程 | 执行耗时 I/O，循环 writeUTF/readUTF，每个消息间隔 10ms |
| publish(V...) | 后台线程 | 发布中间结果，框架自动批量合并 |
| process(List<V>) | EDT | 处理中间结果，安全更新界面 |
| done() | EDT | 任务结束回调，调用 get() 取最终结果 |
| get() | 任意 | 阻塞等待最终结果 |
| execute() | EDT | 启动任务线程 |

## 编译与运行

```bash
javac -encoding UTF-8 *.java

# 启动服务器
java EchoServer

# 方式一：界面客户端（可开多个窗口模拟 5/10/15 个客户机）
java EchoClient

# 方式二：命令行批量压测
java ClientThreadTest localhost 8888 30000
```

多终端同时运行 ClientThreadTest，即可实测 5 个、10 个、15 个客户机并发时服务器的表现（每个客户机 30000 条、间隔 10ms，约需 5 分钟）。
实测（20 条消息）输出：

```
已连接到 localhost:8888
任务完成！
发送消息条数: 20
耗时: 666 ms
```

## 边实验边思考

### （1）为什么 accept() 需要放在无限循环里？为什么这个无限循环需要单独定义为一个线程？

- accept() 每次只接受一个连接，且是阻塞调用；不放进循环，服务器只能服务一个客户就再也无法接受新连接。
- 放进循环后主线程会被长期阻塞，界面无响应；因此把"接受连接"放到独立线程（本例 accept 循环本身在 main 所在线程，客户端则在 EDT 中由 SwingWorker 接管）。关键点是**阻塞式 I/O 绝不能放在 EDT**，否则界面卡死。
- 每个连接再各自交给一个工作线程，才能真正做到并发服务多个客户。

### （2）SwingWorker<T,V> 的工作原理

execute() 把任务提交给 Swing 内部的线程池，doInBackground() 在后台线程运行；publish() 把中间结果投递到队列，Swing 在 EDT 上成批回调 process()；任务结束后在 EDT 上回调 done()。这样界面更新始终发生在 EDT，而耗时 I/O 在后台，兼顾响应性与线程安全。

## 设计缺陷分析与修复（虚拟线程版本）

本实验在引入虚拟线程（Executors.newVirtualThreadPerTaskExecutor()）后，
通过编写集成测试发现并修复了以下若干设计与健壮性缺陷。

### 缺陷 1：ClientHandler 继承 Thread 却交给 ExecutorService 调度（类型误用）

**现象**：class ClientHandler extends Thread，但调用的是 executor.submit(new ClientHandler(socket))。
submit 接收的是 Runnable，而 Thread 本身实现了 Runnable，因此 submit 实际调用的是
thread.run() —— 在**调用者线程**里同步执行，而非提交到线程池。

**后果**：每个客户端连接的处理实际上跑在 accept 循环所在线程上，
退化成串行处理，虚拟线程的并发优势完全丧失；一旦首个客户端不断开，后续客户端全部阻塞。

**修复**：让 ClientHandler implements Runnable，真正提交给 ExecutorService 由虚拟线程执行。
同时把 clientSocket 声明为 final。

### 缺陷 2：shutdown() 无法真正停止服务，端口无法释放

**现象**：shutdown() 只关闭了 ExecutorService，没有关闭 ServerSocket。
而 accept() 仍阻塞在等待新连接，while (running) 永远无法求值。

**后果**：所谓"优雅关闭"形同虚设 —— JVM 退出钩子调用 shutdown() 后，
监听 socket 依然打开，端口一直被占用；测试中"关闭后端口应不可连接"这一断言直接失败。

**修复**：
1. 把 ServerSocket 提升为字段，shutdown() 中主动 close()，唤醒阻塞中的 accept()；
2. accept() 捕获 SocketException，区分"主动关闭"与"真实故障"；
3. shutdown() 用原子标志保证幂等，避免与 start() 的 finally、关闭钩子重复执行清理。

### 缺陷 3：连接数限制形同虚设，且超限连接会让客户端挂起

**现象**：使用 Semaphore.tryAcquire() 限制并发连接数，但获取许可发生在 accept() **之前**。

**后果**：许可耗尽时直接 continue，而客户端的 TCP 连接仍停留在内核 backlog 中，
客户端的 connect() 会返回成功，随后 read() 一直阻塞到超时 ——
客户端无法区分"服务器繁忙"与"网络故障"，体验很差。

**修复**：改为先 accept() 再 tryAcquire()；超限时向该连接回送一条明确的拒绝消息
（SERVER_BUSY: 连接数已达上限，请稍后重试）后再关闭连接。
客户端据此可以给出准确提示，而不是干等超时。

### 缺陷 4：ClientThread 构造函数吞掉 IOException

**现象**：构造函数中 catch (IOException e) { e.printStackTrace(); }，
流初始化失败后 outStream / inStream 仍为 null。

**后果**：故障被推迟到 doInBackground() 才以 NullPointerException 形式爆发，
堆栈指向错误的位置，难以定位；GUI 客户端也无法在"连接"阶段就告知用户失败。

**修复**：构造函数声明 throws IOException，强制调用方处理；
调用方（EchoClient、ClientThreadTest）相应补充 try-catch 与用户提示。

### 缺陷 5：单条消息失败会中断整个批量任务且异常信息丢失

**现象**：doInBackground() 中 writeUTF/readUTF 抛出 IOException 时，异常直接冒泡，任务整体失败。

**后果**：服务端中途断开时，客户端无法知道"已经成功发了多少条"；
且 EOFException.getMessage() 常常为 null，日志里只显示"失败: null"，可读性差。

**修复**：在循环内捕获 IOException，记录已成功条数、发布可读的失败原因后结束循环，
让调用方拿到"部分成功"的结果而不是一个异常。

### 缺陷 6：ConnectionManager.sendAndReceive 失败时资源泄漏

**现象**（EchoClientWindowsDesign.java）：通信失败时只把 socket 置为 null，
没有关闭 socket 与输入输出流。

**后果**：文件描述符泄漏，连接异常时 socket 实际仍处于打开状态，
长时间运行会耗尽本机端口与句柄资源。

**修复**：失败时调用 close() 统一清理 socket、in、out。

### 缺陷 7：无限流与慢速连接长期占用虚拟线程

**现象**：ClientHandler 无限期阻塞在 readUTF()，慢速或半开连接会长期占用一个虚拟线程。

**修复**：ClientHandler 支持 timeoutMs 配置读超时（setSoTimeout），
超时后主动关闭连接；默认值为 0（不超时），保持教学场景的直观性。

### 其他改进

- 端口可通过命令行参数配置（java EchoServer <port>），不再硬编码；
- EchoServer 实现 AutoCloseable，可在 try-with-resources 中管理生命周期；
- 提供 isListening() 供健康检查与测试使用，无需建立探测连接（探测连接会占用连接许可）；
- maxConnections <= 0 时抛出 IllegalArgumentException，避免非法配置后行为不可预期。

## 测试

测试基于 JUnit 5（JUnit Platform Console Standalone），放在各实验的 test/ 目录下。

### 运行方式

~~~bash
# 一键编译并运行全部测试（会自动下载 JUnit standalone jar 到 libs/）
python3 run.py --test

# 或在交互菜单中输入 t
python3 run.py
~~~

### 测试用例清单

**EchoServerTest（集成测试，8 个）**

| 用例 | 验证点 |
|------|--------|
| 单连接 ECHO 正确性 | 连续 10 条消息发送什么收到什么 |
| 空消息与超长消息 | 空串、UTF-8 多字节（含 emoji）、60000 字符长串均能正确 ECHO |
| 并发连接不串包 | 20 个并发客户端 x 30 条消息，客户端侧同样使用虚拟线程 |
| 客户端断开后继续服务 | 首客户端异常断开后，第二个客户端仍能正常 ECHO |
| 最大连接数限制 | 超限连接收到明确的 SERVER_BUSY 拒绝消息，随后被关闭 |
| 优雅关闭 | shutdown() 后端口不再接受连接 |
| 端口可配置 | 自定义端口正常工作 |
| 非法参数校验 | maxConnections <= 0 抛 IllegalArgumentException |

**ClientThreadUnitTest（单元测试，5 个）**

| 用例 | 验证点 |
|------|--------|
| 正常批量发送 | 20 条消息条数与 ECHO 结果一致，格式正确 |
| 条数为 0 | 立即完成并返回空列表 |
| 服务端提前断开 | 不抛未捕获异常，返回已成功条数（降级处理生效） |
| 构造失败 | 传入已关闭 socket 时构造函数抛 IOException（不再静默吞异常） |
| 取消任务 | cancel(true) 后任务停止，get() 抛 CancellationException |

### 测试过程中的两个陷阱（供后续实验参考）

1. **不要把 accept 循环放进 try-with-resources 的 ExecutorService**：
   ExecutorService.close() 会等待池内任务结束，而 accept 循环永不结束 -> 死锁。
   测试内的辅助服务器应使用独立守护线程，并在 @AfterEach 中显式关闭 ServerSocket。
2. **探测"端口是否就绪"不要用建立连接的方式**：探测连接会占用一个连接许可，
   与"最大连接数限制"类用例产生竞态。应改用服务器提供的 isListening() 状态查询。

### 当前测试结果

~~~
Test run finished after 4505 ms
[        13 tests found           ]
[        13 tests successful      ]
[         0 tests failed          ]
~~~
