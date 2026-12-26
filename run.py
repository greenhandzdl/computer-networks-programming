#!/usr/bin/env python3
# -*- coding: utf-8 -*-
#
# 计算机网络与编程实验 —— 一键编译 + 菜单运行
#
import os
import sys
import glob
import re
import subprocess
import time

ROOT = os.path.dirname(os.path.abspath(__file__))
OUTS = os.path.join(ROOT, "outs")
LOGS = os.path.join(OUTS, "logs")
PID_FILE = os.path.join(LOGS, "bg.pids")

# ---- 测试相关 ----
LIBS = os.path.join(ROOT, "libs")
JUNIT_JAR = os.path.join(LIBS, "junit-platform-console-standalone-1.10.2.jar")
JUNIT_URL = ("https://repo1.maven.org/maven2/org/junit/platform/"
             "junit-platform-console-standalone/1.10.2/"
             "junit-platform-console-standalone-1.10.2.jar")
TEST_OUT = os.path.join(OUTS, "test-classes")

# ---- 实验目录映射（目录名已扁平化）----
EXP_DIRS = {
    "exp1": "exp1TCP协议Socket编程（ECHO通信模型）",
    "exp2": "exp2TCP协议Socket编程（一客户一线程）",
    "exp3": 'exp3使用线程池模式设计"石头、剪刀、布"游戏',
    "exp4": "exp4UDP套接字编程",
    "exp5": "exp5UDP数字炸弹多人游戏",
}

# ---- 可运行目标表 ----
TARGETS = [
    ("exp1", "ServerClient",    "client-it",  "",                "实验一 第1题 ECHO通信模型"),
    ("exp1", "SocketClient",    "client",     "",                "实验一 第1题 Socket客户端（连远程）"),
    ("exp1", "SimpleServer",    "server",     "",                "实验一 第3题 端口8888 hello服务器"),
    ("exp1", "SimpleClient",    "client",     "",                "实验一 第3题 测试SimpleServer"),
    ("exp1", "Server",          "server",     "",                "实验一 第2题 多客户并发服务器（1999）"),
    ("exp1", "MemoTestClient",  "test",       "4 3",             "实验一 第2题 并发压测（需先运行 5 号）"),
    ("exp2", "EchoServer",      "server",     "",                "实验二 一客户一线程Echo服务器（8888）"),
    ("exp2", "EchoClient",      "client-gui", "",                "实验二 带界面批量发送客户端（SwingWorker）"),
    ("exp2", "ClientThreadTest","test",       "localhost 8888 100", "实验二 命令行批量压测"),
    ("exp3", "RPSServer_ignored",       "server",     "",                "实验三 线程池RPS服务器（9999）"),
    ("exp3", "RPSServerGUI",    "server-gui", "",                "实验三 线程池RPS服务器（图形界面）"),
    ("exp3", "RPSClient",       "client-gui", "",                "实验三 RPS客户端（图形界面）"),
    ("exp4", "ChatServer",      "server",     "9877",            "实验四 UDP聊天服务器"),
    ("exp4", "ChatClient",      "client-it",  "",                "实验四 UDP聊天客户端（命令行交互）"),
    ("exp4", "ChatClientGUI",   "client-gui", "",                "实验四 UDP聊天客户端（图形界面）"),
    ("exp4", "ChatStressTest",  "test",       "localhost 9877 3", "实验四 多用户并发压测"),
    ("exp5", "BombGameServerGUI", "server-gui", "",               "实验五 数字炸弹服务器（图形界面，端口9900，需IDEA运行）"),
    ("exp5", "BombGameServer",    "server",     "",               "实验五 数字炸弹服务器（命令行版，端口9900）"),
    ("exp5", "BombGameClient",    "client-gui", "",               "实验五 数字炸弹客户端（图形界面，需IDEA运行）"),
    ("exp5", "GameIntegrationTest", "test",     "",               "实验五 对局集成测试（UDP/TCP 各跑一遍）"),
    ("exp5", "GameChaosTest",       "test",     "",               "实验五 弱网/恶意报文/高负载压测（约 1 分钟）"),
]

BG_TYPES = {"server", "server-gui", "client-gui"}
FG_TYPES = {"client", "client-it", "test"}

JAVA = "java"
JAVAC = "javac"


# ============ 编译 ============
def collect_sources(exp_root):
    """收集实验目录下所有 tN 子目录中的 java 文件。
    只匹配形如 t1/t2/t3 的题目目录，避免误把 test/ 目录当作主源码。
    """
    src_files = []
    if not os.path.isdir(exp_root):
        return src_files
    for entry in sorted(os.listdir(exp_root)):
        sub = os.path.join(exp_root, entry)
        if os.path.isdir(sub) and re.fullmatch(r"t\d+", entry):
            # 递归收集 tN 下所有 .java（含 util/ 等子包）
            src_files.extend(sorted(glob.glob(os.path.join(sub, "**", "*.java"), recursive=True)))
    return src_files


