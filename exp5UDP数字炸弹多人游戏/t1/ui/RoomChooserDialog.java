package ui;

import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import utils.protocol.RoomInfo;

/**
 * 房间选择对话框：连上服务器后先看到“有哪些房间”，再决定新建还是加入。
 *
 * 交互刻意做扁，一屏之内只有三件事：
 *   - 上面一行：给自己的房间起个名 → 【新建房间】（最常见的第一个动作放最上面）；
 *   - 中间：房间列表，双击即加入；
 *   - 下面一行：【加入选中房间】【刷新】【断开连接】。
 *
 * 列表每 2 秒自动刷新，所以【刷新】只是“想立刻看到”时才需要点。
 * 连接断了就把三个动作全部置灰并在状态行写清原因——而不是点了没反应。
 *
 * 本对话框只负责“收集用户意图”，网络动作全部通过 {@link Callback} 交回 BombGameClient，
 * 网络状态机仍然只有一份。
 */
public class RoomChooserDialog extends JDialog {

    /** 用户在这个对话框里做出的选择 */
    public interface Callback {
        void onCreateRoom(String roomName);

        void onJoinRoom(String roomId);

        void onRefreshRooms();

        void onDisconnect();
    }

    /** 自动刷新间隔：房间列表变化不频繁，2 秒足够 */
    private static final int AUTO_REFRESH_MS = 2000;

    private final Callback callback;
    private final DefaultListModel<RoomInfo> model = new DefaultListModel<>();
    private final JList<RoomInfo> list = new JList<>(model);
    private final JTextField nameField = new JTextField("我的房间", 14);
    private final JLabel statusLabel = new JLabel("正在获取房间列表…");
    private final JButton joinBtn = new JButton("加入选中房间");
    private final JButton createBtn = new JButton("新建房间");
    private final JButton refreshBtn = new JButton("刷新");
    private final JButton disconnectBtn = new JButton("断开连接");
    private final Timer autoRefresh;

    private boolean connected = true;
    private boolean busy;

    public RoomChooserDialog(Window owner, Callback callback) {
        super(owner, "选择房间", ModalityType.MODELESS);
        this.callback = callback;
        buildUi();
        this.autoRefresh = new Timer(AUTO_REFRESH_MS, e -> {
            if (connected && !busy) {
                callback.onRefreshRooms();
            }
        });
        autoRefresh.start();
        pack();
        setMinimumSize(new Dimension(520, 420));
        setLocationRelativeTo(owner);
    }

    /** 对话框关掉就别再定时请求了（否则关窗后还在往网络里发东西） */
    @Override
    public void dispose() {
        autoRefresh.stop();
        super.dispose();
    }

