import javax.swing.*;
import java.io.*;
import java.net.*;
import java.util.List;

/**
 * 实验二：TCP协议Socket编程（一客户一线程）
 * 使用SwingWorker<T,V>替代Thread类定义ClientThread类
 *
 * SwingWorker<T,V>类是一个泛型类：
 * - T: doInBackground()方法的返回值类型，也是get()方法的返回类型
 * - V: publish()和process()方法中使用的中间数据类型
 *
 * 通过将用户界面线程与后台任务线程分离，有效提升界面线程的交互体验
 */
public class ClientThread extends SwingWorker<List<String>, String> {
    private Socket toClientSocket;
    private int clientCounts;  // 消息发送条数
    private final DataOutputStream outStream;
    private final DataInputStream inStream;
    private final JTextArea logArea; // 日志显示区域

    /**
     * 构造函数
     * @param toClientSocket 客户端Socket
     * @param clientCounts 消息发送条数
     * @param logArea 日志显示区域（可选）
     * @throws IOException 当输入输出流初始化失败时抛出，由调用方决定如何处理
     */
    public ClientThread(Socket toClientSocket, int clientCounts, JTextArea logArea) throws IOException {
        this.toClientSocket = toClientSocket;
        this.clientCounts = clientCounts;
        this.logArea = logArea;
        // 不再吞掉 IOException：初始化失败必须让调用方感知
        this.outStream = new DataOutputStream(toClientSocket.getOutputStream());
        this.inStream = new DataInputStream(toClientSocket.getInputStream());
    }

    public ClientThread(Socket toClientSocket, int clientCounts) throws IOException {
        this(toClientSocket, clientCounts, null);
    }

    /**
     * 后台执行方法 - 在后台线程中执行
     * 向服务器批量发送消息，并接收服务器返回的消息
     */
    @Override
    protected List<String> doInBackground() throws Exception {
        List<String> results = new java.util.ArrayList<>();

        for (int i = 0; i < clientCounts; i++) {
            // 检查是否被取消
            if (isCancelled()) {
                break;
            }

            String message = "Message-" + i + "-" + System.currentTimeMillis();

            try {
                // 向服务器发送消息
                outStream.writeUTF(message);
                outStream.flush();

                // 从服务器接收ECHO消息
                String echo = inStream.readUTF();

                // 发布中间结果（在process()中处理）
                publish("已发送: " + message + " | 收到: " + echo);

                // 添加到最终结果列表
                results.add(echo);
            } catch (IOException e) {
                // 单条消息失败不应中断整个任务：记录并终止循环。
                // EOFException 的 getMessage() 往往为 null，这里给出可读的错误描述。
                String reason = (e.getMessage() == null || e.getMessage().isBlank())
                        ? e.getClass().getSimpleName()
                        : e.getMessage();
                publish("通信中断，已发送 " + results.size() + " 条后失败: " + reason);
                break;
            }

            // 消息之间间隔10ms；响应取消中断
            try {
                Thread.sleep(10);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        return results;
    }

    /**
     * 处理中间结果 - 在Event Dispatch Thread (EDT)中执行
     * 用于更新界面
     */
    @Override
    protected void process(List<String> chunks) {
        for (String text : chunks) {
            if (logArea != null) {
                logArea.append(text + "\n");
            } else {
                System.out.println(text);
            }
        }
    }

    /**
     * 任务完成时的回调 - 在EDT中执行
     */
    @Override
    protected void done() {
        try {
            if (isCancelled()) {
                if (logArea != null) {
                    logArea.append("任务已取消\n");
                } else {
                    System.out.println("任务已取消");
                }
            } else {
                List<String> results = get();
                String msg = "任务完成，共发送 " + results.size() + " 条消息\n";
                if (logArea != null) {
                    logArea.append(msg);
                } else {
                    System.out.print(msg);
                }
            }
        } catch (Exception e) {
            if (logArea != null) {
                logArea.append("任务异常: " + e.getMessage() + "\n");
            } else {
                System.out.println("任务异常: " + e.getMessage());
            }
        }
    }
}
