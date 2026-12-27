package chatapp;

import javax.swing.*;
import java.awt.*;
import java.io.File;

/**
 * Giao dien Java Swing cho ung dung Chat va Truyen file 1-1 (Dual-Channel + SHA-256).
 * Phien ban Dot 2 (v2.0-final): Hoan thien tich hop SHA-256.
 * @author Phan Van Thang (2280603010) - 22DTHH3 (Nhom 02)
 */
public class ClientGUI extends JFrame implements ChatClient.ClientListener {
    private static final String ALL_ROOM = "ALL (Phong chung)";

    private ChatClient client;
    private final DefaultListModel<String> userListModel = new DefaultListModel<>();
    private final JList<String> userList = new JList<>(userListModel);
    private final JTextArea chatArea = new JTextArea();
    private final JTextField messageField = new JTextField();
    private final JButton sendButton = new JButton("Gui tin");
    private final JButton fileButton = new JButton("Gui File (1-1)");
    private final JProgressBar progressBar = new JProgressBar(0, 100);
    private final JLabel statusLabel = new JLabel("Trang thai: San sang");

    public ClientGUI() {
        initUI();
        connectDialog();
    }

    private void initUI() {
        setTitle("Chat & Truyen File 1-1 (Dual-Channel + SHA-256)");
        setSize(760, 520);
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout(8, 8));

        // Danh sach nguoi dung ben trai
        userListModel.addElement(ALL_ROOM);
        userList.setSelectedIndex(0);
        userList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JScrollPane userScroll = new JScrollPane(userList);
        userScroll.setPreferredSize(new Dimension(180, 0));
        userScroll.setBorder(BorderFactory.createTitledBorder("Dang online"));
        add(userScroll, BorderLayout.WEST);

        // Khung chat o giua
        chatArea.setEditable(false);
        chatArea.setLineWrap(true);
        chatArea.setWrapStyleWord(true);
        chatArea.setFont(new Font("Segoe UI", Font.PLAIN, 14));
        JScrollPane chatScroll = new JScrollPane(chatArea);
        chatScroll.setBorder(BorderFactory.createTitledBorder("Noi dung Chat"));
        add(chatScroll, BorderLayout.CENTER);

        // Khu vuc nhap lieu & thanh tien trinh ben duoi
        JPanel bottomPanel = new JPanel(new BorderLayout(5, 5));
        bottomPanel.setBorder(BorderFactory.createEmptyBorder(0, 8, 8, 8));

        JPanel progressPanel = new JPanel(new BorderLayout(5, 5));
        progressBar.setStringPainted(true);
        progressPanel.add(statusLabel, BorderLayout.WEST);
        progressPanel.add(progressBar, BorderLayout.CENTER);

        JPanel inputPanel = new JPanel(new BorderLayout(5, 5));
        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
        btnPanel.add(sendButton);
        btnPanel.add(fileButton);
        inputPanel.add(messageField, BorderLayout.CENTER);
        inputPanel.add(btnPanel, BorderLayout.EAST);

        bottomPanel.add(progressPanel, BorderLayout.NORTH);
        bottomPanel.add(inputPanel, BorderLayout.SOUTH);
        add(bottomPanel, BorderLayout.SOUTH);

        // Su kien gui tin nhan
        sendButton.addActionListener(e -> sendChatMessage());
        messageField.addActionListener(e -> sendChatMessage());

