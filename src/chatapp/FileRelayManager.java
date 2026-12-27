package chatapp;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Quan ly Kenh du lieu (Data Channel - cong 5001).
 * Trung chuyen End-to-End cac khung ma hoa AES-256-GCM (Server khong doc duoc noi dung file),
 * ho tro huy phien giua chung (cancelSession) va cap nhat trang thai cho ServerGUI.
 *
 * @author Phung Van Hieu (2280600974) - 22DTHH3 (Nhom 02)
 */
public class FileRelayManager {
    public static final int MAX_ENCRYPTED_FRAME_BYTES = 131072; // 128 KB (64 KB plain + 28 B GCM overhead)
    private static final int GCM_OVERHEAD_BYTES = 28; // 12 IV + 16 Tag

    public interface RelayListener {
        void onRelayLog(String level, String message);
        void onTransferUpdated(TransferSnapshot snapshot);
    }

    public static class TransferSnapshot {
        public final String transferId;
        public final String sender;
        public final String receiver;
        public final String fileName;
        public final long fileSize;
        public final long bytesRelayed;
        public final int percent;
        public final String status;

        public TransferSnapshot(String transferId, String sender, String receiver,
                                String fileName, long fileSize, long bytesRelayed,
                                int percent, String status) {
            this.transferId = transferId;
            this.sender = sender;
            this.receiver = receiver;
            this.fileName = fileName;
            this.fileSize = fileSize;
            this.bytesRelayed = bytesRelayed;
            this.percent = percent;
            this.status = status;
        }
    }

    public static class TransferSession {
        public final String transferId;
        public final String sender;
        public final String receiver;
        public final String fileName;
        public final long fileSize;
        public final long createdAtMs;
        public Socket senderSocket;
        public Socket receiverSocket;
        public boolean started = false;
        public final AtomicBoolean cancelled = new AtomicBoolean(false);
        public final AtomicLong bytesRelayed = new AtomicLong(0);
        public volatile String status = "CHO PHAN HOI";
        public volatile int lastPercent = 0;

        public TransferSession(String transferId, String sender, String receiver, String fileName, long fileSize) {
            this.transferId = transferId;
            this.sender = sender;
            this.receiver = receiver;
            this.fileName = fileName;
            this.fileSize = fileSize;
            this.createdAtMs = System.currentTimeMillis();
        }

        public TransferSnapshot toSnapshot() {
            return new TransferSnapshot(
                    transferId, sender, receiver, fileName, fileSize,
                    bytesRelayed.get(), lastPercent, status
            );
        }
    }

    private final int dataPort;
    private final ConcurrentHashMap<String, TransferSession> sessions = new ConcurrentHashMap<String, TransferSession>();
    private final RelayListener listener;
    private volatile boolean running = false;
    private ServerSocket serverSocket;

    public FileRelayManager(int dataPort) {
        this(dataPort, null);
    }

    public FileRelayManager(int dataPort, RelayListener listener) {
        this.dataPort = dataPort;
        this.listener = listener;
    }

    private void log(String level, String msg) {
        if (listener != null) {
            listener.onRelayLog(level, msg);
        } else {
            System.out.println("[DATA SERVER] " + msg);
        }
    }

    private void notifyUpdate(TransferSession session) {
        if (listener != null) {
            listener.onTransferUpdated(session.toSnapshot());
        }
    }

    public String createSession(String sender, String receiver, String fileName, long fileSize) {
        String transferId = UUID.randomUUID().toString().substring(0, 8);
        TransferSession session = new TransferSession(transferId, sender, receiver, fileName, fileSize);
        sessions.put(transferId, session);
        notifyUpdate(session);
        return transferId;
    }

    public TransferSession getSession(String transferId) {
        return sessions.get(transferId);
    }

    public void markAccepted(String transferId) {
        TransferSession session = sessions.get(transferId);
        if (session != null && !session.cancelled.get()) {
            session.status = "DA CHAP NHAN";
            notifyUpdate(session);
        }
    }

    public TransferSession removeAndMarkRejected(String transferId) {
        TransferSession session = sessions.remove(transferId);
        if (session != null) {
            session.cancelled.set(true);
            session.status = "TU CHOI";
            closeSocketsQuietly(session);
            notifyUpdate(session);
        }
        return session;
    }

    public TransferSession cancelSession(String transferId, String reason) {
        TransferSession session = sessions.remove(transferId);
        if (session != null) {
            session.cancelled.set(true);
            session.status = "DA HUY";
            closeSocketsQuietly(session);
            log("WARN", "Da huy phien " + transferId + " ('" + session.fileName + "'): " + reason);
            notifyUpdate(session);
        }
        return session;
    }

    public List<TransferSession> cancelSessionsForUser(String username, String reason) {
        List<TransferSession> affected = new ArrayList<TransferSession>();
        for (TransferSession s : new ArrayList<TransferSession>(sessions.values())) {
            if (username.equals(s.sender) || username.equals(s.receiver)) {
                TransferSession removed = cancelSession(s.transferId, reason);
                if (removed != null) {
                    affected.add(removed);
                }
            }
        }
        return affected;
    }

