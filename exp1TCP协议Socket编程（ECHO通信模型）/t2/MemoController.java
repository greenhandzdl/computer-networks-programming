import java.io.*;

/**
 * 实验一：TCP协议Socket编程（ECHO通信模型）
 * 第2题：MemoController类 - 线程安全的备忘录控制器
 * 负责将用户消息追加写入Memo.txt文件
 * 使用synchronized保证多线程并发时的数据一致性
 */
public class MemoController implements AutoCloseable {
    private final Object lock = new Object();
    private BufferedWriter writer;
    private PrintWriter printWriter;

    public MemoController() {
        try {
            // 使用追加模式打开文件
            writer = new BufferedWriter(new FileWriter("Memo.txt", true));
            printWriter = new PrintWriter(writer);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    /**
     * 追加消息到Memo.txt
     * 使用synchronized确保多线程安全
     */
    public void append(String message) {
        synchronized (lock) {
            try {
                printWriter.println(message);
                printWriter.flush();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    /**
     * 关闭资源
     */
    public void close() {
        synchronized (lock) {
            try {
                if (printWriter != null) {
                    printWriter.close();
                }
                if (writer != null) {
                    writer.close();
                }
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }
}