def compile_one(name, exp_root):
    out_dir = os.path.join(OUTS, name)
    os.makedirs(out_dir, exist_ok=True)
    src_files = collect_sources(exp_root)
    if not src_files:
        print("  - 编译 %-4s ... 未找到源码" % name)
        return False
    log_path = os.path.join(OUTS, name + ".compile.log")
    print("  - 编译 %-4s ... " % name, end="", flush=True)
    with open(log_path, "w") as logf:
        rc = subprocess.call([JAVAC, "-encoding", "UTF-8", "-d", out_dir] + src_files,
                             stdout=logf, stderr=logf)
    if rc == 0:
        n = len(glob.glob(os.path.join(out_dir, "**", "*.class"), recursive=True))
        print("OK（%d 个 class）" % n)
        return True
    else:
        print("失败")
        try:
            with open(log_path, "r", errors="replace") as f:
                txt = f.read().rstrip()
                for ln in txt.splitlines():
                    print("      " + ln)
        except Exception:
            pass
        return False


def do_compile():
    print("=" * 50)
    print(" 正在编译全部实验到 ./outs ...")
    print("=" * 50)
    subprocess.call(["rm", "-rf", OUTS])
    os.makedirs(LOGS, exist_ok=True)
    open(PID_FILE, "w").close()
    ok = True
    for name, d in EXP_DIRS.items():
        if not compile_one(name, os.path.join(ROOT, d)):
            ok = False
    print("-" * 50)
    if ok:
        print(" 全部编译完成 OK")
    else:
        print(" 部分实验编译失败（上方为错误信息）")
    print(" 输出目录: %s" % OUTS)
    print()


# ============ 选择解析 ============
CHOICES = []
def parse_selection(sel):
    CHOICES.clear()
    sel = sel.strip().replace("\uff0c", " ").replace("\u3001", " ").replace(";", " ").replace(",", " ")
    if sel.lower() in ("all", "a"):
        return list(range(len(TARGETS)))
    for tok in sel.split():
        if "-" in tok[1:] and tok[0].isdigit():
            try:
                a, b = tok.split("-", 1)
                a, b = int(a), int(b)
                if a > b:
                    a, b = b, a
                for j in range(a, b + 1):
                    CHOICES.append(j - 1)
            except ValueError:
                print("  忽略无效范围: '%s'" % tok)
        elif tok.isdigit():
            CHOICES.append(int(tok) - 1)
        else:
            print("  忽略无效输入: '%s'" % tok)
    valid = []
    for idx in CHOICES:
        if 0 <= idx < len(TARGETS):
            if idx not in valid:
                valid.append(idx)
        else:
            print("  编号 %d 超出范围（有效 1-%d）" % (idx + 1, len(TARGETS)))
    CHOICES.clear()
    CHOICES.extend(valid)
    return CHOICES


# ============ 运行 ============
def target_field(idx, field):
    return TARGETS[idx][field]


def start_background(idx):
    exp, cls, typ, args, desc = TARGETS[idx]
    cp = os.path.join(OUTS, exp)
    logf_path = os.path.join(LOGS, cls + ".log")
    arg_list = args.split() if args else []
    print("  [后台] %-18s （%s）  日志: outs/logs/%s.log" % (cls, exp, cls))
    logf = open(logf_path, "w")
    p = subprocess.Popen([JAVA, "-cp", cp, cls] + arg_list,
                         stdout=logf, stderr=logf,
                         start_new_session=True)
    with open(PID_FILE, "a") as f:
        f.write("%d %s %s\n" % (p.pid, cls, exp))
    print("        PID=%s  停止: kill %s" % (p.pid, p.pid))
    time.sleep(0.3)


def run_foreground(idx):
    exp, cls, typ, args, desc = TARGETS[idx]
    cp = os.path.join(OUTS, exp)
    arg_list = args.split() if args else []
    print("  [前景] %s （%s）  —— 退出后自动继续下一个" % (cls, exp))
    rc = subprocess.call([JAVA, "-cp", cp, cls] + arg_list)
    print("  %s 已退出（返回码 %s）" % (cls, rc))
    print()


