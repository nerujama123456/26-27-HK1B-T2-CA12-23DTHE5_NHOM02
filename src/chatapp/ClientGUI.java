package chatapp;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.util.HashSet;
import java.util.Set;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;

/**
 * Giao dien Chat Client v3.0 (Java Swing):
 * - Hop thoai Dang nhap / Dang ky bang mat khau (Salted SHA-256).
 * - Hien thi trang thai ma hoa ECDH + AES-256-GCM va Heartbeat PING/PONG.
 * - Ho tro nut Huy File giua chung va nut Dang xuat tuong minh (LOGOUT).
 *
 * @author Phan Van Thang (2280603010) - 22DTHH3 (Nhom 02)
 */
public class ClientGUI extends JFrame implements ChatClient.ClientListener {
    private static final String ALL_LABEL = "ALL (Phòng chung)";

    private ChatClient client;
    private DefaultListModel<String> userListModel;
    private JList<String> userList;
    private JTextArea chatArea;
    private JTextField inputField;
    private JButton sendBtn;
    private JButton fileBtn;
    private JButton cancelBtn;
    private JButton logoutBtn;
    private JLabel statusLabel;
    private JLabel securityLabel;
    private JProgressBar progressBar;

    private final Set<String> activeTransferIds = new HashSet<String>();
    private String currentTransferId = null;

    public ClientGUI() {
        super("Chat & File 1-1");
        initUI();
    }

