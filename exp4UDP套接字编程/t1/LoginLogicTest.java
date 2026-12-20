import java.net.*;

/**
 * 登录逻辑验证（无界面）：
 * 1. 服务器在线 -> start() 成功，getLastError() 为 null
 * 2. 服务器不在线 -> start() 在超时后失败（不永久阻塞），getLastError() 有明确原因
 */
public class LoginLogicTest {
    public static void main(String[] args) throws Exception {
        int passed = 0, failed = 0;

        // 场景1：服务器在线
        ChatServer server = new ChatServer(19911);
        Thread st = new Thread(server::start);
        st.setDaemon(true);
        st.start();
        server.awaitStarted(5000); // 确定性等待服务器就绪，避免固定 sleep 的竞态

        ChatClient ok = new ChatClient("localhost", 19911, "login_ok_user");
        long t0 = System.currentTimeMillis();
        boolean okResult = ok.start("pwd");
        long elapsed = System.currentTimeMillis() - t0;
        if (okResult && ok.getLastError() == null && elapsed < 3000) {
            System.out.println("[PASS] 服务器在线：登录成功，耗时 " + elapsed + "ms");
            passed++;
        } else {
            System.out.println("[FAIL] 服务器在线：登录应成功 result=" + okResult + " err=" + ok.getLastError());
            failed++;
        }
        ok.stop();

        // 场景2：服务器不在线（端口无服务）—— 应在超时后返回，而非永久阻塞
        ChatClient dead = new ChatClient("localhost", 19912, "login_dead_user");
        t0 = System.currentTimeMillis();
        boolean deadResult = dead.start("pwd");
        elapsed = System.currentTimeMillis() - t0;
        // 超时上限 5000ms，允许一定余量；关键是不能永久阻塞、要有错误原因
        if (!deadResult && dead.getLastError() != null && elapsed < 12000) {
            System.out.println("[PASS] 服务器不在线：登录在 " + elapsed + "ms 后失败，原因=" + dead.getLastError());
            passed++;
        } else {
            System.out.println("[FAIL] 服务器不在线：result=" + deadResult + " elapsed=" + elapsed + "ms err=" + dead.getLastError());
            failed++;
        }

        server.stop();
        System.out.println("通过: " + passed + "  失败: " + failed);
        System.exit(failed == 0 ? 0 : 1);
    }
}