    public void cleanupStaleSessions(long maxWaitingAgeMs) {
        long now = System.currentTimeMillis();
        for (TransferSession s : new ArrayList<TransferSession>(sessions.values())) {
            boolean waiting;
            synchronized (s) {
                waiting = !s.started;
            }
            if (waiting && (now - s.createdAtMs > maxWaitingAgeMs)) {
                cancelSession(s.transferId, "Het thoi gian cho phan hoi");
            }
        }
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        Thread serverThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    serverSocket = new ServerSocket(dataPort);
                    log("INFO", "Dang lang nghe kenh truyen file (E2EE relay) tai cong " + dataPort);
                    while (running) {
                        final Socket socket = serverSocket.accept();
                        Thread handler = new Thread(new Runnable() {
                            @Override
                            public void run() {
                                handleDataConnection(socket);
                            }
                        }, "DataConn-" + socket.getPort());
                        handler.setDaemon(true);
                        handler.start();
                    }
                } catch (IOException e) {
                    if (running) {
                        log("ERROR", "Loi Data Server: " + e.getMessage());
                    }
                } finally {
                    stop();
                }
            }
        }, "FileRelayManager-" + dataPort);
        serverThread.setDaemon(true);
        serverThread.start();
    }

    public void stop() {
        running = false;
        if (serverSocket != null && !serverSocket.isClosed()) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        for (String id : new ArrayList<String>(sessions.keySet())) {
            cancelSession(id, "Server dung hoat dong");
        }
    }

    private void handleDataConnection(Socket socket) {
        try {
            socket.setSoTimeout(60000);
            DataInputStream dis = new DataInputStream(socket.getInputStream());
            String header = dis.readUTF();
            String[] parts = header.split("\\|", 2);
            if (parts.length != 2) {
                socket.close();
                return;
            }
            String role = parts[0];
            String transferId = parts[1];

            TransferSession session = sessions.get(transferId);
            if (session == null || session.cancelled.get()) {
                socket.close();
                return;
            }

            boolean readyToRelay = false;
            synchronized (session) {
                if (session.cancelled.get() || session.started) {
                    socket.close();
                    return;
                }
                if ("SENDER".equals(role)) {
                    if (session.senderSocket != null) {
                        socket.close();
                        return;
                    }
                    session.senderSocket = socket;
                } else if ("RECEIVER".equals(role)) {
                    if (session.receiverSocket != null) {
                        socket.close();
                        return;
                    }
                    session.receiverSocket = socket;
                } else {
                    socket.close();
                    return;
                }

                if (session.senderSocket != null && session.receiverSocket != null) {
                    session.started = true;
                    session.status = "DANG TRUYEN";
                    readyToRelay = true;
                }
            }

            if (readyToRelay) {
                notifyUpdate(session);
                relayEncryptedFrames(session);
            }
        } catch (IOException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            log("ERROR", "Loi ket noi kenh du lieu: " + e.getMessage());
        }
    }

    private void relayEncryptedFrames(TransferSession session) {
        log("INFO", "[RELAY] Bat dau E2EE '" + session.fileName + "' ("
                + session.sender + " -> " + session.receiver + ", id=" + session.transferId + ")");
        try (Socket sSock = session.senderSocket;
             Socket rSock = session.receiverSocket;
             DataInputStream dis = new DataInputStream(sSock.getInputStream());
             DataOutputStream dos = new DataOutputStream(rSock.getOutputStream())) {

            long estimatedPlainRelayed = 0;
            int lastNotifiedPercent = -1;

            while (estimatedPlainRelayed < session.fileSize && !session.cancelled.get()) {
                int frameLen = dis.readInt();
                if (frameLen <= 0 || frameLen > MAX_ENCRYPTED_FRAME_BYTES) {
                    throw new IOException("Kich thuoc khung ma hoa khong hop le: " + frameLen);
                }
                byte[] frame = new byte[frameLen];
                dis.readFully(frame);

                dos.writeInt(frameLen);
                dos.write(frame);
                dos.flush();

                long plainChunk = Math.max(0L, frameLen - GCM_OVERHEAD_BYTES);
                estimatedPlainRelayed = Math.min(session.fileSize, estimatedPlainRelayed + plainChunk);
                session.bytesRelayed.set(estimatedPlainRelayed);

                int percent = (session.fileSize == 0) ? 100
                        : (int) Math.min(100L, (estimatedPlainRelayed * 100L) / session.fileSize);
                session.lastPercent = percent;
                if (percent >= lastNotifiedPercent + 5 || percent == 100) {
                    lastNotifiedPercent = percent;
                    notifyUpdate(session);
                }
            }

            if (session.cancelled.get()) {
                session.status = "DA HUY";
                log("WARN", "[RELAY] Phien " + session.transferId + " da bi huy giua chung.");
            } else if (session.fileSize == 0 || estimatedPlainRelayed >= session.fileSize) {
                session.bytesRelayed.set(session.fileSize);
                session.lastPercent = 100;
                session.status = "HOAN TAT";
                log("INFO", "[RELAY] Hoan tat phien " + session.transferId
                        + " (" + session.bytesRelayed.get() + "/" + session.fileSize + " bytes)");
            } else {
                session.status = "THAT BAI";
                log("WARN", "[RELAY] Phien " + session.transferId + " ket thuc som.");
            }
        } catch (IOException e) {
            if (session.cancelled.get()) {
                session.status = "DA HUY";
            } else {
                session.status = "GIAN DOAN";
                log("ERROR", "[RELAY] Phien " + session.transferId + " bi gian doan: " + e.getMessage());
            }
        } finally {
            sessions.remove(session.transferId, session);
            closeSocketsQuietly(session);
            notifyUpdate(session);
        }
    }

    private void closeSocketsQuietly(TransferSession session) {
        synchronized (session) {
            if (session.senderSocket != null) {
                try {
                    session.senderSocket.close();
                } catch (IOException ignored) {
                }
            }
            if (session.receiverSocket != null) {
                try {
                    session.receiverSocket.close();
                } catch (IOException ignored) {
                }
            }
        }
    }
}
