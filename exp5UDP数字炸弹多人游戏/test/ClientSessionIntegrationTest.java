import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import utils.client.ClientSession;
import utils.protocol.GameSnapshot;
import utils.protocol.RoomInfo;
import utils.tcp.TcpClientTransport;
import utils.udp.UdpClientTransport;

/**
 * ClientSession 对着真实服务器的端到端测试（UDP、TCP 各跑一遍，逻辑代码完全相同）。
 *
 * 走的就是界面上那条主路径，只是把 Swing 换成了记录事件的 Recorder：
 *   房主连接 → 建房 → 后来者连接（必须能看到房主先前开的房间）→ 加入 →
 *   人数够了服务器自动开局（不点任何“开始”）→ 按回合二分猜测直到炸弹被命中 →
 *   双方看到同一结局 → 退出对局（连接彻底关闭、状态清空）→ 重新连接仍能正常用。
 *
 * 之所以另立一个类：ClientSessionTest 用假传输层逐分支精确断言；这里验证真实 socket、
 * 真实 RoomManager/GameRoom 与看门狗、线程切换配合起来没有“单测都过、一连就废”的缝。
 */
@DisplayName("客户端逻辑 ClientSession × 真实服务器（端到端）")
class ClientSessionIntegrationTest {

    @AfterAll
    static void restoreProtocol() {
        configure.PROTOCOL = configure.Protocol.UDP;
    }

    @Test
    @DisplayName("UDP：后来者能看到已有房间，加入后自动开局打到结算，退出后连接与界面状态彻底恢复")
    void endToEndUdp() throws Exception {
        runEndToEnd(configure.Protocol.UDP);
    }

    @Test
    @DisplayName("TCP：同一套客户端逻辑换传输层不改变任何行为")
    void endToEndTcp() throws Exception {
        runEndToEnd(configure.Protocol.TCP);
    }

    // ==================== 主流程 ====================

    private void runEndToEnd(configure.Protocol protocol) throws Exception {
        configure.Protocol old = configure.PROTOCOL;
        configure.PROTOCOL = protocol;
        BombGameServer server = null;
        ClientSession host = null;
        ClientSession guest = null;
        try {
            // 端口 0 = 自动分配；autoStartMs=800 让“人数够了自动开局”真实发生（测试从不手动开局）；
            // 单人房宽限给极大值，避免退出测试时房间被提前回收影响断言。
            server = new BombGameServer(0, 45000L, 800L, Long.MAX_VALUE / 4);
            final BombGameServer srv = server;
            Thread serverThread = new Thread(srv::start, "client-session-it-server");
            serverThread.setDaemon(true);
            serverThread.start();
            assertTrue(server.awaitStarted(5000), "真实服务器应能在随机端口启动");
            final int port = server.getBoundPort();

            // ---- 房主：连接 → 大厅拿到列表 → 开房 ----
            Recorder hostLog = new Recorder();
            host = newClient(hostLog);
            final ClientSession h = host;
            host.connect("房主", "127.0.0.1", String.valueOf(port));
            await("房主进入大厅", 3000, () -> h.status() == ClientSession.Status.LOBBY);
            await("房主收到第一份房间列表", 3000, () -> hostLog.roomsUpdates.get() > 0);
            host.createRoom("合作房");
            await("房主建房成功进入房间", 3000, () -> h.status() == ClientSession.Status.IN_ROOM);
            final String roomId = host.roomId();
            assertNotNull(roomId, "JOIN_OK 应带回房间号");
            assertEquals(ClientSession.LogKind.JOIN, hostLog.kinds.get(hostLog.kinds.size() - 1));

            // ---- 后来者：连接 → 大厅必须能看到房主先前开的房间 ----
            Recorder guestLog = new Recorder();
            guest = newClient(guestLog);
            final ClientSession g = guest;
            guest.connect("后来者", "127.0.0.1", String.valueOf(port));
            await("后来者进入大厅", 3000, () -> g.status() == ClientSession.Status.LOBBY);
            await("后来者收到房间列表且包含房主先前开的房间", 3000,
                    () -> guestLog.rooms.stream().anyMatch(r -> roomId.equals(r.getId())));
            RoomInfo shown = guestLog.rooms.stream().filter(r -> roomId.equals(r.getId())).findFirst().orElse(null);
            assertNotNull(shown);
            assertEquals("合作房", shown.getName());
            assertEquals(1, shown.getPlayerCount());
            assertTrue(shown.isJoinable(), "等人阶段的房间应该可以加入");

            guest.joinRoom(roomId);
            await("后来者加入房间", 3000, () -> g.status() == ClientSession.Status.IN_ROOM);
            assertEquals(roomId, guest.roomId());

            // ---- 没有人点“开始”：服务器人数够了自动倒计时开局 ----
            await("服务器自动开局（双方都看到 PLAYING）", 6000, () -> isPlaying(h) && isPlaying(g));

            // ---- 轮到谁谁二分猜，直到炸弹被命中、服务器宣布赢家 ----
            long deadline = System.currentTimeMillis() + 15000;
            int guesses = 0;
            while (System.currentTimeMillis() < deadline && !isOver(h) && !isOver(g) && guesses < 30) {
                GameSnapshot s = h.snapshot();
                if (s == null || s.getPhase() != GameSnapshot.Phase.PLAYING) {
                    Thread.sleep(10);
                    continue;
                }
                final String turn = s.getCurrentPlayer();
                final ClientSession actor = "房主".equals(turn) ? host
                        : ("后来者".equals(turn) ? g : null);
                if (actor == null || !actor.isGuessButtonEnabled()) {
                    Thread.sleep(10);   // 等 STATE 到达或等上一轮的 GUESS_ACK 清掉待确认
                    continue;
                }
                final int mid = (s.getLowHint() + s.getHighHint()) / 2;
                assertTrue(actor.submitGuess(String.valueOf(mid)), "轮到 " + turn + " 时应能提交范围内猜测 " + mid);
                guesses++;
                await("等待对 " + mid + " 的公开反馈", 3000, () -> {
                    GameSnapshot ns = actor.snapshot();
                    return ns != null && (ns.getPhase() == GameSnapshot.Phase.OVER
                            || !turn.equals(ns.getCurrentPlayer()));
                });
            }
            assertTrue(guesses > 0, "对局应当至少出现过一次有效猜测");
            assertTrue(isOver(h) && isOver(g), "双人对局应在有限步内结束（实际 " + guesses + " 步）");
            GameSnapshot end = h.snapshot();
            assertEquals(GameSnapshot.Phase.OVER, end.getPhase());
            assertNotNull(end.getWinner(), "结算时应公布赢家");
            assertNotNull(end.getBomb(), "结算时才公开炸弹数字");
            assertTrue("房主".equals(end.getWinner()) || "后来者".equals(end.getWinner()));
            assertEquals(end.getWinner(), g.snapshot().getWinner(), "两个客户端看到的结局一致");
            assertEquals(end.getBomb(), g.snapshot().getBomb(), "两个客户端看到的炸弹一致");

            // ---- 退出对局：客户端彻底回到“未连接”，不再保留房间/快照/可用控件 ----
            guest.leaveRoom();
            assertEquals(ClientSession.Status.IDLE, guest.status());
            assertNull(guest.snapshot());
            assertNull(guest.roomId());
            assertFalse(guest.isGuessInputEnabled());
            assertFalse(guest.isGuessButtonEnabled());
            assertFalse(guest.isInRoomControlsEnabled());

            // ---- 退出后还能重新连上，并重新看到房间列表（连接没有半死不活） ----
            Recorder againLog = new Recorder();
            ClientSession again = newClient(againLog);
            try {
                again.connect("后来者", "127.0.0.1", String.valueOf(port));
                await("退出后重新连接能再次进入大厅", 3000, () -> again.status() == ClientSession.Status.LOBBY);
                await("退出后重新连接能再次收到房间列表", 3000, () -> againLog.roomsUpdates.get() > 0);
                await("重新连接后能看到仍在的房间", 3000,
                        () -> againLog.rooms.stream().anyMatch(r -> roomId.equals(r.getId())));
                assertTrue(again.isGuessInputEnabled() == false, "重新进大厅还没进房，不能猜");
            } finally {
                again.shutdown();
            }
        } finally {
            if (guest != null) {
                guest.shutdown();
            }
            if (host != null) {
                host.shutdown();
            }
            if (server != null) {
                server.stop();
            }
            configure.PROTOCOL = old;
        }
    }

