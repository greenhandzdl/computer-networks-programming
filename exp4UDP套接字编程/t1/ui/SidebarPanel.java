package ui;

import javax.swing.*;
import java.awt.*;
import java.util.List;

/**
 * 侧边栏：群聊入口 + 在线用户列表 + 聊天室列表 + 聊天室管理按钮。
 * 所有交互通过 {@link Listener} 回调通知控制器（ChatClientGUI），本组件不依赖业务类。
 */
public class SidebarPanel extends JPanel {

    public interface Listener {
        void onGroupChat();
        void onUserSelected(String user);
        void onRoomSelected(String room);
        void onCreateRoom();
        void onJoinRoom();
        void onLeaveRoom();
        void onDeleteRoom();
    }

    private final Listener listener;
    private final DefaultListModel<String> userModel = new DefaultListModel<>();
    private final DefaultListModel<String> roomModel = new DefaultListModel<>();
    private final JList<String> userList;
    private final JList<String> roomList;
    private boolean suppressSelection = false;
    /** 当前登录用户：用于在在线列表中标注"(我)"；点到自己不触发私聊 */
    private String selfUsername;

    public SidebarPanel(Listener listener) {
        this.listener = listener;
        setLayout(new BorderLayout(0, 6));
        setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        setPreferredSize(new Dimension(220, 0));

        JButton groupBtn = new JButton("群聊（所有人）");
        groupBtn.addActionListener(e -> listener.onGroupChat());
        add(groupBtn, BorderLayout.NORTH);

        userList = makeList(userModel, "👤", true);
        userList.setVisibleRowCount(10);
        JPanel usersPanel = new JPanel(new BorderLayout(0, 4));
        usersPanel.add(new JLabel("  在线用户"), BorderLayout.NORTH);
        usersPanel.add(new JScrollPane(userList), BorderLayout.CENTER);

        roomList = makeList(roomModel, "💬", false);
        roomList.setVisibleRowCount(6);

        JPanel roomButtons = new JPanel(new GridLayout(2, 2, 4, 4));
        roomButtons.add(makeButton("创建聊天室", e -> listener.onCreateRoom()));
        roomButtons.add(makeButton("加入聊天室", e -> listener.onJoinRoom()));
        roomButtons.add(makeButton("退出房间", e -> listener.onLeaveRoom()));
        roomButtons.add(makeButton("删除房间", e -> listener.onDeleteRoom()));

        JPanel roomsPanel = new JPanel(new BorderLayout(0, 4));
        roomsPanel.add(new JLabel("  聊天室"), BorderLayout.NORTH);
        roomsPanel.add(new JScrollPane(roomList), BorderLayout.CENTER);
        roomsPanel.add(roomButtons, BorderLayout.SOUTH);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, usersPanel, roomsPanel);
        split.setResizeWeight(0.55);
        split.setDividerLocation(240);
        add(split, BorderLayout.CENTER);

        userList.addListSelectionListener(e -> {
            if (suppressSelection || e.getValueIsAdjusting()) return;
            String u = userList.getSelectedValue();
            if (u != null && !u.equals(selfUsername)) listener.onUserSelected(u);
        });
        roomList.addListSelectionListener(e -> {
            if (suppressSelection || e.getValueIsAdjusting()) return;
            String r = roomList.getSelectedValue();
            if (r != null) listener.onRoomSelected(r);
        });
    }

    /** 刷新在线用户列表（含本人，本人标注"(我)"），尽量保留当前选择 */
    public void setUsers(List<String> users, String self) {
        this.selfUsername = self;
        Object selected = userList.getSelectedValue();
        suppressSelection = true;
        userModel.clear();
        for (String u : users) {
            userModel.addElement(u);
        }
        restoreSelection(userList, userModel, selected);
        suppressSelection = false;
    }

    /** 刷新聊天室列表，尽量保留当前选择 */
    public void setRooms(List<String> names) {
        Object selected = roomList.getSelectedValue();
        suppressSelection = true;
        roomModel.clear();
        for (String n : names) roomModel.addElement(n);
        restoreSelection(roomList, roomModel, selected);
        suppressSelection = false;
    }

    public String getSelectedRoom() {
        return roomList.getSelectedValue();
    }

    private void restoreSelection(JList<String> list, DefaultListModel<String> model, Object selected) {
        if (selected == null) return;
        for (int i = 0; i < model.size(); i++) {
            if (selected.equals(model.getElementAt(i))) {
                list.setSelectedIndex(i);
                break;
            }
        }
    }

    private JList<String> makeList(DefaultListModel<String> model, String icon, boolean markSelf) {
        JList<String> list = new JList<>(model);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> l, Object value, int index, boolean sel, boolean focus) {
                JLabel lb = (JLabel) super.getListCellRendererComponent(l, value, index, sel, focus);
                lb.setBorder(BorderFactory.createEmptyBorder(5, 10, 5, 8));
                if (value != null) {
                    String text = icon + " " + value;
                    if (markSelf && value.equals(selfUsername)) {
                        text += " (我)";
                    }
                    lb.setText(text);
                }
                return lb;
            }
        });
        return list;
    }

    private JButton makeButton(String text, java.awt.event.ActionListener al) {
        JButton b = new JButton(text);
        b.addActionListener(al);
        return b;
    }
}
