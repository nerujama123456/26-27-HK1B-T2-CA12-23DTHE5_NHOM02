package chatapp;

import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Xu ly ket noi TCP Control/Data va truyen file theo khoi 64 KB.
 * Phien ban Dot 1 (v1.0-mvp): Chua tich hop kiem tra toan ven SHA-256.
 * @author Phan Van Thang (2280603010) - 22DTHH3 (Nhom 02)
 */
public class ChatClient {
    public interface ClientListener {
        void onMessageReceived(String sender, String receiver, String content);
        void onSystemMessage(String message);
        void onUserListUpdated(String[] users);
        void onFileOffer(String sender, String fileName, long fileSize, String transferId);
        void onTransferProgress(String label, int percent);
        void onDisconnected(String reason);
    }

    private final String host;
    private final int controlPort;
    private final int dataPort;
    private final ClientListener listener;

    private Socket controlSocket;
    private BufferedReader in;
    private PrintWriter out;
    private String username;

    // Luu tam file dang cho nguoi nhan dong y (key: receiver|fileName)
    private final ConcurrentHashMap<String, File> pendingFiles = new ConcurrentHashMap<>();

    public ChatClient(String host, int controlPort, int dataPort, ClientListener listener) {
        this.host = host;
        this.controlPort = controlPort;
        this.dataPort = dataPort;
        this.listener = listener;
    }

    public boolean connect(String username) throws IOException {
        controlSocket = new Socket(host, controlPort);
        in = new BufferedReader(new InputStreamReader(controlSocket.getInputStream(), StandardCharsets.UTF_8));
        out = new PrintWriter(new OutputStreamWriter(controlSocket.getOutputStream(), StandardCharsets.UTF_8), true);

        out.println("LOGIN|" + username);
        String response = in.readLine();
        if (response != null && response.startsWith("LOGIN_OK|")) {
            this.username = username;
            startControlListener();
            return true;
        }
        String reason = (response != null && response.contains("|")) ? response.split("\\|", 2)[1] : "Dang nhap that bai.";
        controlSocket.close();
        throw new IOException(reason);
    }

    public void disconnect() {
        try {
            if (controlSocket != null && !controlSocket.isClosed()) {
                controlSocket.close();
            }
        } catch (IOException ignored) {}
    }

    public String getUsername() {
        return username;
    }

    public void sendMessage(String receiver, String content) {
        if (out != null && content != null && !content.trim().isEmpty()) {
            out.println("MSG|" + receiver + "|" + content);
        }
    }

    public void sendFileRequest(String receiver, File file) {
        if (file == null || !file.isFile()) {
            listener.onSystemMessage("File khong ton tai hoac khong hop le.");
            return;
        }
        pendingFiles.put(receiver + "|" + file.getName(), file);
        out.println("FILE_REQ|" + receiver + "|" + file.getName() + "|" + file.length());
    }

    public void rejectFile(String sender, String transferId) {
        out.println("FILE_REJECT|" + sender + "|" + transferId);
    }

    public void acceptFile(String sender, String transferId, long fileSize, File saveFile) {
        // Mo luong rieng ket noi cong Data (5001) de nhan file
        new Thread(() -> receiveFileOverDataChannel(transferId, fileSize, saveFile)).start();
        // Bao cho Server biet da san sang nhan
        out.println("FILE_ACCEPT|" + sender + "|" + transferId);
    }

