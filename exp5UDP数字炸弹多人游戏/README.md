# 实验五：基于 UDP 协议的“多人在线数字炸弹”互动游戏

## 实验目的
1. 掌握 UDP 协议无连接通信的编程方法，并针对其不可靠性设计应用层可靠化机制
2. 掌握多线程处理客户端请求的服务器设计（接收线程 + 工作线程池 + 清理线程）
3. 综合运用 IDEA GUI 设计器（Swing 插件）与工程化分包思想，实现界面美观、结构清晰的多人互动游戏

## 题目与规则
服务器设定一个 1–1000 之间的随机目标数字（炸弹），多个客户端（≥2）通过 UDP 连接服务器参与游戏：
- 玩家按加入顺序**轮流**发送猜测数字；
- 服务器公开反馈**“太大 / 太小 / 命中炸弹”**，并把最新游戏状态同步给所有客户端；
- 命中炸弹的玩家**淘汰**，剩余玩家继续，直至决出最后胜利者；
- 服务器宣布游戏结束并**统计各玩家猜测次数**（有效猜测一律计数，含命中炸弹的那一次）。

### 规则细化（实现约定）
| 情形 | 处理 |
|------|------|
| 开始新一局 | 服务器控制（界面按钮），需要至少 2 名玩家；每局重置存活/计数/范围并掷新炸弹 |
| 猜测合法性 | 仅“当前回合的存活玩家 + **当前有效范围内**”的数字被接受并计数；有效范围初始为 1–1000，随每次反馈逐步收窄（如服务器回“太小”后范围变为 501–1000），范围外的数字必然猜错，一律拒绝并说明原因 |
| 太大/太小是公开信息 | 所有客户端据此推算可能范围并同步展示（界面大号“范围显示器”实时收窄） |
| 命中炸弹 | 该玩家淘汰；若只剩 1 人则本局结束、其为赢家 |
| 对局中主动退出/心跳超时 | 视为放弃判负离场；若因此只剩 1 人则立即结束并宣布赢家 |
| 炸弹保密 | 对局进行中任何广播快照都不携带炸弹数字，仅结束时公开 |
| 新一局 | 服务器可再次开始，全部玩家复活、计数清零，局数递增 |

## 目录结构（工程化分包，参照实验四）

```
exp5UDP数字炸弹多人游戏/
├── README.md                      # 本文档
├── screenshots/                   # 界面效果截图（离屏渲染生成）
├── test/                          # JUnit 5 单元测试（run.py --test 运行）
│   └── GameEngineTest.java        #   核心逻辑 13 个测试
└── t1/
    ├── configure.java             # ★ 全局开关：PROTOCOL（UDP/TCP）与 RULES（游戏规则）
    ├── BombGameServer.java        # 服务器外壳：GameServerCore + configure 选出的传输层
    ├── BombGameServerGUI.java     # 服务器控制台（图形界面，.form 绑定）
    ├── BombGameServerGUI.form     #   IDEA GUI 设计器表单（bind-to-class）
    ├── BombGameClient.java        # 客户端（图形界面，.form 绑定）
    ├── BombGameClient.form        #   IDEA GUI 设计器表单（bind-to-class）
    ├── tests/
    │   └── GameIntegrationTest.java # 端到端集成测试（UDP / TCP 各 7 场景 31 断言）
    ├── util/                      # ★ 与传输无关层：协议 + 规则 + 房间逻辑
    │   ├── GameMessage.java       #   报文协议对象（Serializable + 命令枚举）
    │   ├── GameSnapshot.java      #   全局状态快照 DTO（含玩家视图、公开范围）
    │   ├── GameEngine.java        #   纯游戏逻辑（无网络/UI，全方法 synchronized）
    │   ├── GameRules.java         #   可调规则：数字范围、最少人数、昵称长度
    │   ├── GameServerCore.java    #   房间逻辑：加入/离开/开局/猜测/广播/掉线清理
    │   ├── ClientTransport.java   #   传输层接口（客户端侧）
    │   ├── ServerTransport.java   #   传输层接口（服务器侧）
    │   ├── Endpoint.java          #   对端抽象（UDP = 地址，TCP = 连接）
    │   ├── ServerEvents.java      #   日志与状态快照回调
    │   └── Translate.java         #   对象序列化（同实验四设计）
    ├── util-udp/                  # UDP 传输实现（package utils.udp）
    │   ├── UdpServerTransport.java #   单 DatagramSocket + 线程池
    │   └── UdpClientTransport.java #   ACK/重发/去重/心跳
    ├── utils-tcp/                 # TCP 传输实现（package utils.tcp）
    │   ├── TcpServerTransport.java #   ServerSocket + 每连接读线程
    │   └── TcpClientTransport.java #   长连接 + 长度前缀分帧
    └── ui/                        # 界面组件包（两个界面共用）
        ├── Theme.java             #   全局主题：配色/字体/绘制助手
        ├── GradientHeader.java    #   靛蓝→紫罗兰渐变标题栏
        ├── StatusPill.java        #   胶囊状态徽章
        ├── RoundedButton.java     #   圆角按钮（5 种配色，自绘）
        ├── PlayerListPanel.java   #   玩家卡片列表（头像/计数/回合/淘汰/赢家）
        ├── EventLogPane.java      #   按类型着色的事件日志
        └── RangeDisplay.java      #   大号范围显示器（滑轨窗口/炸弹揭示）
```

