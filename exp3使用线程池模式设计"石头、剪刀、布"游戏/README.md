# 实验三：使用线程池模式设计"石头、剪刀、布"游戏

## 实验目的
1. 理解并掌握线程池概念、原理及线程调度方法
2. 理解并掌握 ExecutorService 创建线程池的几种方法
3. 使用线程池模式实现"石头、剪刀、布"游戏的服务器和客户端设计

## 文件说明

| 文件 | 说明 |
|------|------|
| GameProtocol.java | 游戏协议常量（石头/剪刀/布、胜负结果、消息类型） |
| GameLogic.java | 游戏规则计算（石头赢剪刀、剪刀赢布、布赢石头） |
| RPSServer_ignored.java | 命令行服务器，使用 Executors.newFixedThreadPool |
| RPSServerGUI.java | 图形界面服务器，可配置端口与线程池大小，实时观察线程调度 |
| RPSClient.java | 图形界面客户端，按钮出拳、显示结果与比分 |

## 通信协议

客户端 -> 服务器（DataOutputStream）：
1. int choice (0=石头, 1=剪刀, 2=布)

服务器 -> 客户端：
1. int MSG_TYPE_RESULT (2)
2. int serverChoice
3. int result (1=赢, -1=输, 0=平)
4. UTF description（结果描述）

## 线程池的几种创建方式（ExecutorService）

~~~java
// 1. 固定大小线程池（本实验采用）
ExecutorService pool = Executors.newFixedThreadPool(10);

// 2. 带缓存的线程池（空闲线程 60 秒回收，适合短任务高并发）
ExecutorService pool = Executors.newCachedThreadPool();

// 3. 单线程池（所有任务串行执行，保证顺序）
ExecutorService pool = Executors.newSingleThreadExecutor();

// 4. 定时/周期任务线程池
ScheduledExecutorService pool = Executors.newScheduledThreadPool(4);

// 5. 直接构造 ThreadPoolExecutor，精确控制核心线程数、最大线程数、队列、拒绝策略
ExecutorService pool = new ThreadPoolExecutor(
        4, 8, 60L, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(100),
        Executors.defaultThreadFactory(),
        new ThreadPoolExecutor.CallerRunsPolicy());
~~~

## 编译运行

~~~bash
javac *.java

# 命令行服务器
java RPSServer_ignored

# 或图形界面服务器
java RPSServerGUI

# 启动多个客户端测试并发
java RPSClient
~~~

## 边实验边思考

### （1）在什么情况下使用线程池？

- 任务数量多、单个任务执行时间短（如大量短连接网络请求）：反复创建/销毁线程的开销远大于任务本身。
- 需要限制并发线程数量，防止系统资源（CPU、内存、文件句柄）被耗尽。
- 需要统一管理线程的生命周期、监控与调度。
- 有任务排队/削峰填谷的需求，例如服务器端的客户连接管理（本实验）。

### （2）使用线程池有什么好处？

1. **降低资源消耗**：复用已创建的线程，减少线程创建与销毁的系统开销。
2. **提高响应速度**：任务到达时无需等待线程创建即可立即执行。
3. **提高线程可管理性**：统一分配、调优与监控，便于控制最大并发数。
4. **防止资源耗尽**：通过队列与拒绝策略实现请求排队与过载保护。
5. **线程可复用、可监控**：配合 ThreadFactory 命名线程，便于排查问题。