def run_selection(sel):
    choices = parse_selection(sel)
    if not choices:
        print("  未选择任何有效程序。")
        return
    print()
    print("  准备运行以下 %d 个程序：" % len(choices))
    for idx in choices:
        print("      %2d) %s" % (idx + 1, TARGETS[idx][1]))
    print()

    bg_started = False
    for idx in choices:
        if TARGETS[idx][2] in BG_TYPES:
            start_background(idx)
            bg_started = True
    if bg_started:
        print("  后台进程已启动，稍等 1 秒让服务器就绪...")
        time.sleep(1)

    for idx in choices:
        if TARGETS[idx][2] in FG_TYPES:
            run_foreground(idx)


# ============ 菜单 ============
def show_menu():
    print()
    print("=" * 50)
    print("  计算机网络与编程实验 —— 运行菜单")
    print("  输出目录: ./outs      日志目录: ./outs/logs")
    print("=" * 50)
    print("  %3s  %-6s %-20s %s" % ("编号", "实验", "程序", "说明"))
    print("  " + "-" * 48)
    for i, (exp, cls, typ, args, desc) in enumerate(TARGETS):
        print("  %3d  %-6s %-20s %s" % (i + 1, exp, cls, desc))
    print("  " + "-" * 48)
    print("  选择: 多个编号用空格/逗号分隔，支持范围如 2-5，或 all 全部")
    print("  特殊: q 退出  |  c 重新编译  |  t 运行测试  |  l 查看后台进程  |  k 停止全部后台")
    print("  提示: 服务器/界面程序后台运行（写日志），命令行程序前台运行")
    print("=" * 50)


def list_bg():
    print("  当前后台进程（来自 outs/logs/bg.pids）:")
    if not os.path.exists(PID_FILE) or os.path.getsize(PID_FILE) == 0:
        print("    （无）")
        return
    with open(PID_FILE, "r") as f:
        for line in f:
            parts = line.split()
            if len(parts) < 3:
                continue
            pid, cls, exp = parts[0], parts[1], parts[2]
            try:
                os.kill(int(pid), 0)
                state = "[运行中]"
            except OSError:
                state = "[已退出]"
            print("    PID=%-7s %-18s %s  %s" % (pid, cls, exp, state))


def kill_bg():
    if not os.path.exists(PID_FILE) or os.path.getsize(PID_FILE) == 0:
        print("  没有后台进程。")
        return
    print("  正在停止所有后台进程...")
    with open(PID_FILE, "r") as f:
        for line in f:
            parts = line.split()
            if len(parts) < 3:
                continue
            pid, cls = parts[0], parts[1]
            try:
                os.kill(int(pid), 15)
                print("    已停止 %s (PID %s)" % (cls, pid))
            except OSError:
                pass
    open(PID_FILE, "w").close()



# ============ 测试 ============
def ensure_junit():
    """确保 JUnit standalone jar 存在，缺失则下载"""
    if os.path.exists(JUNIT_JAR):
        return True
    print("未找到 JUnit standalone jar，正在下载...")
    os.makedirs(LIBS, exist_ok=True)
    rc = subprocess.call(["curl", "-sL", "--max-time", "180", "-o", JUNIT_JAR, JUNIT_URL])
    if rc != 0 or not os.path.exists(JUNIT_JAR):
        print("  下载失败，请手动下载后重试:")
        print("  " + JUNIT_URL)
        return False
    print("  下载完成: " + JUNIT_JAR)
    return True


def compile_tests():
    """编译所有实验目录下的 test/ 测试源码，返回 (成功数, 失败数)"""
    test_dirs = []
    for name, d in EXP_DIRS.items():
        exp_root = os.path.join(ROOT, d)
        if not os.path.isdir(exp_root):
            continue
        for entry in sorted(os.listdir(exp_root)):
            sub = os.path.join(exp_root, entry)
            if os.path.isdir(sub) and entry == "test":
                test_dirs.append((name, sub))

    if not test_dirs:
        print("  未发现测试目录")
        return 0, 0

    os.makedirs(TEST_OUT, exist_ok=True)
    # classpath 需要包含：JUnit jar + 各实验已编译的主类目录
    cp_parts = []
    if os.path.exists(JUNIT_JAR):
        cp_parts.append(JUNIT_JAR)
    for exp_name in EXP_DIRS:
        d = os.path.join(OUTS, exp_name)
        if os.path.isdir(d):
            cp_parts.append(d)
    junit_cp = os.pathsep.join(cp_parts)
    ok, fail = 0, 0
    for name, tdir in test_dirs:
        src_files = sorted(glob.glob(os.path.join(tdir, "*.java")))
        if not src_files:
            continue
        print("  - 编译测试 %-5s ... " % name, end="", flush=True)
        out_dir = os.path.join(TEST_OUT, name)
        os.makedirs(out_dir, exist_ok=True)
        log_path = os.path.join(OUTS, name + ".test-compile.log")
        with open(log_path, "w") as logf:
            rc = subprocess.call([JAVAC, "-encoding", "UTF-8", "-cp", junit_cp, "-d", out_dir] + src_files,
                                 stdout=logf, stderr=logf)
        if rc == 0:
            n = len(glob.glob(os.path.join(out_dir, "*.class")))
            print("OK（%d 个 class）" % n)
            ok += 1
        else:
            print("失败")
            with open(log_path, "r", errors="replace") as f:
                for ln in f.read().rstrip().splitlines():
                    print("      " + ln)
            fail += 1
    return ok, fail