## 分层架构：换传输、改规则都不用动逻辑

工程刻意分成三层，依赖单向（界面 → 逻辑 → 传输接口），**具体传输只被 `configure` 认识**：

```
BombGameClient / BombGameServerGUI      ← 界面层：只调逻辑层
        ↓
BombGameServer / util.GameServerCore    ← 房间与对局逻辑：不碰 socket
        ↓
util.ClientTransport / ServerTransport  ← 传输接口：Endpoint 抽象“对端”
        ↓
utils.udp.* / utils.tcp.*               ← 具体实现：唯一被 configure 引用的地方
```

### 切换传输：改一行

```java
// t1/configure.java
public static Protocol PROTOCOL = Protocol.UDP;   // ← 改成 Protocol.TCP 即可
```

客户端与服务器同时生效（两者都从 `configure` 取实现），**逻辑层与界面层一行都不用改**。
集成测试正是用这一点：同一份测试代码对 UDP、TCP 各跑一遍，各 31 项断言。

两套实现只在“怎么送”上不同：

| | UDP（`utils.udp`） | TCP（`utils.tcp`） |
|---|---|---|
| 承载 | 单 DatagramSocket + 工作线程池 | ServerSocket + 每连接一个读线程 |
| 分帧 | 一个数据报 = 一条报文 | 4 字节大端长度前缀 |
| 猜测可靠化 | seq + ACK + 超时重发（≤6 次）+ 服务器按 seq 去重 | 由 TCP 保证，无需重发 |
| 断线发现 | 心跳超时（45s） | 连接断开即刻（`Endpoint.isAlive()`） |
| 服务器没开 | 静默等待，3s 看门狗提示超时 | 立即抛异常，界面马上提示 |

### 改规则：改一处

```java
// t1/configure.java
public static final GameRules RULES = GameRules.standard();   // 1–1000，至少 2 人
// 例如改成 1–100、3 人开局：
// public static final GameRules RULES = new GameRules(1, 100, 3, 16);
```

`GameEngine` 只读 `GameRules`；开局提示、昵称长度、范围校验、炸弹生成都跟着走，
不会再有散落各处的魔法数字。

### 加/改房间玩法：只改 GameServerCore

加入房间、中途离开、超时踢人、开始新局、猜测校验、状态广播全在 `util.GameServerCore`，
它通过 `Endpoint` 与传输层打交道。想加“旁观者”“准备状态”“房主踢人”，改这一个类即可，
两种传输自动都具备——这就是把传输路径从玩法里剥掉的意义。

## GUI 编写方式：IDEA GUI 设计器（Swing 插件，单一布局源）

沿用实验二的做法，两个界面均采用 **IntelliJ IDEA GUI 设计器**方式编写：
`.form` 文件通过 `bind-to-class` 绑定到界面类，所有控件在表单中以 `binding` 字段声明
（客户端 25 个绑定、服务器 15 个绑定，均与类字段一一对应，可用 IDEA 打开可视化编辑）。

**单一布局源**：`.form` 是唯一的布局与静态配色定义——设计器里预览到的，就是运行时的样子。
主题色（深蓝底、输入框底色、文字色）直接写在表单的 `<properties>` 中，由表单编译器注入；
Java 侧只保留 `decorate()`（动态主题：标题、状态胶囊、字体与边框）与 `wire()`（事件监听），
**不再用代码重写一套布局**，从而避免 form 与代码两套布局分叉、预览与最终界面不一致。

> **运行方式**：GUI 依赖 IDEA 表单编译器（构造前把 `.form` 的控件注入绑定字段），
> 因此请直接在 **IntelliJ IDEA 中运行** `BombGameServerGUI` / `BombGameClient`（与实验二一致）。
> 用 `javac` / `run.py` 启动 GUI 不会崩溃，但会提示改在 IDEA 中运行；
> 命令行版请用 `BombGameServer`，自动化验证请用 `run.py --test` 与 `run.py -n 20`。

