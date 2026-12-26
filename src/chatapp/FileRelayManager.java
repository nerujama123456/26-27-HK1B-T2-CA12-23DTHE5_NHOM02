package chatapp;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Quan ly kenh du lieu (Data Channel - cong 5001), ghep cap va trung chuyen byte.
 * @author Phung Van Hieu (2280600974) - 22DTHH3 (Nhom 02)
 */
public class FileRelayManager {
    private final int dataPort;
    private final ConcurrentHashMap<String, TransferSession> sessions = new ConcurrentHashMap<>();

    public static class TransferSession {
        public final String transferId;
        public final String sender;
        public final String receiver;
        public final String fileName;
        public final long fileSize;
        public Socket senderSocket;
        public Socket receiverSocket;

        public TransferSession(String transferId, String sender, String receiver, String fileName, long fileSize) {
            this.transferId = transferId;
            this.sender = sender;
            this.receiver = receiver;
            this.fileName = fileName;
            this.fileSize = fileSize;
        }
    }

    public FileRelayManager(int dataPort) {
        this.dataPort = dataPort;
    }

    public String createSession(String sender, String receiver, String fileName, long fileSize) {
        String id = UUID.randomUUID().toString().substring(0, 8);
        sessions.put(id, new TransferSession(id, sender, receiver, fileName, fileSize));
        return id;
    }

    public TransferSession getSession(String id) {
        return sessions.get(id);
    }

    public TransferSession removeSession(String id) {
        return sessions.remove(id);
    }

    public void start() {
        Thread serverThread = new Thread(() -> {
            try (ServerSocket dataServer = new ServerSocket(dataPort)) {
                System.out.println("[DATA SERVER] Dang lang nghe kenh truyen file tai cong " + dataPort);
                while (true) {
                    Socket socket = dataServer.accept();
                    new Thread(() -> handleDataConnection(socket)).start();
                }
            } catch (IOException e) {
                System.err.println("[DATA SERVER] Loi: " + e.getMessage());
            }
        });
        serverThread.setDaemon(true);
        serverThread.start();
    }

    private void handleDataConnection(Socket socket) {
        try {
            DataInputStream dis = new DataInputStream(socket.getInputStream());
            String header = dis.readUTF(); // Dinh dang: SENDER|transferId hoac RECEIVER|transferId
            String[] parts = header.split("\\|", 2);
            if (parts.length < 2) {
                socket.close();
                return;
            }

            String role = parts[0];
            String transferId = parts[1];
            TransferSession session = sessions.get(transferId);

            if (session == null) {
                socket.close();
                return;
            }

            boolean readyToRelay = false;
            synchronized (session) {
                if ("SENDER".equals(role)) {
                    session.senderSocket = socket;
                } else if ("RECEIVER".equals(role)) {
                    session.receiverSocket = socket;
                } else {
                    socket.close();
                    return;
                }

                if (session.senderSocket != null && session.receiverSocket != null) {
                    readyToRelay = true;
                }
            }

            if (readyToRelay) {
                sessions.remove(transferId);
                relayBytes(session);
            }
        } catch (IOException e) {
            System.err.println("[DATA SERVER] Loi ket noi kenh du lieu: " + e.getMessage());
            try {
                socket.close();
            } catch (IOException ignored) {}
        }
    }

    private void relayBytes(TransferSession session) {
        System.out.println("[RELAY] Bat dau trung chuyen file '" + session.fileName + "' ("
                + session.sender + " -> " + session.receiver + ")");
        try (Socket sSock = session.senderSocket;
             Socket rSock = session.receiverSocket;
             InputStream in = sSock.getInputStream();
             OutputStream out = rSock.getOutputStream()) {

            byte[] buffer = new byte[65536]; // 64 KB moi chunk
            long totalRelayed = 0;

            while (totalRelayed < session.fileSize) {
                int toRead = (int) Math.min(buffer.length, session.fileSize - totalRelayed);
                int bytesRead = in.read(buffer, 0, toRead);
                if (bytesRead == -1) {
                    break;
                }
                out.write(buffer, 0, bytesRead);
                totalRelayed += bytesRead;
            }
            out.flush();
            System.out.println("[RELAY] Hoan tat phien " + session.transferId
                    + " (" + totalRelayed + "/" + session.fileSize + " bytes)");
        } catch (IOException e) {
            System.err.println("[RELAY] Phien " + session.transferId + " bi gian doan: " + e.getMessage());
        }
    }
}