        // Su kien gui file 1-1
        fileButton.addActionListener(e -> chooseAndSendFile());
    }

    private void connectDialog() {
        JTextField hostField = new JTextField("127.0.0.1");
        JTextField userField = new JTextField();
        Object[] inputs = {
                "Dia chi IP Server:", hostField,
                "Ten dang nhap:", userField
        };

        int option = JOptionPane.showConfirmDialog(this, inputs, "Ket noi Chat Server", JOptionPane.OK_CANCEL_OPTION);
        if (option != JOptionPane.OK_OPTION) {
            System.exit(0);
        }

        String host = hostField.getText().trim();
        String username = userField.getText().trim();
        try {
            client = new ChatClient(host, ChatServer.CONTROL_PORT, ChatServer.DATA_PORT, this);
            client.connect(username);
            setTitle("Chat & File 1-1 - " + username + " (" + host + ")");
            appendLog("[HE THONG] Ket noi thanh cong voi ten: " + username);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Khong the ket noi: " + ex.getMessage(), "Loi", JOptionPane.ERROR_MESSAGE);
            System.exit(0);
        }
    }

    private String getSelectedReceiver() {
        String selected = userList.getSelectedValue();
        if (selected == null || ALL_ROOM.equals(selected)) {
            return "ALL";
        }
        return selected;
    }

    private void sendChatMessage() {
        String text = messageField.getText().trim();
        if (text.isEmpty() || client == null) return;
        client.sendMessage(getSelectedReceiver(), text);
        messageField.setText("");
    }

    private void chooseAndSendFile() {
        String receiver = getSelectedReceiver();
        if ("ALL".equals(receiver) || receiver.equals(client.getUsername())) {
            JOptionPane.showMessageDialog(this, "Vui long chon 1 nguoi dung cu the (khac ban) o danh sach ben trai de gui file 1-1!");
            return;
        }
        JFileChooser chooser = new JFileChooser();
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File file = chooser.getSelectedFile();
            client.sendFileRequest(receiver, file);
        }
    }

    private String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.2f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024L * 1024L) return String.format("%.2f MB", bytes / (1024.0 * 1024.0));
        return String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private void appendLog(String text) {
        SwingUtilities.invokeLater(() -> {
            chatArea.append(text + "\n");
            chatArea.setCaretPosition(chatArea.getDocument().getLength());
        });
    }

    @Override
    public void onMessageReceived(String sender, String receiver, String content) {
        if ("ALL".equals(receiver)) {
            appendLog("[Phong chung] " + sender + ": " + content);
        } else {
            appendLog("[Rieng " + sender + " -> " + receiver + "]: " + content);
        }
    }

    @Override
    public void onSystemMessage(String message) {
        appendLog("[HE THONG] " + message);
    }

    @Override
    public void onUserListUpdated(String[] users) {
        SwingUtilities.invokeLater(() -> {
            String currentSelected = userList.getSelectedValue();
            userListModel.clear();
            userListModel.addElement(ALL_ROOM);
            for (String u : users) {
                if (!u.isEmpty() && (client == null || !u.equals(client.getUsername()))) {
                    userListModel.addElement(u);
                }
            }
            if (currentSelected != null && userListModel.contains(currentSelected)) {
                userList.setSelectedValue(currentSelected, true);
            } else {
                userList.setSelectedIndex(0);
            }
        });
    }

    @Override
    public void onFileOffer(String sender, String fileName, long fileSize, String transferId, String expectedSha256) {
        SwingUtilities.invokeLater(() -> {
            String shortHash = expectedSha256.substring(0, Math.min(16, expectedSha256.length()));
            int choice = JOptionPane.showConfirmDialog(
                    this,
                    sender + " muon gui file:\n- Ten: " + fileName
                            + "\n- Dung luong: " + formatFileSize(fileSize)
                            + "\n- SHA-256: " + shortHash + "..."
                            + "\nBan co dong y nhan?",
                    "Yeu cau nhan file 1-1",
                    JOptionPane.YES_NO_OPTION
            );

            if (choice == JOptionPane.YES_OPTION) {
                JFileChooser saver = new JFileChooser();
                saver.setSelectedFile(new File(fileName));
                if (saver.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
                    client.acceptFile(sender, transferId, fileSize, expectedSha256, saver.getSelectedFile());
                } else {
                    client.rejectFile(sender, transferId);
                }
            } else {
                client.rejectFile(sender, transferId);
            }
        });
    }

    @Override
    public void onTransferProgress(String label, int percent) {
        SwingUtilities.invokeLater(() -> {
            statusLabel.setText(label);
            progressBar.setValue(percent);
        });
    }

    @Override
    public void onDisconnected(String reason) {
        SwingUtilities.invokeLater(() -> {
            appendLog("[HE THONG] " + reason);
            JOptionPane.showMessageDialog(this, reason, "Ngat ket noi", JOptionPane.WARNING_MESSAGE);
            messageField.setEnabled(false);
            sendButton.setEnabled(false);
            fileButton.setEnabled(false);
        });
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new ClientGUI().setVisible(true));
    }
}
