package chatapp;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.InetAddress;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;

/**
 * Giao dien quan ly ChatServer (Java Swing):
 * - Khoi dong / dung Server, cau hinh cong 5000 & 5001.
 * - Theo doi danh sach Client online, do tre Heartbeat (RTT ms), nut Kick.
 * - Theo doi cac phien truyen file E2EE theo thoi gian thuc.
 * - Nhat ky hoat dong (Activity Log) co moc thoi gian.
 *
 * @author Phung Van Hieu (2280600974) - 22DTHH3 (Nhom 02)
 */
public class ServerGUI extends JFrame implements ChatServer.ServerListener {
    private JTextField controlPortField;
    private JTextField dataPortField;
    private JButton startBtn;
    private JButton stopBtn;
    private JButton kickBtn;
    private JLabel statusLabel;
    private DefaultTableModel userTableModel;
    private JTable userTable;
    private DefaultTableModel transferTableModel;
    private final Map<String, Integer> transferRowMap = new HashMap<String, Integer>();
    private JTextArea logArea;
    private final UserStore userStore = new UserStore("users.db");
    private ChatServer server;
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss");

    public ServerGUI() {
        super("Chat & File 1-1 — Server Manager (v3.0)");
        initUI();
    }

    private void initUI() {
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        setSize(980, 620);
        setLocationRelativeTo(null);

        JPanel topPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
        topPanel.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(200, 210, 220)));

        topPanel.add(new JLabel("Control Port:"));
        controlPortField = new JTextField(String.valueOf(ChatServer.CONTROL_PORT), 5);
        topPanel.add(controlPortField);

        topPanel.add(new JLabel("Data Port:"));
        dataPortField = new JTextField(String.valueOf(ChatServer.DATA_PORT), 5);
        topPanel.add(dataPortField);

        startBtn = new JButton("Khởi động Server");
        stopBtn = new JButton("Dừng Server");
        stopBtn.setEnabled(false);
        topPanel.add(startBtn);
        topPanel.add(stopBtn);

        statusLabel = new JLabel("  ĐÃ DỪNG  ");
        statusLabel.setOpaque(true);
        statusLabel.setBackground(new Color(220, 60, 50));
        statusLabel.setForeground(Color.WHITE);
        statusLabel.setFont(new Font("SansSerif", Font.BOLD, 12));
        topPanel.add(statusLabel);

        try {
            JLabel ipHint = new JLabel("IP cục bộ: " + InetAddress.getLocalHost().getHostAddress());
            ipHint.setForeground(new Color(70, 90, 110));
            topPanel.add(ipHint);
        } catch (Exception ignored) {
        }

        // Users Table (Left)
        userTableModel = new DefaultTableModel(new String[]{"Người dùng", "IP", "Ping (ms)", "Im lặng (s)"}, 0) {
            @Override
            public boolean isCellEditable(int row, int col) {
                return false;
            }
        };
        userTable = new JTable(userTableModel);
        userTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JPanel userPanel = new JPanel(new BorderLayout(4, 4));
        userPanel.setBorder(BorderFactory.createTitledBorder("Người dùng đang online (Heartbeat 5s/15s)"));
        userPanel.add(new JScrollPane(userTable), BorderLayout.CENTER);
        kickBtn = new JButton("Ngắt kết nối (Kick)");
        kickBtn.setEnabled(false);
        JPanel userBtnBar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 2));
        userBtnBar.add(kickBtn);
        userPanel.add(userBtnBar, BorderLayout.SOUTH);

        // Transfers Table (Right)
        transferTableModel = new DefaultTableModel(
                new String[]{"Mã phiên", "Chiều", "Tên file", "Dung lượng", "%", "Trạng thái"}, 0) {
            @Override
            public boolean isCellEditable(int row, int col) {
                return false;
            }
        };
        JTable transferTable = new JTable(transferTableModel);
        transferTable.getColumnModel().getColumn(0).setPreferredWidth(65);
        transferTable.getColumnModel().getColumn(4).setPreferredWidth(42);
        JPanel transferPanel = new JPanel(new BorderLayout());
        transferPanel.setBorder(BorderFactory.createTitledBorder("Phiên truyền tệp E2EE (AES-256-GCM Relay)"));
        transferPanel.add(new JScrollPane(transferTable), BorderLayout.CENTER);

        JSplitPane tablesSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, userPanel, transferPanel);
        tablesSplit.setResizeWeight(0.38);
        tablesSplit.setPreferredSize(new Dimension(940, 270));

        // Activity Log (Bottom)
        logArea = new JTextArea();
        logArea.setEditable(false);
        logArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        logArea.setLineWrap(true);
        logArea.setWrapStyleWord(true);
        JPanel logPanel = new JPanel(new BorderLayout(4, 4));
        logPanel.setBorder(BorderFactory.createTitledBorder("Nhật ký hoạt động (Activity Log)"));
        logPanel.add(new JScrollPane(logArea), BorderLayout.CENTER);
        JButton clearLogBtn = new JButton("Xóa nhật ký");
        JPanel logBtnBar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 2));
        logBtnBar.add(clearLogBtn);
        logPanel.add(logBtnBar, BorderLayout.SOUTH);

        JSplitPane mainSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tablesSplit, logPanel);
        mainSplit.setResizeWeight(0.48);

        getContentPane().setLayout(new BorderLayout(6, 6));
        getContentPane().add(topPanel, BorderLayout.NORTH);
        getContentPane().add(mainSplit, BorderLayout.CENTER);

        startBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                startServer();
            }
        });
        stopBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (server != null) {
                    server.stop();
                }
            }
        });
        kickBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                int row = userTable.getSelectedRow();
                if (row >= 0 && server != null) {
                    String target = String.valueOf(userTableModel.getValueAt(row, 0));
                    server.kickUser(target);
                }
            }
        });
        clearLogBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                logArea.setText("");
            }
        });
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (server != null && server.isRunning()) {
                    int choice = JOptionPane.showConfirmDialog(
                            ServerGUI.this,
                            "Đóng cửa sổ sẽ dừng Server và ngắt kết nối mọi Client. Tiếp tục?",
                            "Xác nhận dừng Server",
                            JOptionPane.YES_NO_OPTION);
                    if (choice != JOptionPane.YES_OPTION) {
                        return;
                    }
                    server.stop();
                }
                dispose();
                System.exit(0);
            }
        });
    }

    private void startServer() {
        int cp;
        int dp;
        try {
            cp = Integer.parseInt(controlPortField.getText().trim());
            dp = Integer.parseInt(dataPortField.getText().trim());
            if (cp <= 0 || cp > 65535 || dp <= 0 || dp > 65535 || cp == dp) {
                throw new NumberFormatException("Cổng phải trong khoảng 1..65535 và khác nhau.");
            }
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(this, "Số cổng không hợp lệ: " + ex.getMessage(),
                    "Lỗi cấu hình", JOptionPane.ERROR_MESSAGE);
            return;
        }
        startBtn.setEnabled(false);
        controlPortField.setEnabled(false);
        dataPortField.setEnabled(false);
        server = new ChatServer(cp, dp, userStore, this);
        server.startAsync();
    }

    @Override
    public void onLog(final String level, final String message) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                String line = "[" + timeFmt.format(new Date()) + "] [" + level + "] " + message + "\n";
                logArea.append(line);
                logArea.setCaretPosition(logArea.getDocument().getLength());
            }
        });
    }

    @Override
    public void onUsersChanged(final List<ChatServer.UserInfo> users) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                String selected = null;
                int selRow = userTable.getSelectedRow();
                if (selRow >= 0 && selRow < userTableModel.getRowCount()) {
                    selected = String.valueOf(userTableModel.getValueAt(selRow, 0));
                }
                userTableModel.setRowCount(0);
                int newSel = -1;
                for (int i = 0; i < users.size(); i++) {
                    ChatServer.UserInfo u = users.get(i);
                    userTableModel.addRow(new Object[]{u.username, u.ipAddress, u.rttMs, u.idleSeconds});
                    if (selected != null && selected.equals(u.username)) {
                        newSel = i;
                    }
                }
                if (newSel >= 0) {
                    userTable.setRowSelectionInterval(newSel, newSel);
                }
            }
        });
    }

    @Override
    public void onTransferUpdated(final FileRelayManager.TransferSnapshot snap) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                Object[] rowData = new Object[]{
                        snap.transferId,
                        snap.sender + " -> " + snap.receiver,
                        snap.fileName,
                        ClientGUI.formatFileSize(snap.fileSize),
                        snap.percent + "%",
                        snap.status
                };
                Integer existingRow = transferRowMap.get(snap.transferId);
                if (existingRow == null) {
                    int idx = transferTableModel.getRowCount();
                    transferTableModel.addRow(rowData);
                    transferRowMap.put(snap.transferId, idx);
                } else {
                    for (int c = 0; c < rowData.length; c++) {
                        transferTableModel.setValueAt(rowData[c], existingRow, c);
                    }
                }
            }
        });
    }

    @Override
    public void onStatusChanged(final boolean isRunning, final int cp, final int dp) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                if (isRunning) {
                    statusLabel.setText("  ĐANG CHẠY (:" + cp + " / :" + dp + ")  ");
                    statusLabel.setBackground(new Color(30, 126, 74));
                    startBtn.setEnabled(false);
                    stopBtn.setEnabled(true);
                    kickBtn.setEnabled(true);
                    controlPortField.setEnabled(false);
                    dataPortField.setEnabled(false);
                } else {
                    statusLabel.setText("  ĐÃ DỪNG  ");
                    statusLabel.setBackground(new Color(220, 60, 50));
                    startBtn.setEnabled(true);
                    stopBtn.setEnabled(false);
                    kickBtn.setEnabled(false);
                    controlPortField.setEnabled(true);
                    dataPortField.setEnabled(true);
                }
            }
        });
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                ServerGUI gui = new ServerGUI();
                gui.setVisible(true);
                gui.startServer();
            }
        });
    }
}