### 在设计器里能直接改什么

`ui.*` 下的自定义组件都写成了标准 Bean（public 无参构造 + getter/setter），
所以它们在 IDEA 设计器的属性表里**可以直接修改**，保存后即生效：

| 组件 | 可改属性 | 作用 |
|------|----------|------|
| `ui.GradientHeader` | `title` | 顶部标题文案 |
| `ui.PlayerListPanel` | `header` | 玩家列表标题（运行时会自动追加人数） |
| `ui.RoundedButton` | `style` | PRIMARY / ACCENT / SUCCESS / DANGER / GHOST 五种配色 |
| 任意容器 / 标签 / 输入框 | `background`、`foreground` | 主题配色（深蓝底、输入框底色、文字色） |

> **JDK 版本要求（重要）**：IDEA 的 GUI 设计器运行在它自带的 JBR（Java 25，最高只识别
> class 文件版本 69）中。若工程用 Java 26/27 编译，生成的 class 是版本 70/71，设计器会报
> `class file version 71.0 ... only recognizes class file versions up to 69.0` 并拒绝加载
> `ui.*` 组件，表现为“窗体文件无效”、组件树空白。
> 本工程已设为 **JDK 23**（`File → Project Structure → Project SDK`），请勿改回 26+。
> 修改 SDK 后需 `Build → Rebuild Project` 一次，让 `out/` 下的 class 重新生成。

## 界面设计（“深夜街机”主题）

深蓝底（#0B1220）+ 靛蓝→紫罗兰渐变标题栏，多彩强调色区分语义：

| 颜色 | 语义 |
|------|------|
| 天蓝 SKY | 主行动（猜！按钮）、我的猜测、范围数字 |
| 紫 VIOLET | 辅助/渐变 |
| 绿 GREEN | 成功（加入）、我的回合提示 |
| 琥珀 AMBER | 等待/当前回合（玩家卡片描边、状态横幅） |
| 红 RED | 炸弹、淘汰、危险操作 |
| 金 GOLD | 赢家、结束信息 |

- **玩家卡片**：彩色头像（昵称首字，同名同色）+ 昵称 + 猜测次数 + 状态行；
  当前回合琥珀描边、赢家金描边+🏆、淘汰灰化+删除线+💀；
- **范围显示器**：大字号显示当前可猜区间，随公开反馈实时收窄，底部滑轨以发光线段
  标出已知窗口；结束后红色揭示炸弹、金色显示赢家，滑轨标出炸弹位置；
- **事件日志**：按消息类型着色（加入绿/我的猜测蓝/太大琥珀/太小蓝/命中炸弹红/赢家金/错误玫红）；
- 所有控件圆角化、悬停加亮，服务器与客户端共用 ui 包组件保证视觉统一。

界面效果见 `screenshots/`（离屏渲染生成；属本地产物，已在 .gitignore 忽略不入库，克隆仓库后可自行运行 GUI 查看）：

![客户端-对局中我的回合](screenshots/client_3_对局中我的回合.png)
![服务器-对局进行中](screenshots/server_1_对局进行中.png)

## 协议命令一览（util.GameMessage）

| 命令 | 方向 | 说明 |
|------|------|------|
| JOIN / JOIN_OK / JOIN_FAIL | C→S→C | 加入对局（昵称唯一；对局中同名拒绝） |
| LEAVE | C→S | 主动退出（对局中退出判负离场） |
| GUESS / GUESS_ACK | C→S→C | 猜测数字 / 服务器确认（携带 seq，供去重与重发） |
| RESULT | S→C 广播 | 猜测结果（太大/太小/命中炸弹）+ 猜测者与数字 |
| STATE / STATE_REQUEST | 双向 | 状态快照广播 / 客户端请求同步（丢包后手动对齐） |
| GAME_OVER | S→C 广播 | 对局结束：赢家 + 炸弹答案 + 各玩家猜测统计 |
| SYSTEM | S→C | 系统通知 |
| DISCONNECT | S→C 广播 | 服务器即将停止，通知客户端立即释放连接（见下“失败与异常路径”） |
| HEARTBEAT | C→S | 心跳保活（15s 一次，刷新服务器活跃时间） |

### UDP 不可靠性的应用层对策
UDP 无连接、不保证送达。本实现不改变 UDP 本身，而在应用层补齐关键语义：
1. **猜测确认重发**：每个 GUESS 带客户端递增 seq；未收到 GUESS_ACK 前每 1.2s 重发，
   最多 6 次，仍失败则合成失败通知界面（状态机不会卡死）；