    private void startControlListener() {
        Thread t = new Thread(() -> {
            try {
                String line;
                while ((line = in.readLine()) != null) {
                    processServerMessage(line);
                }
                listener.onDisconnected("Server da dong ket noi.");
            } catch (IOException e) {
                listener.onDisconnected("Mat ket noi den Server.");
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private void processServerMessage(String line) {
        String[] parts = line.split("\\|", 5);
        String cmd = parts[0];

        switch (cmd) {
            case "USER_LIST":
                String listStr = parts.length > 1 ? parts[1] : "";
                String[] users = listStr.isEmpty() ? new String[0] : listStr.split(",");
                listener.onUserListUpdated(users);
                break;
            case "MSG":
                String[] msgParts = line.split("\\|", 4);
                if (msgParts.length == 4) {
                    listener.onMessageReceived(msgParts[1], msgParts[2], msgParts[3]);
                }
                break;
            case "SYS":
                if (parts.length >= 2) {
                    listener.onSystemMessage(line.split("\\|", 2)[1]);
                }
                break;
            case "FILE_OFFER":
                // FILE_OFFER|sender|fileName|fileSize|transferId
                if (parts.length == 5) {
                    try {
                        long fileSize = Long.parseLong(parts[3]);
                        listener.onFileOffer(parts[1], parts[2], fileSize, parts[4]);
                    } catch (NumberFormatException ignored) {}
                }
                break;
            case "FILE_START_SEND":
                // FILE_START_SEND|transferId|receiver|fileName
                if (parts.length >= 4) {
                    String transferId = parts[1];
                    String receiver = parts[2];
                    String fileName = parts[3];
                    File file = pendingFiles.remove(receiver + "|" + fileName);
                    if (file != null) {
                        new Thread(() -> sendFileOverDataChannel(transferId, file)).start();
                    }
                }
                break;
            case "FILE_REJECTED":
                // FILE_REJECTED|receiver|fileName
                if (parts.length >= 3) {
                    pendingFiles.remove(parts[1] + "|" + parts[2]);
                    listener.onSystemMessage(parts[1] + " da tu choi nhan file '" + parts[2] + "'.");
                }
                break;
        }
    }

    private void sendFileOverDataChannel(String transferId, File file) {
        try (Socket dataSocket = new Socket(host, dataPort);
             DataOutputStream dos = new DataOutputStream(dataSocket.getOutputStream());
             FileInputStream fis = new FileInputStream(file)) {

            dos.writeUTF("SENDER|" + transferId);
            dos.flush();

            byte[] buffer = new byte[65536];
            long totalSent = 0;
            long fileSize = file.length();
            int bytesRead;

            listener.onSystemMessage("Dang gui file '" + file.getName() + "' tren kenh Data...");
            while ((bytesRead = fis.read(buffer)) != -1) {
                dos.write(buffer, 0, bytesRead);
                totalSent += bytesRead;
                int percent = (fileSize == 0) ? 100 : (int) ((totalSent * 100) / fileSize);
                listener.onTransferProgress("Dang gui: " + file.getName(), percent);
            }
            dos.flush();
            listener.onTransferProgress("Hoan tat gui: " + file.getName(), 100);
            listener.onSystemMessage("Da gui thanh cong file '" + file.getName() + "'!");
        } catch (IOException e) {
            listener.onSystemMessage("Loi khi gui file '" + file.getName() + "': " + e.getMessage());
        }
    }

    private void receiveFileOverDataChannel(String transferId, long fileSize, File saveFile) {
        try (Socket dataSocket = new Socket(host, dataPort);
             DataOutputStream dos = new DataOutputStream(dataSocket.getOutputStream());
             InputStream inStream = dataSocket.getInputStream();
             FileOutputStream fos = new FileOutputStream(saveFile)) {

            dos.writeUTF("RECEIVER|" + transferId);
            dos.flush();

            byte[] buffer = new byte[65536];
            long totalReceived = 0;

            listener.onSystemMessage("Dang nhan file '" + saveFile.getName() + "' tren kenh Data...");
            while (totalReceived < fileSize) {
                int toRead = (int) Math.min(buffer.length, fileSize - totalReceived);
                int bytesRead = inStream.read(buffer, 0, toRead);
                if (bytesRead == -1) {
                    break;
                }
                fos.write(buffer, 0, bytesRead);
                totalReceived += bytesRead;
                int percent = (fileSize == 0) ? 100 : (int) ((totalReceived * 100) / fileSize);
                listener.onTransferProgress("Dang nhan: " + saveFile.getName(), percent);
            }
            fos.flush();

            if (totalReceived == fileSize) {
                listener.onTransferProgress("Hoan tat nhan: " + saveFile.getName(), 100);
                listener.onSystemMessage("Da luu file tai: " + saveFile.getAbsolutePath());
            } else {
                listener.onTransferProgress("Loi nhan file: " + saveFile.getName(), 0);
                listener.onSystemMessage("[CANH BAO] File '" + saveFile.getName()
                        + "' bi thieu du lieu (" + totalReceived + "/" + fileSize + " bytes).");
            }
        } catch (IOException e) {
            listener.onSystemMessage("Loi khi nhan file: " + e.getMessage());
        }
    }
}
