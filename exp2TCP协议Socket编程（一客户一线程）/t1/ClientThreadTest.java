import java.io.*;
import java.net.*;
import java.util.List;

/**
 * 实验二：TCP协议Socket编程（一客户一线程）
 * 命令行测试客户端 - 不使用GUI，测试SwingWorker的性能
 */
public class ClientThreadTest {
    public static void main(String[] args) {
        if (args.length < 3) {
            System.out.println("用法: java ClientThreadTest <服务器地址> <端口> <消息条数>");
            System.out.println("示例: java ClientThreadTest localhost 8888 1000");
            return;
        }

        String server = args[0];
        int port;
        int count;
        try {
            port = Integer.parseInt(args[1]);
            count = Integer.parseInt(args[2]);
        } catch (NumberFormatException e) {
            System.out.println("端口和消息条数必须是数字");
            return;
        }

        try (Socket socket = new Socket(server, port)) {
            System.out.println("已连接到 " + server + ":" + port);

            // 创建SwingWorker任务（在命令行模式下也使用SwingWorker）
            // 构造函数现在会抛出 IOException，需显式处理
            ClientThread worker = new ClientThread(socket, count);

            // 启动任务
            long startTime = System.currentTimeMillis();
            worker.execute();

            // 等待任务完成
            List<String> results = worker.get();
            long endTime = System.currentTimeMillis();

            System.out.println("任务完成！");
            System.out.println("发送消息条数: " + results.size());
            System.out.println("耗时: " + (endTime - startTime) + " ms");
        } catch (IOException e) {
            System.err.println("网络或IO异常: " + e.getMessage());
        } catch (Exception e) {
            System.err.println("任务异常: " + e);
        }
    }
}