    private void buildUi() {
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBackground(Theme.CARD);
        root.setBorder(new EmptyBorder(16, 16, 16, 16));

        JLabel title = new JLabel("选择一个房间加入，或者自己开一个");
        title.setFont(Theme.font(Font.BOLD, 15f));
        title.setForeground(Theme.TEXT);
        root.add(title, BorderLayout.NORTH);

        list.setBackground(Theme.FIELD_BG);
        list.setForeground(Theme.TEXT);
        list.setFont(Theme.font(Font.PLAIN, 13f));
        list.setSelectionBackground(Theme.INDIGO);
        list.setSelectionForeground(Color.WHITE);
        list.setFixedCellHeight(38);
        list.setCellRenderer(new RoomRenderer());
        list.addListSelectionListener(e -> refreshButtons());
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && canJoinSelected()) {
                    callback.onJoinRoom(selectedId());
                }
            }
        });
        JScrollPane scroll = new JScrollPane(list);
        scroll.getViewport().setBackground(Theme.FIELD_BG);
        scroll.setBorder(BorderFactory.createLineBorder(Theme.CARD_LINE));
        root.add(scroll, BorderLayout.CENTER);

        // 第一行：房间名 + 新建（最常见的第一个动作）
        JLabel nameLabel = new JLabel("房间名");
        nameLabel.setForeground(Theme.TEXT_DIM);
        nameField.setBackground(Theme.FIELD_BG);
        nameField.setForeground(Theme.TEXT);
        nameField.setCaretColor(Theme.TEXT);

        JPanel createRow = new JPanel(new BorderLayout(8, 0));
        createRow.setOpaque(false);
        createRow.add(nameLabel, BorderLayout.WEST);
        createRow.add(nameField, BorderLayout.CENTER);
        createRow.add(createBtn, BorderLayout.EAST);

        // 第二行：加入选中 / 刷新 / 断开
        JPanel actionRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        actionRow.setOpaque(false);
        actionRow.add(joinBtn);
        actionRow.add(refreshBtn);
        actionRow.add(disconnectBtn);

        JPanel rows = new JPanel(new GridLayout(2, 1, 0, 6));
        rows.setOpaque(false);
        rows.add(createRow);
        rows.add(actionRow);

        statusLabel.setForeground(Theme.TEXT_DIM);
        statusLabel.setFont(Theme.font(Font.PLAIN, 12f));

        JPanel south = new JPanel(new BorderLayout(0, 8));
        south.setOpaque(false);
        south.add(rows, BorderLayout.NORTH);
        south.add(statusLabel, BorderLayout.SOUTH);
        root.add(south, BorderLayout.SOUTH);

        createBtn.addActionListener(e -> {
            String name = nameField.getText() == null ? "" : nameField.getText().trim();
            if (connected) {
                callback.onCreateRoom(name.isEmpty() ? "我的房间" : name);
            }
        });
        nameField.addActionListener(e -> createBtn.doClick());   // 房间名里按回车 = 新建
        joinBtn.addActionListener(e -> {
            if (connected && canJoinSelected()) {
                callback.onJoinRoom(selectedId());
            }
        });
        refreshBtn.addActionListener(e -> {
            if (connected) {
                callback.onRefreshRooms();
            }
        });
        disconnectBtn.addActionListener(e -> callback.onDisconnect());

        setContentPane(root);
        refreshButtons();
    }

    // ==================== 外部更新 ====================

    /** 服务器推来新的房间列表（保持当前选中项） */
    public void setRooms(List<RoomInfo> rooms) {
        String keep = selectedId();
        model.clear();
        if (rooms != null) {
            for (RoomInfo r : rooms) {
                model.addElement(r);
            }
        }
        if (keep != null) {
            for (int i = 0; i < model.size(); i++) {
                if (keep.equals(model.get(i).getId())) {
                    list.setSelectedIndex(i);
                    break;
                }
            }
        }
        if (model.isEmpty()) {
            setStatus("还没有房间：在上面填个房间名，点【新建房间】", false);
        } else {
            setStatus("共 " + model.size() + " 个房间 · 双击可直接加入 · 每 2 秒自动刷新", false);
        }
        refreshButtons();
    }

    public void setStatus(String text, boolean error) {
        statusLabel.setText(text == null ? " " : text);
        statusLabel.setForeground(error ? Theme.RED : Theme.TEXT_DIM);
    }

    /** 请求发出后按钮置灰，避免重复点；失败时用 setStatus 说明原因 */
    public void setBusy(boolean busy) {
        this.busy = busy;
        if (busy) {
            setStatus("正在请求服务器…", false);
        }
        refreshButtons();
    }

    /** 连接断了：把三个动作全部置灰并说明原因，而不是点了没反应 */
    public void setConnected(boolean connected) {
        this.connected = connected;
        if (!connected) {
            autoRefresh.stop();
            setStatus("连接已断开：关掉这个窗口，回到主界面重新填写服务器地址", true);
        }
        refreshButtons();
    }

    private void refreshButtons() {
        boolean canAct = connected && !busy;
        createBtn.setEnabled(canAct);
        refreshBtn.setEnabled(canAct);
        nameField.setEnabled(canAct);
        disconnectBtn.setEnabled(connected);
        joinBtn.setEnabled(canAct && canJoinSelected());
    }

    // ==================== 小工具 ====================

    private String selectedId() {
        RoomInfo r = list.getSelectedValue();
        return r == null ? null : r.getId();
    }

    private boolean canJoinSelected() {
        RoomInfo r = list.getSelectedValue();
        return r != null && r.isJoinable();
    }

    /** 两行渲染：房间名 + 人数/状态 */
    private static final class RoomRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> l, Object value, int index,
                                                      boolean selected, boolean focus) {
            JLabel label = (JLabel) super.getListCellRendererComponent(l, value, index, selected, focus);
            label.setBorder(new EmptyBorder(2, 10, 2, 10));
            if (value instanceof RoomInfo) {
                RoomInfo r = (RoomInfo) value;
                String color = r.isJoinable() ? "#8CA0C4" : "#F43F5E";
                label.setText("<html><b>" + esc(r.getName()) + "</b>　<span style='color:" + color
                        + "'>" + r.getId() + " · " + r.getPlayerCount() + " 人 · " + esc(r.statusText())
                        + "</span></html>");
            }
            return label;
        }
    }

    /** 房间名是用户输入，直接拼进 HTML 会把界面弄乱，必须转义 */
    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
