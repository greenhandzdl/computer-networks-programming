# 实验一：TCP 协议 Socket 编程（ECHO 通信模型）

## 实验目的
掌握 ECHO 通讯模型，掌握 Socket 和 ServerSocket 类及相关方法。

## 文件说明

| 文件 | 对应实验题 | 说明 |
|------|-----------|------|
| ServerClient.java | 第 1 题（服务器端源程序） | 一个程序内同时启动服务端 EchoServerThread 与客户端 Client，客户端从键盘读入并发送，服务器打印收到的内容并 ECHO 回客户端 |
| SocketClient.java | 第 1 题（客户端源程序） | 连接 10.15.43.216:8765，收到数字后 +1 回发；运行前请把 IP/端口改成你的服务器地址 |
| Server.java | 第 2 题 | 多客户服务器，端口 1999，接受多个客户端并发请求 |
| UserThread.java | 第 2 题 | 每个客户端一个线程：请求为 plain 回 hello，否则写入 Memo.txt 并回 OK |
| MemoController.java | 第 2 题 | 本题要求补全的类：线程安全地把消息追加写入 Memo.txt |
| MemoTestClient.java | 第 2 题测试 | 多线程并发客户端，验证 Memo.txt 不出现数据错乱 |
| SimpleServer.java | 第 3 题 | 端口 8888 监听，收到 hello 回 hello，其它请求不响应 |
| SimpleClient.java | 第 3 题测试 | 测试客户端：先发 hello 再发 world |

> 说明：指导书第 1 题的服务器线程类名为 Server，与第 2 题独立的 Server.java 重名。
> 为避免同一目录下 javac *.java 冲突，本实现将第 1 题的服务器线程类命名为 EchoServerThread，逻辑与指导书完全一致。
> 另外指导书客户端中的 new String(b,0,0,m-1)（长度为 0）已修正为按实际长度截取并去掉换行符，否则发送内容恒为空串。

## 编译与运行

```bash
# 1. 确保编译输出目录存在
mkdir -p outs/exp1

# 2. 编译所有 Java 文件
# 注意：目录名包含中文和括号，必须用双引号 "" 括起来！
javac -d outs/exp1 -encoding UTF-8 $(find "exp1TCP协议Socket编程（ECHO通信模型）" -name "*.java")


# 运行服务器端
java -cp outs/exp1 SimpleServer

# (新开一个终端窗口) 运行客户端
java -cp outs/exp1 SimpleClient
```


```bash
javac -encoding UTF-8 *.java

# 第1题：一个进程内同时启动服务端与客户端，直接在控制台输入内容
java ServerClient

# 第2题：先启动服务器，再开多个客户端测试并发
java Server
java MemoTestClient 4 3      # 3 个并发客户端，各发 4 条

# 第3题
java SimpleServer
java SimpleClient
```

## 运行结果示例

第 3 题服务器端：

```
服务器启动，监听端口8888...
客户端连接: /127.0.0.1
收到hello请求，已响应hello
```

第 3 题客户端：

```
服务器响应: hello
服务器响应: null          # 非 hello 请求，服务器按题目要求不作响应
```

第 2 题（3 客户端 x 4 条消息，全部拿到 OK，Memo.txt 内容）：

```
thread-0-msg-1
thread-1-msg-1
thread-2-msg-1
thread-1-msg-2
...
```

## MemoController 的设计要点

多线程共享同一个 Memo.txt，若直接并发写会出现内容交错、丢失。本实现采用：

1. 互斥锁：以 synchronized (lock) 包裹"写入 + flush"的整个临界区，保证同一时刻只有一个线程在写文件；
2. 单例式共享：Server 只创建一个 MemoController 实例并传给所有 UserThread，所有线程共用同一个 PrintWriter，避免多流交叉写；
3. 追加模式：new FileWriter("Memo.txt", true)，多次运行不覆盖历史记录；
4. 及时 flush：每写一行立即 flush()，保证数据落盘、结果可验证。

Server 在 finally 中调用 memoController.close() 统一关闭流。

## 实验分析与思考

1. ECHO 模型：服务器收到什么就回什么，用于验证连接建立、编码一致性（DataInputStream/DataOutputStream 的 readUTF/writeUTF）以及双向流是否正常工作。
2. readUTF/writeUTF：采用"2 字节长度 + 修改版 UTF-8 字节"的自描述格式，双方必须成对使用，不能一边用 readLine() 一边用 writeUTF()。
3. 第 2 题的并发安全：文件是共享临界资源，应把"追加一行"作为原子操作；本实验用对象锁实现，实际工程中也可用 FileChannel.lock() 或日志框架。
4. 第 3 题"不响应"：服务器读到一个非 hello 请求时直接返回并不写任何数据，客户端 readLine() 阻塞直至超时，即实现了"对其它请求不响应"。