def discover_test_classes():
    """发现已编译的测试类名（顶层类，排除内部类）"""
    classes = []
    if not os.path.isdir(TEST_OUT):
        return classes
    for root, _dirs, files in os.walk(TEST_OUT):
        for fn in files:
            if not fn.endswith(".class"):
                continue
            if "$" in fn:
                continue
            name = fn[:-len(".class")]
            if name.endswith("Test") or name.endswith("Tests"):
                classes.append(name)
    return sorted(set(classes))


def run_tests():
    """运行 JUnit 测试"""
    if not ensure_junit():
        return 1
    if not os.path.isdir(TEST_OUT):
        print("  测试尚未编译，请先执行测试编译")
        return 1

    test_classes = discover_test_classes()
    if not test_classes:
        print("  未发现测试类")
        return 1

    # 组装 classpath：测试类所在目录（TEST_OUT 的各级子目录）+ 各实验主类目录
    # 注意：javac -d <dir> 会把类放到 <dir> 下，测试类实际位于 TEST_OUT/<exp>/，
    # 因此必须把子目录本身加入 classpath，而不是 TEST_OUT 根目录。
    cp_parts = []
    for entry in sorted(os.listdir(TEST_OUT)):
        d = os.path.join(TEST_OUT, entry)
        if os.path.isdir(d):
            cp_parts.append(d)
    for name in EXP_DIRS:
        d = os.path.join(OUTS, name)
        if os.path.isdir(d):
            cp_parts.append(d)
    if not cp_parts:
        print("  测试类路径为空")
        return 1
    cp = os.pathsep.join(cp_parts)

    print("  运行 JUnit 测试: " + ", ".join(test_classes))
    cmd = [JAVA, "-jar", JUNIT_JAR, "execute",
           "--class-path", cp]
    for tc in test_classes:
        cmd += ["--select-class", tc]
    cmd += ["--details=tree", "--disable-ansi-colors"]
    return subprocess.call(cmd)


def do_test():
    """编译并运行全部测试"""
    print("=" * 50)
    print(" 测试（JUnit 5）")
    print("=" * 50)

    # 主类 class 缺失时先补编译，避免测试链接到过期/缺失的产物
    missing = [name for name in EXP_DIRS
               if not os.path.isdir(os.path.join(OUTS, name))]
    if missing:
        print("  检测到主类缺失（%s），先执行编译" % ", ".join(missing))
        do_compile()

    if not ensure_junit():
        return
    ok, fail = compile_tests()
    if fail:
        print("-" * 50)
        print(" %d 个测试源码集编译失败，跳过运行" % fail)
        print("=" * 50)
        print()
        return
    print("-" * 50)
    run_tests()
    print("=" * 50)
    print()


# ============ 主流程 ============
def main():
    argv = sys.argv[1:]
    do_comp = True
    if argv and argv[0] in ("-n", "--no-compile"):
        do_comp = False
        argv = argv[1:]

    if do_comp:
        do_compile()
    else:
        os.makedirs(LOGS, exist_ok=True)
        if not os.path.exists(PID_FILE):
            open(PID_FILE, "w").close()

    # 测试模式：必须在主源码编译之后执行，
    # 否则测试会链接到过期的 class 文件，导致编译或行为异常
    if argv and argv[0] in ("-t", "--test"):
        argv = argv[1:]
        if argv:
            run_selection(" ".join(argv))
            print()
            list_bg()
            return
        do_test()
        return

    if argv:
        run_selection(" ".join(argv))
        print()
        list_bg()
        return

    while True:
        show_menu()
        try:
            sel = input("请输入选择: ").strip()
        except (EOFError, KeyboardInterrupt):
            print()
            break
        if sel.lower() in ("q", "quit", "exit"):
            break
        elif sel.lower() == "c":
            do_compile()
        elif sel.lower() == "t":
            do_test()
        elif sel.lower() == "l":
            list_bg()
        elif sel.lower() == "k":
            kill_bg()
        elif sel == "":
            continue
        else:
            run_selection(sel)
            print()
            list_bg()

    print()
    print("退出。后台进程仍在运行（如需停止可在菜单中输入 k，或 kill PID）。")


if __name__ == "__main__":
    main()