2. **服务器按 seq 去重**：重发/重复报文只补发 ACK、不重复执行（集成测试验证）；
3. **心跳 + 清理线程**：客户端 15s 心跳，服务器每 10s 清理超时 45s 的掉线玩家
   （对局中判负离场），避免僵尸玩家阻塞回合；
4. **状态快照同步**：每次状态变更广播完整 STATE，客户端另提供【同步状态】按钮主动对齐。

### 失败与异常路径

UDP 没有“连接失败”这一事件（服务器没开时发送照样不报错），所以每条失败路径都必须在
应用层显式判定，并把界面恢复到可用状态——否则按钮会永久卡在“加入中…”。

| 场景 | 判定方式 | 界面恢复 |
|------|----------|----------|
| 服务器未启动 / 地址端口写错 | JOIN 无应答，3s 看门狗超时 | 关闭 socket；按钮恢复【加入游戏】、徽章转红“连接失败”、弹窗列出排查步骤，可直接重试 |
| 防火墙拦截 UDP | 同上 | 同上（弹窗中单独提示防火墙） |
| 加入被拒（重名 / 对局中同名） | JOIN_FAIL | 关闭连接、恢复待加入态，弹窗显示服务器给的原因 |
| 端口非法（<1 或 >65535） | 提交前校验 | 直接提示，不会创建 socket |
| 服务器中途停止 | 服务器无从通知时客户端只能干等 | stop() 前广播 DISCONNECT，客户端收到即断开并恢复待加入态 |
| 猜测 ACK 丢失 | 1.2s 未确认即重发，最多 6 次 | 仍失败则合成失败 ACK，解除按钮禁用并提示 |
| 猜测被拒（非本人回合 / 超出当前有效范围 / 超出 1–1000） | ACK 携带 ackOk=false 与原因 | 日志显示原因并恢复按钮；范围外的数字客户端本地就拦下，不浪费一次往返 |
| 服务器端口被占用 | start() 抛 IllegalStateException | 界面恢复为“未启动”，提示 `lsof -i UDP:<端口>` |
| 服务器启动过程中任何其他异常 | 兜底 catch | 界面一律恢复，不会停在“启动中…” |

**会话隔离**：每次新建/关闭连接都会递增会话号，旧连接的迟到报文（例如超时之后才到达的
JOIN_OK）会被直接丢弃，避免出现“界面显示已加入、实际却无法操作”的错乱状态。

## 多线程模型（服务器）

| 线程 | 职责 |
|------|------|
| 主接收线程 | 循环 `socket.receive()` 收包，反序列化后提交工作线程池，自身不阻塞在业务上 |
| 工作线程池（8） | 并发处理客户端请求（解析、校验、应答） |
| 清理线程（janitor） | 周期性踢除心跳超时的掉线玩家 |
| 界面 EDT | 服务器通过 Listener 回调日志/快照，GUI 经 `invokeLater` 切回 EDT 刷新 |

所有状态变更（JOIN/LEAVE/GUESS/开始新一局/超时清理）都在 `synchronized` 临界区内串行执行，
底层 `GameEngine` 全方法 `synchronized`，双重保证线程安全；发送统一加锁串行化。

## 编译与运行

### 一键脚本（推荐）
```bash
python3 run.py            # 编译全部实验并进入菜单
```
菜单编号（17–20）：

| 编号 | 程序 | 说明 |
|------|------|------|
| 17 | BombGameServerGUI | 服务器控制台（图形界面，端口 9900，启动即自动开服）※ 需在 IDEA 中运行 |
| 18 | BombGameServer | 服务器（命令行版，日志输出到终端，调试用） |
| 19 | BombGameClient | 客户端（图形界面；多开几个窗口即多玩家）※ 需在 IDEA 中运行 |
| 20 | GameIntegrationTest | UDP 端到端集成测试（自动） |

> GUI 目标（17 / 19）仍列在菜单里，但它们依赖 IDEA 的表单编译器；从 `run.py` 直接启动会给出提示。
> 推荐做法：在 IDEA 中运行 `BombGameServerGUI`，再运行多个 `BombGameClient` 实例。

**对局流程**：启动服务器控制台 → 启动若干个客户端（填昵称后点【加入游戏】）→
服务器点【开始新一局】→ 各客户端按回合提示输入数字点【猜！】→ 命中炸弹者淘汰 →
剩最后一人时服务器宣布赢家并显示统计 → 可再点【开始新一局】战下一轮。

