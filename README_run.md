# run.py —— 一键编译 + 菜单运行脚本

## 功能
1. 把所有实验（exp1~exp4）的 Java 源码编译到 ./outs 目录（每个实验一个子包，避免类重名冲突）
2. 显示交互菜单，选择要运行的程序
3. 支持一次选择多个一起运行
4. 编译并运行 JUnit 5 测试（各实验 test/ 目录下的测试源码）

## 用法

\`\`\`bash
python3 run.py              # 编译全部并进入菜单
python3 run.py -n           # 跳过编译，直接进菜单（outs 已存在时）
python3 run.py 2 3          # 编译后直接运行 2 号(服务器) 和 3 号(客户端)
python3 run.py 1,3,5        # 逗号分隔
python3 run.py 2-5          # 范围
python3 run.py all          # 运行全部
python3 run.py --test       # 编译并运行全部测试（JUnit 5）
\`\`\`

## 运行规则
- 服务器 / 图形界面程序 → **后台**运行，输出写入 ./outs/logs/<类名>.log
- 命令行 / 交互式程序 → **前台**运行，退出后自动继续下一个
- 先启动的服务器会等 1 秒再跑前台客户端，保证端口就绪

## 菜单命令
| 命令 | 作用 |
|------|------|
| 编号（可多个/范围/all） | 运行对应程序 |
| q | 退出 |
| c | 重新编译 |
| l | 查看后台进程 |
| k | 停止全部后台进程 |
| t | 编译并运行测试（JUnit 5） |

后台进程 PID 记录在 outs/logs/bg.pids，也可用 \`kill <PID>\` 单独停止。

## 常用组合示例
| 实验 | 输入 | 效果 |
|------|------|------|
| 实验一 第3题 | \`2 3\` | SimpleServer(后台) + SimpleClient(前台) |
| 实验一 第2题 | \`4 5\` | 多客户并发服务器 + 压测客户端 |
| 实验二 | \`6 8\` | EchoServer(后台) + 批量压测(前台) |
| 实验四 | \`12 15\` | ChatServer(后台) + 并发压测(前台) |
| 实验三 | \`9\` 或 \`10 11\` | 线程池服务器(后台) + GUI 客户端 |
| 实验五 | \`18\` | 数字炸弹服务器（命令行版，端口 9900） |
| 实验五 | \`17\` / \`19\` | 数字炸弹 GUI（服务器 / 客户端）——依赖 IDEA 表单编译器，请在 IDEA 中运行 |
| 实验五 | \`20\` | 数字炸弹 UDP 对局集成测试（自动） |

## 说明
- exp3 目录名含双引号，脚本已正确处理
- 各实验独立编译到 outs/expN，互不影响


## 测试

各实验的测试源码放在该实验目录下的 test/ 子目录，基于 JUnit 5。

~~~bash
# 一键编译主源码 + 测试源码并运行全部测试
python3 run.py --test
~~~

首次运行会自动把 JUnit Platform Console Standalone jar 下载到 libs/（已加入 .gitignore，不入库）。

测试输出：

~~~
Test run finished after 4505 ms
[        13 tests found           ]
[        13 tests successful      ]
[         0 tests failed          ]
~~~

目前 exp2（一客户一线程 Echo 服务器）包含：
- EchoServerTest —— 8 个集成测试（ECHO 正确性、并发不串包、客户端断开、连接数限制、优雅关闭、端口配置、非法参数）
- ClientThreadUnitTest —— 5 个单元测试（批量发送、零条数、服务端中断降级、构造失败抛异常、取消任务）

详见 exp2TCP协议Socket编程（一客户一线程）/README.md 的“设计缺陷分析与修复”章节。

exp5（UDP 多人在线数字炸弹）包含：
- GameEngineTest —— 12 个单元测试（回合轮转、淘汰与赢家、炸弹保密、非法输入拒绝、加入/退出/多局规则）
- 另有 GameIntegrationTest（t1/tests，非 JUnit，菜单编号 20）：真实 UDP 端到端 5 场景 23 断言

## 环境要求
- JDK 21 或更高（exp2 的 EchoServer 使用虚拟线程 API）
- Python 3（运行 run.py）
- curl（首次下载 JUnit jar 用）