    // ==================== 小工具 ====================

    private static ClientSession newClient(Recorder recorder) {
        return new ClientSession((host, port) -> configure.PROTOCOL == configure.Protocol.TCP
                ? new TcpClientTransport(host, port)
                : new UdpClientTransport(host, port),
                configure.protocolName(), configure.RULES, recorder);
    }

    private static boolean isPlaying(ClientSession s) {
        GameSnapshot snap = s.snapshot();
        return snap != null && snap.getPhase() == GameSnapshot.Phase.PLAYING;
    }

    private static boolean isOver(ClientSession s) {
        GameSnapshot snap = s.snapshot();
        return snap != null && snap.getPhase() == GameSnapshot.Phase.OVER;
    }

    private static void await(String what, long timeoutMs, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(15);
        }
        assertTrue(condition.getAsBoolean(), "等待超时：" + what);
    }

    /** 代替界面的监听器：只把事件记下来，测试轮询状态判断“最终有没有到” */
    private static final class Recorder implements ClientSession.Listener {
        final AtomicInteger statusChanges = new AtomicInteger();
        final AtomicInteger roomsUpdates = new AtomicInteger();
        final List<String> logs = new CopyOnWriteArrayList<>();
        final List<ClientSession.LogKind> kinds = new CopyOnWriteArrayList<>();
        final List<String> notices = new CopyOnWriteArrayList<>();
        final AtomicInteger roomActions = new AtomicInteger();
        volatile List<RoomInfo> rooms = List.of();

        @Override public void onStatusChanged() { statusChanges.incrementAndGet(); }

        @Override public void onRooms(List<RoomInfo> rooms) {
            this.rooms = rooms;
            roomsUpdates.incrementAndGet();
        }

        @Override public void onLog(ClientSession.LogKind kind, String text) {
            kinds.add(kind);
            logs.add(text);
        }

        @Override public void onNotice(String title, String message, boolean warning) {
            notices.add(title + ": " + message);
        }

        @Override public void onRoomAction(String message, boolean error) { roomActions.incrementAndGet(); }
    }
}
