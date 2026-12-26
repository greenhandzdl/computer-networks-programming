package ui;

import utils.RoomInfo;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * 房间选择对话框：连上服务器后先看到“有哪些房间”，再决定新建还是加入。
 *
 * 服务器支持多个房间同时开局，所以客户端不能再写死一个房间号：
 *   - 列表实时刷新（服务器在大厅里广播 ROOM_LIST）；
 *   - 对局中的房间显示为不可加入（服务器也会拒绝，界面只是提前提示）；
 *   - 新建房间时用自己的昵称当房主，房间名可以随便填。
 *
 * 本对话框只负责“收集用户意图”，所有网络动作都通过 {@link Callback} 交回给 BombGameClient，
 * 这样网络状态机仍然只有一份。
 */
public class RoomChooserDialog extends JDialog {

    /** 用户在这个对话框里做出的选择 */
    public interface Callback {
        void onCreateRoom(String roomName);

        void onJoinRoom(String roomId);

        void onRefreshRooms();

        void onDisconnect();
    }

    private final Callback callback;
    private final DefaultListModel<RoomInfo> model = new DefaultListModel<>();
    private final JList<RoomInfo> list = new JList<>(model);
    private final JTextField nameField = new JTextField("我的房间", 12);
    private final JLabel statusLabel = new JLabel("正在获取房间列表…");
    private final JButton joinBtn = new JButton("加入选中房间");
    private final JButton createBtn = new JButton("新建房间");

    public RoomChooserDialog(Window owner, Callback callback) {
        super(owner, "选择房间", ModalityType.MODELESS);
        this.callback = callback;
        buildUi();
        pack();
        setMinimumSize(new Dimension(520, 420));
        setLocationRelativeTo(owner);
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
        list.addListSelectionListener(e -> joinBtn.setEnabled(canJoinSelected()));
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

        JPanel south = new JPanel(new BorderLayout(0, 8));
        south.setOpaque(false);

        JPanel createRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        createRow.setOpaque(false);
        JLabel nameLabel = new JLabel("房间名");
        nameLabel.setForeground(Theme.TEXT_DIM);
        nameField.setBackground(Theme.FIELD_BG);
        nameField.setForeground(Theme.TEXT);
        nameField.setCaretColor(Theme.TEXT);
        createRow.add(nameLabel);
        createRow.add(nameField);
        createRow.add(createBtn);
        createRow.add(joinBtn);
        JButton refreshBtn = new JButton("刷新");
        createRow.add(refreshBtn);
        JButton disconnectBtn = new JButton("断开连接");
        createRow.add(disconnectBtn);

        statusLabel.setForeground(Theme.TEXT_DIM);
        statusLabel.setFont(Theme.font(Font.PLAIN, 12f));

        south.add(createRow, BorderLayout.NORTH);
        south.add(statusLabel, BorderLayout.SOUTH);
        root.add(south, BorderLayout.SOUTH);

        createBtn.addActionListener(e -> {
            String name = nameField.getText() == null ? "" : nameField.getText().trim();
            callback.onCreateRoom(name.isEmpty() ? "我的房间" : name);
        });
        joinBtn.addActionListener(e -> {
            if (canJoinSelected()) {
                callback.onJoinRoom(selectedId());
            }
        });
        refreshBtn.addActionListener(e -> callback.onRefreshRooms());
        disconnectBtn.addActionListener(e -> callback.onDisconnect());

        joinBtn.setEnabled(false);
        setContentPane(root);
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
            setStatus("还没有房间，直接新建一个吧", false);
        } else {
            setStatus("共 " + model.size() + " 个房间，双击可直接加入", false);
        }
        joinBtn.setEnabled(canJoinSelected());
    }

    public void setStatus(String text, boolean error) {
        statusLabel.setText(text == null ? " " : text);
        statusLabel.setForeground(error ? Theme.RED : Theme.TEXT_DIM);
    }

    /** 请求发出后按钮置灰，避免重复点；失败时用 setStatus 说明原因 */
    public void setBusy(boolean busy) {
        createBtn.setEnabled(!busy);
        joinBtn.setEnabled(!busy && canJoinSelected());
        nameField.setEnabled(!busy);
        if (busy) {
            setStatus("正在请求服务器…", false);
        }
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
