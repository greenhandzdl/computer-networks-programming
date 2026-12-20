package ui;

import javax.swing.*;
import java.awt.*;

/**
 * 登录对话框：收集用户名/密码/服务器/端口，在后台线程执行登录，避免卡死界面。
 * 不直接依赖 ChatClient（默认包类无法被命名包引用），实际的创建客户端、
 * 设置监听器、启动连接等工作通过 {@link Callback} 交回控制器（ChatClientGUI）完成。
 */
public class LoginDialog extends JDialog {

    public interface Callback {
        /**
         * 执行登录（在后台线程调用）。
         * @return null 表示登录成功；否则返回失败原因
         */
        String login(String user, String pwd, String host, int port);

        /** 登录成功后回调（在 EDT 调用），控制器在此显示主界面 */
        void onSuccess();
    }

    private final Callback callback;

    public LoginDialog(Callback callback) {
        this.callback = callback;
        setTitle("登录聊天室");
        setModal(true);
        setSize(340, 250);
        setLocationRelativeTo(null);
        setLayout(new GridLayout(5, 2, 8, 8));
        ((JComponent) getContentPane()).setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

        JTextField userField = new JTextField();
        JPasswordField pwdField = new JPasswordField();
        JTextField hostField = new JTextField("localhost");
        JTextField portField = new JTextField("9877");

        add(new JLabel("用户名:"));
        add(userField);
        add(new JLabel("密码:"));
        add(pwdField);
        add(new JLabel("服务器:"));
        add(hostField);
        add(new JLabel("端口:"));
        add(portField);

        JButton okButton = new JButton("登录");
        add(new JLabel());
        add(okButton);

        okButton.addActionListener(e -> {
            String user = userField.getText().trim();
            String pwd = new String(pwdField.getPassword());
            String host = hostField.getText().trim();
            int port;
            try {
                port = Integer.parseInt(portField.getText().trim());
            } catch (NumberFormatException ex) {
                JOptionPane.showMessageDialog(this, "端口必须是数字", "输入错误", JOptionPane.ERROR_MESSAGE);
                return;
            }
            if (user.isEmpty() || pwd.isEmpty()) {
                JOptionPane.showMessageDialog(this, "用户名和密码不能为空", "提示", JOptionPane.WARNING_MESSAGE);
                return;
            }

            okButton.setEnabled(false);
            okButton.setText("登录中...");
            new Thread(() -> {
                String error = callback.login(user, pwd, host, port);
                SwingUtilities.invokeLater(() -> {
                    if (error == null) {
                        dispose();
                        callback.onSuccess();
                    } else {
                        okButton.setEnabled(true);
                        okButton.setText("登录");
                        JOptionPane.showMessageDialog(this,
                                "登录失败：" + error + "（请确认服务器已启动、地址与端口正确、用户名未被其他客户端占用）",
                                "登录失败", JOptionPane.ERROR_MESSAGE);
                    }
                });
            }, "login-thread").start();
        });
    }
}