    private void initUI() {
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        setSize(800, 560);
        setMinimumSize(new Dimension(680, 460));
        setLocationRelativeTo(null);

        // Top security & logout bar
        JPanel topBar = new JPanel(new BorderLayout(8, 4));
        topBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(205, 215, 225)),
                BorderFactory.createEmptyBorder(4, 10, 4, 10)));
        securityLabel = new JLabel("Bảo mật: Chưa kết nối");
        securityLabel.setFont(new Font("SansSerif", Font.BOLD, 12));
        securityLabel.setForeground(new Color(30, 126, 74));
        logoutBtn = new JButton("Đăng xuất");
        logoutBtn.setEnabled(false);
        topBar.add(securityLabel, BorderLayout.WEST);
        topBar.add(logoutBtn, BorderLayout.EAST);

        // Left online users list
        userListModel = new DefaultListModel<String>();
        userListModel.addElement(ALL_LABEL);
        userList = new JList<String>(userListModel);
        userList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        userList.setSelectedIndex(0);
        JScrollPane userScroll = new JScrollPane(userList);
        userScroll.setPreferredSize(new Dimension(190, 0));
        userScroll.setBorder(BorderFactory.createTitledBorder("Đang online"));

        // Center chat area
        chatArea = new JTextArea();
        chatArea.setEditable(false);
        chatArea.setLineWrap(true);
        chatArea.setWrapStyleWord(true);
        chatArea.setFont(new Font("SansSerif", Font.PLAIN, 13));
        JScrollPane chatScroll = new JScrollPane(chatArea);
        chatScroll.setBorder(BorderFactory.createTitledBorder("Nội dung Chat (UTF-8)"));

        // Bottom status + progress + input
        JPanel bottomPanel = new JPanel(new BorderLayout(6, 6));
        bottomPanel.setBorder(BorderFactory.createEmptyBorder(4, 8, 8, 8));

        JPanel progressRow = new JPanel(new BorderLayout(8, 0));
        statusLabel = new JLabel("Trạng thái: Sẵn sàng");
        progressBar = new JProgressBar(0, 100);
        progressBar.setStringPainted(true);
        cancelBtn = new JButton("Hủy File");
        cancelBtn.setEnabled(false);
        progressRow.add(statusLabel, BorderLayout.WEST);
        progressRow.add(progressBar, BorderLayout.CENTER);
        progressRow.add(cancelBtn, BorderLayout.EAST);

        JPanel inputRow = new JPanel(new BorderLayout(6, 0));
        inputField = new JTextField();
        inputField.setEnabled(false);
        sendBtn = new JButton("Gửi tin");
        sendBtn.setEnabled(false);
        fileBtn = new JButton("Gửi File (1-1)");
        fileBtn.setEnabled(false);

        JPanel rightBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        rightBtns.add(sendBtn);
        rightBtns.add(fileBtn);

        inputRow.add(inputField, BorderLayout.CENTER);
        inputRow.add(rightBtns, BorderLayout.EAST);

        bottomPanel.add(progressRow, BorderLayout.NORTH);
        bottomPanel.add(inputRow, BorderLayout.SOUTH);

        JPanel centerWrap = new JPanel(new BorderLayout(6, 6));
        centerWrap.setBorder(BorderFactory.createEmptyBorder(6, 8, 2, 8));
        centerWrap.add(userScroll, BorderLayout.WEST);
        centerWrap.add(chatScroll, BorderLayout.CENTER);

        getContentPane().setLayout(new BorderLayout());
        getContentPane().add(topBar, BorderLayout.NORTH);
        getContentPane().add(centerWrap, BorderLayout.CENTER);
        getContentPane().add(bottomPanel, BorderLayout.SOUTH);

        ActionListener sendAction = new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                sendChatMessage();
            }
        };
        sendBtn.addActionListener(sendAction);
        inputField.addActionListener(sendAction);

        fileBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                chooseAndSendFile();
            }
        });
        cancelBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (client != null && currentTransferId != null) {
                    client.cancelTransfer(currentTransferId);
                }
            }
        });
        logoutBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (client != null) {
                    client.logout();
                }
            }
        });
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (client != null) {
                    client.logout();
                }
                dispose();
                System.exit(0);
            }
        });
    }

    private void showAuthDialog() {
        String defaultHost = "127.0.0.1";
        String defaultUser = "";
        while (true) {
            JTextField hostField = new JTextField(defaultHost, 16);
            JTextField controlPortField = new JTextField(String.valueOf(ChatServer.CONTROL_PORT), 6);
            JTextField dataPortField = new JTextField(String.valueOf(ChatServer.DATA_PORT), 6);
            JTextField userField = new JTextField(defaultUser, 16);
            JPasswordField passField = new JPasswordField(16);

            JPanel panel = new JPanel(new GridBagLayout());
            GridBagConstraints gc = new GridBagConstraints();
            gc.insets = new Insets(4, 4, 4, 4);
            gc.anchor = GridBagConstraints.WEST;
            gc.fill = GridBagConstraints.HORIZONTAL;

            gc.gridx = 0; gc.gridy = 0; panel.add(new JLabel("Server IP:"), gc);
            gc.gridx = 1; panel.add(hostField, gc);

            gc.gridx = 0; gc.gridy = 1; panel.add(new JLabel("Control / Data Port:"), gc);
            JPanel portRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
            portRow.add(controlPortField);
            portRow.add(new JLabel("/"));
            portRow.add(dataPortField);
            gc.gridx = 1; panel.add(portRow, gc);

            gc.gridx = 0; gc.gridy = 2; panel.add(new JLabel("Tên đăng nhập:"), gc);
            gc.gridx = 1; panel.add(userField, gc);

            gc.gridx = 0; gc.gridy = 3; panel.add(new JLabel("Mật khẩu:"), gc);
            gc.gridx = 1; panel.add(passField, gc);

            Object[] options = new Object[]{"Đăng nhập", "Đăng ký mới", "Thoát"};
            int choice = JOptionPane.showOptionDialog(
                    this,
                    panel,
                    "Kết nối Chat Server (ECDH + AES-256-GCM)",
                    JOptionPane.YES_NO_CANCEL_OPTION,
                    JOptionPane.PLAIN_MESSAGE,
                    null,
                    options,
                    options[0]);

            if (choice == 2 || choice == JOptionPane.CLOSED_OPTION) {
                dispose();
                System.exit(0);
                return;
            }

            boolean isRegister = (choice == 1);
            String host = hostField.getText().trim();
            String user = userField.getText().trim();
            String password = new String(passField.getPassword());
            defaultHost = host;
            defaultUser = user;

            int cp;
            int dp;
            try {
                cp = Integer.parseInt(controlPortField.getText().trim());
                dp = Integer.parseInt(dataPortField.getText().trim());
            } catch (NumberFormatException ex) {
                JOptionPane.showMessageDialog(this, "Số cổng không hợp lệ.", "Lỗi", JOptionPane.ERROR_MESSAGE);
                continue;
            }

            if (host.isEmpty() || user.isEmpty() || password.isEmpty()) {
                JOptionPane.showMessageDialog(this, "Vui lòng nhập đầy đủ IP, tên đăng nhập và mật khẩu.",
                        "Thiếu thông tin", JOptionPane.WARNING_MESSAGE);
                continue;
            }

            client = new ChatClient(host, cp, dp, this);
            ChatClient.AuthResult result = client.connectAndAuth(user, password, isRegister);
            if (result.ok) {
                setTitle("Chat & File 1-1 [v3.0 E2EE] - " + client.getUsername() + " (" + host + ")");
                securityLabel.setText("Bảo mật: ECDH + AES-256-GCM (E2EE)  |  Heartbeat: Đang chờ...");
                securityLabel.setForeground(new Color(30, 126, 74));
                inputField.setEnabled(true);
                sendBtn.setEnabled(true);
                fileBtn.setEnabled(true);
                logoutBtn.setEnabled(true);
                appendLine("[HE THONG] " + result.message + " Tai khoan: " + client.getUsername());
                return;
            } else {
                JOptionPane.showMessageDialog(this, result.message, "Đăng nhập / Đăng ký thất bại", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    private String getSelectedRecipient() {
        String sel = userList.getSelectedValue();
        if (sel == null || ALL_LABEL.equals(sel)) {
            return "ALL";
        }
        return sel;
    }

    private void sendChatMessage() {
        if (client == null) {
            return;
        }
        String text = inputField.getText().trim();
        if (text.isEmpty()) {
            return;
        }
        client.sendMessage(getSelectedRecipient(), text);
        inputField.setText("");
    }

    private void chooseAndSendFile() {
        if (client == null) {
            return;
        }
        String recipient = getSelectedRecipient();
        if ("ALL".equals(recipient)) {
            JOptionPane.showMessageDialog(this, "Hãy chọn đúng 1 người dùng ở danh sách bên trái để gửi file 1-1.",
                    "Chưa chọn người nhận", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Chọn file gửi cho " + recipient);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File file = chooser.getSelectedFile();
            if (file != null && file.isFile()) {
                client.sendFileRequest(recipient, file);
            }
        }
    }

    private void appendLine(String line) {
        chatArea.append(line + "\n");
        chatArea.setCaretPosition(chatArea.getDocument().getLength());
    }

    public static String formatFileSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format("%.2f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format("%.2f MB", mb);
        }
        return String.format("%.2f GB", mb / 1024.0);
    }

    @Override
    public void onMessageReceived(final String sender, final String receiver, final String content) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                if ("ALL".equals(receiver)) {
                    appendLine("[Phòng chung] " + sender + ": " + content);
                } else {
                    appendLine("[Riêng " + sender + " -> " + receiver + "]: " + content);
                }
            }
        });
    }

    @Override
    public void onSystemMessage(final String message) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                appendLine("[HE THONG] " + message);
            }
        });
    }

    @Override
    public void onUserListUpdated(final String[] users) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                String prevSel = userList.getSelectedValue();
                userListModel.clear();
                userListModel.addElement(ALL_LABEL);
                String me = (client != null) ? client.getUsername() : "";
                int restoreIndex = 0;
                for (String u : users) {
                    if (!u.isEmpty() && !u.equals(me)) {
                        userListModel.addElement(u);
                        if (u.equals(prevSel)) {
                            restoreIndex = userListModel.getSize() - 1;
                        }
                    }
                }
                userList.setSelectedIndex(restoreIndex);
            }
        });
    }

    @Override
    public void onFileOffer(final String sender, final String fileName, final long fileSize,
                            final String transferId, final String expectedSha256,
                            final String senderPubB64) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                String shortHash = expectedSha256.substring(0, Math.min(16, expectedSha256.length()));
                String prompt = sender + " muốn gửi cho bạn file:\n"
                        + "• Tên file: " + fileName + "\n"
                        + "• Dung lượng: " + formatFileSize(fileSize) + "\n"
                        + "• Bảo mật: End-to-End AES-256-GCM\n"
                        + "• SHA-256 (16 ký tự đầu): " + shortHash + "...\n\n"
                        + "Bạn có muốn nhận file này không?";
                int choice = JOptionPane.showConfirmDialog(ClientGUI.this, prompt,
                        "Yêu cầu nhận file (1-1)", JOptionPane.YES_NO_OPTION);
                if (choice != JOptionPane.YES_OPTION) {
                    client.rejectFile(sender, transferId);
                    appendLine("[HE THONG] Ban da tu choi nhan file '" + fileName + "' tu " + sender + ".");
                    return;
                }
                JFileChooser chooser = new JFileChooser();
                chooser.setDialogTitle("Chọn nơi lưu file: " + fileName);
                chooser.setSelectedFile(new File(fileName));
                if (chooser.showSaveDialog(ClientGUI.this) == JFileChooser.APPROVE_OPTION) {
                    File saveFile = chooser.getSelectedFile();
                    client.acceptFile(sender, fileName, fileSize, transferId, expectedSha256, senderPubB64, saveFile);
                } else {
                    client.rejectFile(sender, transferId);
                    appendLine("[HE THONG] Ban da huy chon noi luu file '" + fileName + "'.");
                }
            }
        });
    }

    @Override
    public void onTransferProgress(final String transferId, final String label, final int percent, final boolean active) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                statusLabel.setText(label);
                progressBar.setValue(percent);
                if (transferId != null && !transferId.isEmpty()) {
                    if (active) {
                        activeTransferIds.add(transferId);
                        currentTransferId = transferId;
                    } else {
                        activeTransferIds.remove(transferId);
                        if (transferId.equals(currentTransferId)) {
                            currentTransferId = activeTransferIds.isEmpty() ? null : activeTransferIds.iterator().next();
                        }
                    }
                }
                cancelBtn.setEnabled(currentTransferId != null);
            }
        });
    }

    @Override
    public void onHeartbeat(final long pingIntervalMs) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                if (pingIntervalMs == 0L) {
                    securityLabel.setText("Bảo mật: ECDH + AES-256-GCM (E2EE)  |  Heartbeat: OK");
                } else {
                    securityLabel.setText("Bảo mật: ECDH + AES-256-GCM (E2EE)  |  Heartbeat: OK (" + (pingIntervalMs / 1000.0 > 0 ? String.format("%.1fs", pingIntervalMs / 1000.0) : "OK") + ")");
                }
            }
        });
    }

    @Override
    public void onDisconnected(final String reason) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                appendLine("[HE THONG] Ngat ket noi: " + reason);
                securityLabel.setText("Bảo mật: Đã ngắt kết nối");
                securityLabel.setForeground(new Color(184, 50, 39));
                inputField.setEnabled(false);
                sendBtn.setEnabled(false);
                fileBtn.setEnabled(false);
                cancelBtn.setEnabled(false);
                logoutBtn.setEnabled(false);
                activeTransferIds.clear();
                currentTransferId = null;
                userListModel.clear();
                userListModel.addElement(ALL_LABEL);
            }
        });
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                ClientGUI gui = new ClientGUI();
                gui.setVisible(true);
                gui.showAuthDialog();
            }
        });
    }
}
