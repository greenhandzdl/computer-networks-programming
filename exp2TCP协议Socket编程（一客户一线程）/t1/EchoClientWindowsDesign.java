import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.util.List;

public class EchoClientWindowsDesign {
    private JPanel EchoClientWindows;
    private JPanel Tele;
    private JPanel Message;
    private JLabel TeleLabel;
    private JScrollPane EchoMessage;
    private JTextArea EchoMessageArea;
    private JLabel EchoLabel;
    private JPanel InputArea;
    private JButton ConBtn;
    private JTextField HostInput;
    private JTextField PortInput;
    private JButton MsgBtn;
    private JTextField MsgNumInput;
    private JTextField MsgInput;
    private JLabel HostLabel;
    private JLabel PortLabel;
    private JLabel MsgNumLabel;
    private JLabel MsgLabel;
    private JProgressBar EchoMessageProcess;

    private SwingWorker<String, UiUpdate> currentWorker = null;

    private static class UiUpdate {
        final String log;
        final Integer progress;

        UiUpdate(String log, Integer progress) {
            this.log = log;
            this.progress = progress;
        }
    }

    private static class ConnectionManager implements AutoCloseable {
        private static final ConnectionManager INSTANCE = new ConnectionManager();
        private Socket socket;
        private DataOutputStream out;
        private DataInputStream in;
        private volatile String lastError;

        private ConnectionManager() {
            Runtime.getRuntime().addShutdownHook(new Thread(this::close));
        }

        public static ConnectionManager getInstance() {
            return INSTANCE;
        }

        public synchronized boolean connect(String host, int port) {
            try {
                close();
                socket = new Socket(host, port);
                out = new DataOutputStream(socket.getOutputStream());
                in = new DataInputStream(socket.getInputStream());
                lastError = null;
                return true;
            } catch (IOException | RuntimeException e) {
                close();
                lastError = e.getMessage();
                e.printStackTrace();
                return false;
            }
        }

        public synchronized String sendAndReceive(String message) {
            try {
                out.writeUTF(message);
                out.flush();
                return in.readUTF();
            } catch (IOException e) {
                lastError = e.getMessage();
                // 修复资源泄漏：通信失败时清理 socket 与流，而不是仅置 null
                close();
                return null;
            }
        }

        public boolean isConnected() {
            return socket != null && socket.isConnected() && !socket.isClosed();
        }

        @Override
        public void close() {
            if (in != null) { try { in.close(); } catch (IOException e) {} in = null; }
            if (out != null) { try { out.close(); } catch (IOException e) {} out = null; }
            if (socket != null) { try { socket.close(); } catch (IOException e) {} socket = null; }
        }
    }