### 手动编译运行
```bash
cd t1
javac -encoding UTF-8 -d ../outs/manual $(find . -name '*.java')
java -cp ../outs/manual BombGameServer       # 命令行版服务器
# GUI（BombGameServerGUI / BombGameClient）依赖 IDEA 表单编译器，请在 IDEA 中运行
```

### 测试
```bash
python3 run.py --test                        # JUnit：GameEngineTest 13 项 + 既有实验测试
python3 run.py 20                            # 集成测试：7 场景 × UDP/TCP 两种传输
```

## 测试结果

```
GameEngineTest（JUnit 5，13 项全部通过）：
- 回合轮转 / 太大太小反馈与范围收窄 / 命中淘汰与赢家判定 / 猜测计数（含命中那次）
- 炸弹对局中保密、结束才公开 / 非法猜测拒绝（超出 1–1000、超出当前有效范围、非回合、不在游戏中、非对局中）
- 加入规则（空昵称、对局中同名、大堂重连）/ 开始规则（<2 人、重复开始）
- 退出规则（大堂移出、对局判负、退出当前猜测者回合顺延）/ 多局重置 / 范围单调且含炸弹

GameIntegrationTest（真实端到端，UDP 与 TCP 各跑一遍，各 31 项断言全部通过）：
- 三人完整对局：加入→开局→按回合二分猜测→淘汰→决出赢家；最终统计正确；
  对局进行中所有广播快照均未泄露炸弹
- 回合外猜测被拒（GUESS_ACK ackOk=false，原因“还没轮到你猜测”）
- 超出当前有效范围的猜测被拒（原因“超出当前有效范围（251–1000）”，不再回复太大/太小）
- 重复报文（重发）只执行一次（seq 去重，猜测次数不重复累计）
- 心跳超时掉线自动清理
- 对局中主动退出 → 剩余玩家立即获胜并收到 GAME_OVER
- 坏路径：端口被占用时 start() 抛 IllegalStateException；服务器未启动时客户端收发不崩
- 服务器停止时主动广播 DISCONNECT，在线客户端不会卡在“已加入”
```

## 边实验边思考

### 1. 本游戏为什么适合 UDP？
回合制猜数字报文小、频次低、实时性要求高；UDP 无连接开销小、保留报文边界，
一个 GUESS 就是一个完整语义单元，无需像 TCP 那样自行处理粘包/拆包。
代价是不可靠——本实验用“ACK + 超时重发 + seq 去重 + 心跳”在应用层补齐了关键语义，
这正是 UDP 编程的典型工程实践（类似 DNS/游戏同步的做法）。

### 2. 为什么服务器要“接收线程 + 工作线程池 + synchronized 临界区”？
接收线程只负责收包转交，保证 socket 缓冲区及时排空、不丢包；工作线程池并发处理
各客户端请求（解析、校验可并行）；而游戏状态是强一致的共享资源，所有变更收敛到
临界区串行执行（GameEngine 全方法 synchronized），既发挥多线程吞吐，又杜绝
“两人同时猜”“重复报文并发执行”之类的竞态。

### 3. seq 去重为什么放在服务器而不是只靠客户端？
重发可能因 ACK 丢失而发生，服务器是“只执行一次”语义的唯一裁判：按玩家维护
最近已处理序号，`seq <= last` 的报文只补 ACK 不执行。客户端无法替服务器做这个决定。

### 4. 状态快照为什么不直接发“太大/太小”字符串了事？
广播结构化快照（阶段、回合、玩家列表、当前回合、公开范围、最近一次猜测）让客户端
任何时刻都能完整重建界面（丢包后发 STATE_REQUEST 即可对齐），日志与范围显示器
也都有数据源；字符串只能做一次性提示，无法支撑“同步所有客户端当前游戏状态”的要求。

## 评分点对照

| 评分项 | 本实现 |
|--------|--------|
| UDP 通信模块（15） | DatagramSocket 无连接收发、Serializable 报文协议、ACK/重发/去重/心跳，保留报文边界 |
| 游戏逻辑实现（30） | GameEngine 纯逻辑类：回合制、淘汰、赢家、统计、范围推算、多局；13 项 JUnit + 31×2 项集成断言 |
| 功能完成结果正确（15） | run.py 一键运行；集成测试验证端到端正确性；界面截图佐证 |
| 图形界面（25） | IDEA 设计器 .form 绑定（单一布局源，预览即最终效果）；深夜街机主题、渐变标题栏、玩家卡片、范围显示器、彩色日志 |
| 代码规范性（15） | util/ui/tests 分包、中文 Javadoc、线程模型文档、协议表、本文档 |
