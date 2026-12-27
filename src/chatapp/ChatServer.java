package chatapp;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;

/**
 * May chu Chat va dieu phoi yeu cau truyen file 1-1 kem ma SHA-256 (Control Channel - cong 5000).
 * Phien ban Dot 2 (v2.0-final): Hoan thien tich hop SHA-256.
 * @author Phung Van Hieu (2280600974) - 22DTHH3 (Nhom 02)
 */
public class ChatServer {
    public static final int CONTROL_PORT = 5000;
    public static final int DATA_PORT = 5001;

    private final ConcurrentHashMap<String, ClientHandler> clients = new ConcurrentHashMap<>();
    private final FileRelayManager relayManager = new FileRelayManager(DATA_PORT);

    public void start() {
        relayManager.start();
        try (ServerSocket serverSocket = new ServerSocket(CONTROL_PORT)) {
            System.out.println("[CHAT SERVER] Dang lang nghe kenh Chat/Control tai cong " + CONTROL_PORT);
            while (true) {
                Socket clientSocket = serverSocket.accept();
                new Thread(new ClientHandler(clientSocket)).start();
            }
        } catch (IOException e) {
            System.err.println("[CHAT SERVER] Loi khoi dong: " + e.getMessage());
        }
    }

    private void broadcastUserList() {
        String userList = String.join(",", clients.keySet());
        for (ClientHandler handler : clients.values()) {
            handler.send("USER_LIST|" + userList);
        }
    }

    private class ClientHandler implements Runnable {
        private final Socket socket;
        private BufferedReader in;
        private PrintWriter out;
        private String username;

        public ClientHandler(Socket socket) {
            this.socket = socket;
        }

        public void send(String message) {
            if (out != null) {
                out.println(message);
            }
        }

        @Override
        public void run() {
            try {
                in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);

                // 1. Cho goi tin LOGIN
                String loginLine = in.readLine();
                if (loginLine == null || !loginLine.startsWith("LOGIN|")) {
                    return;
                }
                String requestedName = loginLine.substring(6).trim();
                if (requestedName.isEmpty() || requestedName.contains("|") || requestedName.contains(",")
                        || "ALL".equalsIgnoreCase(requestedName) || clients.containsKey(requestedName)) {
                    send("LOGIN_FAIL|Ten dang nhap khong hop le hoac da ton tai!");
                    return;
                }

                this.username = requestedName;
                clients.put(username, this);
                send("LOGIN_OK|" + username);
                System.out.println("[SERVER] " + username + " da ket noi (" + socket.getInetAddress().getHostAddress() + ")");
                broadcastUserList();

                // 2. Vong lap lang nghe lenh tren kenh Control
                String line;
                while ((line = in.readLine()) != null) {
                    handleCommand(line);
                }
            } catch (IOException e) {
                System.out.println("[SERVER] Mat ket noi voi " + (username != null ? username : "client"));
            } finally {
                if (username != null) {
                    clients.remove(username);
                    broadcastUserList();
                    System.out.println("[SERVER] " + username + " da ngat ket noi.");
                }
                try {
                    socket.close();
                } catch (IOException ignored) {}
            }
        }

        private void handleCommand(String line) {
            String[] parts = line.split("\\|", 5);
            String cmd = parts[0];

            switch (cmd) {
                case "MSG": {
                    // MSG|receiver|noi_dung
                    if (parts.length < 3) return;
                    String receiver = parts[1];
                    String content = line.split("\\|", 3)[2];

                    if ("ALL".equals(receiver)) {
                        for (ClientHandler ch : clients.values()) {
                            ch.send("MSG|" + username + "|ALL|" + content);
                        }
                    } else {
                        ClientHandler target = clients.get(receiver);
                        if (target != null) {
                            target.send("MSG|" + username + "|" + receiver + "|" + content);
                            this.send("MSG|" + username + "|" + receiver + "|" + content);
                        } else {
                            this.send("SYS|Nguoi dung '" + receiver + "' hien khong online.");
                        }
                    }
                    break;
                }
                case "FILE_REQ": {
                    // FILE_REQ|receiver|fileName|fileSize|sha256
                    if (parts.length < 5) return;
                    String receiver = parts[1];
                    String fileName = parts[2];
                    long fileSize;
                    try {
                        fileSize = Long.parseLong(parts[3]);
                    } catch (NumberFormatException e) {
                        this.send("SYS|Kich thuoc file khong hop le.");
                        return;
                    }
                    if (fileSize < 0) {
                        this.send("SYS|Kich thuoc file khong hop le.");
                        return;
                    }
                    String sha256 = parts[4];

                    ClientHandler target = clients.get(receiver);
                    if (target == null) {
                        this.send("SYS|Khong the gui file: '" + receiver + "' khong online.");
                        return;
                    }
                    String transferId = relayManager.createSession(username, receiver, fileName, fileSize);
                    target.send("FILE_OFFER|" + username + "|" + fileName + "|" + fileSize + "|" + transferId + "|" + sha256);
                    this.send("SYS|Da gui yeu cau truyen file '" + fileName + "' den " + receiver + ". Dang cho phan hoi...");
                    break;
                }
                case "FILE_ACCEPT": {
                    // FILE_ACCEPT|sender|transferId
                    if (parts.length < 3) return;
                    String senderName = parts[1];
                    String transferId = parts[2];

                    FileRelayManager.TransferSession session = relayManager.getSession(transferId);
                    ClientHandler senderHandler = clients.get(senderName);
                    if (session != null && senderHandler != null
                            && session.sender.equals(senderName)
                            && session.receiver.equals(username)) {
                        senderHandler.send("FILE_START_SEND|" + transferId + "|" + username + "|" + session.fileName);
                    }
                    break;
                }
                case "FILE_REJECT": {
                    // FILE_REJECT|sender|transferId
                    if (parts.length < 3) return;
                    String senderName = parts[1];
                    String transferId = parts[2];

                    FileRelayManager.TransferSession session = relayManager.getSession(transferId);
                    if (session != null && session.sender.equals(senderName) && session.receiver.equals(username)) {
                        relayManager.removeSession(transferId);
                        ClientHandler senderHandler = clients.get(senderName);
                        if (senderHandler != null) {
                            senderHandler.send("FILE_REJECTED|" + username + "|" + session.fileName);
                        }
                    }
                    break;
                }
            }
        }
    }

    public static void main(String[] args) {
        new ChatServer().start();
    }
}