    public EchoClientWindowsDesign() {

        ConBtn.addActionListener(e -> {
            ConBtn.setEnabled(false);

            if (ConnectionManager.getInstance().isConnected()) {
                ConBtn.setText("断开中...");
                ConnectionManager.getInstance().close();
                ConBtn.setText("连接服务器");
                ConBtn.setEnabled(true);
                appendMessage("已断开连接\n");
                return;
            }

            String host = HostInput.getText().trim();
            String portStr = PortInput.getText().trim();
            if (host.isEmpty() || portStr.isEmpty()) {
                JOptionPane.showMessageDialog(EchoClientWindows, "请输入服务器地址和端口", "输入错误", JOptionPane.ERROR_MESSAGE);
                ConBtn.setEnabled(true);
                return;
            }

            int port;
            try {
                port = Integer.parseInt(portStr);
            } catch (NumberFormatException ex) {
                JOptionPane.showMessageDialog(EchoClientWindows, "端口号必须是数字", "输入错误", JOptionPane.ERROR_MESSAGE);
                ConBtn.setEnabled(true);
                return;
            }

            ConBtn.setText("连接中...");
            SwingWorker<Boolean, Void> connectWorker = new SwingWorker<>() {
                @Override
                protected Boolean doInBackground() {
                    return ConnectionManager.getInstance().connect(host, port);
                }

                @Override
                protected void done() {
                    boolean ok = false;
                    try { ok = get(); } catch (Exception ex) { ok = false; }

                    if (ok) {
                        ConBtn.setText("断开连接");
                        appendMessage("连接成功：" + host + ":" + port + "\n");
                    } else {
                        ConBtn.setText("连接服务器");
                        JOptionPane.showMessageDialog(EchoClientWindows,
                                "连接失败：" + ConnectionManager.getInstance().lastError,
                                "连接错误", JOptionPane.ERROR_MESSAGE);
                    }
                    ConBtn.setEnabled(true);
                }
            };
            connectWorker.execute();
        });

        MsgBtn.addActionListener(e -> {
            if ("停止发言".equals(MsgBtn.getText())) {
                if (currentWorker != null && !currentWorker.isDone()) {
                    currentWorker.cancel(true); // 触发后台 isCancelled() 为 true
                }
                MsgBtn.setEnabled(false);
                MsgBtn.setText("正在停止...");
                return;
            }

            if (!ConnectionManager.getInstance().isConnected()) {
                JOptionPane.showMessageDialog(EchoClientWindows, "请先连接服务器", "未连接", JOptionPane.WARNING_MESSAGE);
                return;
            }

            String message = MsgInput.getText().trim();
            String numStr = MsgNumInput.getText().trim();
            if (message.isEmpty()) {
                JOptionPane.showMessageDialog(EchoClientWindows, "请输入消息内容", "输入错误", JOptionPane.ERROR_MESSAGE);
                return;
            }

            int count;
            try {
                count = Integer.parseInt(numStr);
                if (count <= 0) throw new NumberFormatException();
            } catch (NumberFormatException ex) {
                JOptionPane.showMessageDialog(EchoClientWindows, "发送次数必须是正整数", "输入错误", JOptionPane.ERROR_MESSAGE);
                return;
            }

            EchoMessageProcess.setMaximum(count);
            EchoMessageProcess.setValue(0);
            EchoMessageProcess.setVisible(true);
            MsgBtn.setText("停止发言");
            MsgBtn.setEnabled(true);

            currentWorker = new SwingWorker<String, UiUpdate>() {

                @Override
                protected String doInBackground() {
                    ConnectionManager cm = ConnectionManager.getInstance();
                    int sentCount = 0;
                    String errorMsg = null;
                    boolean interrupted = false;

                    try {
                        for (int i = 1; i <= count; i++) {
                            if (isCancelled()) {
                                interrupted = true;
                                errorMsg = "用户主动停止";
                                sentCount = i - 1;
                                publish(new UiUpdate("第 " + i + " 次发送被手动停止\n", null));
                                break;
                            }

                            String echo = cm.sendAndReceive(message);
                            if (echo == null) {
                                interrupted = true;
                                errorMsg = "Socket连接中断";
                                sentCount = i - 1;
                                publish(new UiUpdate("第 " + i + " 次连接中断，停止发送\n", null));
                                break;
                            }

                            publish(new UiUpdate("第 " + i + " 次 发送: " + message + " | Echo: " + echo + "\n", i));
                            sentCount = i;
                        }
                    } catch (Exception ex) {
                        interrupted = true;
                        errorMsg = ex.getMessage() != null ? ex.getMessage() : "未知异常";
                    }

                    if (interrupted) {
                        return "INTERRUPTED:" + sentCount + ":" + count + ":" + errorMsg;
                    } else {
                        return "SUCCESS:" + count;
                    }
                }

                @Override
                protected void process(List<UiUpdate> chunks) {
                    StringBuilder logBuilder = new StringBuilder();
                    Integer latestProgress = null;

                    for (UiUpdate update : chunks) {
                        if (update.log != null) {
                            logBuilder.append(update.log);
                        }
                        if (update.progress != null) {
                            latestProgress = update.progress;
                        }
                    }

                    if (logBuilder.length() > 0) {
                        appendMessage(logBuilder.toString());
                    }
                    if (latestProgress != null) {
                        EchoMessageProcess.setValue(latestProgress);
                    }
                }

                @Override
                protected void done() {
                    // 1. 恢复 UI 状态
                    MsgBtn.setEnabled(true);
                    MsgBtn.setText("发言");
                    currentWorker = null;

                    try {
                        String result = get();
                        if (result != null && result.startsWith("INTERRUPTED")) {
                            String[] parts = result.split(":", 4);
                            if (parts.length >= 4) {
                                int doneCount = Integer.parseInt(parts[1]);
                                int totalCount = Integer.parseInt(parts[2]);
                                String err = parts[3];

                                appendMessage("发送中断，已完成 " + doneCount + " / " + totalCount + " 次\n");

                                if (!"用户主动停止".equals(err)) {
                                    JOptionPane.showMessageDialog(EchoClientWindows,
                                            "发送过程中连接中断：" + err, "连接中断", JOptionPane.ERROR_MESSAGE);
                                }
                            }
                        } else {
                            appendMessage("发送完成，共 " + count + " 次\n");
                        }
                    } catch (Exception e) {
                        appendMessage("任务执行发生严重错误: " + e.getMessage() + "\n");
                    }
                }
            };

            currentWorker.execute();
        });
    }

    private void appendMessage(String msg) {
        int maxLength = 50000;
        if (EchoMessageArea.getDocument().getLength() > maxLength) {
            try {
                EchoMessageArea.getDocument().remove(0, maxLength / 2);
            } catch (Exception ex) {
                ex.printStackTrace();
            }
        }

        EchoMessageArea.append(msg);
        EchoMessageArea.setCaretPosition(EchoMessageArea.getDocument().getLength());
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception e) {
                e.printStackTrace();
            }

            EchoClientWindowsDesign design = new EchoClientWindowsDesign();
            JFrame frame = new JFrame("Echo客户端");

            frame.setContentPane(design.EchoClientWindows);
            frame.setMinimumSize(new Dimension(720, 300));
            frame.setPreferredSize(new Dimension(800, 600));
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.pack();
            frame.setLocationRelativeTo(null);
            frame.setVisible(true);
        });
    }
}