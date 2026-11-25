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
