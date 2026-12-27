package chatapp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.SecretKey;

/**
 * Chat Server v3.0 (Control Channel - cong 5000):
 * - Trao doi khoa ECDH + ma hoa AES-256-GCM toan bo kenh Control.
 * - Dang ky / Dang nhap bang mat khau (Salted SHA-256 qua UserStore).
 * - Hang doi gui rieng (BlockingQueue + Writer Thread) cho tung Client.
 * - Heartbeat PING/PONG dinh ky (5s gui, 15s timeout).
 * - Lenh LOGOUT tuong minh, huy file giua chung (FILE_CANCEL) va giao tiep ServerGUI.
 *
 * @author Phung Van Hieu (2280600974) - 22DTHH3 (Nhom 02)
 */
public class ChatServer {
    public static final int CONTROL_PORT = 5000;
    public static final int DATA_PORT = 5001;
    private static final long HEARTBEAT_INTERVAL_SEC = 5L;
    private static final long HEARTBEAT_TIMEOUT_MS = 15000L;
    private static final long STALE_SESSION_TIMEOUT_MS = 5L * 60L * 1000L;
    private static final String SHUTDOWN_PILL = new String("__SHUTDOWN_QUEUE__");

    public interface ServerListener {
        void onLog(String level, String message);
        void onUsersChanged(List<UserInfo> users);
        void onTransferUpdated(FileRelayManager.TransferSnapshot snapshot);
        void onStatusChanged(boolean running, int controlPort, int dataPort);
    }

    public static class UserInfo {
        public final String username;
        public final String ipAddress;
        public final long rttMs;
        public final long idleSeconds;

        public UserInfo(String username, String ipAddress, long rttMs, long idleSeconds) {
            this.username = username;
            this.ipAddress = ipAddress;
            this.rttMs = rttMs;
            this.idleSeconds = idleSeconds;
        }
    }

    private final int controlPort;
    private final int dataPort;
    private final UserStore userStore;
    private final ServerListener listener;
    private final ConcurrentHashMap<String, ClientHandler> clients = new ConcurrentHashMap<String, ClientHandler>();
    private final FileRelayManager relayManager;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket serverSocket;
    private ScheduledExecutorService heartbeatScheduler;

    public ChatServer(int controlPort, int dataPort) {
        this(controlPort, dataPort, new UserStore("users.db"), null);
    }

    public ChatServer(int controlPort, int dataPort, UserStore userStore, ServerListener listener) {
        this.controlPort = controlPort;
        this.dataPort = dataPort;
        this.userStore = userStore;
        this.listener = listener;
        this.relayManager = new FileRelayManager(dataPort, new FileRelayManager.RelayListener() {
            @Override
            public void onRelayLog(String level, String message) {
                log(level, "[DATA] " + message);
            }

            @Override
            public void onTransferUpdated(FileRelayManager.TransferSnapshot snapshot) {
                if (ChatServer.this.listener != null) {
                    ChatServer.this.listener.onTransferUpdated(snapshot);
                }
            }
        });
    }

    private void log(String level, String msg) {
        if (listener != null) {
            listener.onLog(level, msg);
        } else {
            System.out.println("[" + level + "] " + msg);
        }
    }

    private void notifyUsersChanged() {
        if (listener == null) {
            return;
        }
        long now = System.currentTimeMillis();
        List<UserInfo> list = new ArrayList<UserInfo>();
        List<String> names = new ArrayList<String>(clients.keySet());
        Collections.sort(names);
        for (String name : names) {
            ClientHandler h = clients.get(name);
            if (h != null) {
                list.add(new UserInfo(
                        name,
                        h.getRemoteIp(),
                        h.getLastRttMs(),
                        Math.max(0L, (now - h.getLastSeenMs()) / 1000L)
                ));
            }
        }
        listener.onUsersChanged(list);
    }

    public void startAsync() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                start();
            }
        }, "ChatServer-Main");
        t.setDaemon(true);
        t.start();
    }

    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            serverSocket = new ServerSocket(controlPort);
            relayManager.start();
            startHeartbeatScheduler();

            if (listener != null) {
                listener.onStatusChanged(true, controlPort, dataPort);
            }
            log("INFO", "Dang lang nghe kenh Chat/Control (ECDH + AES-256-GCM) tai cong " + controlPort);
            log("INFO", "Tai khoan da dang ky trong " + userStore.getDbPath() + ": " + userStore.getUserCount());

            while (running.get()) {
                Socket clientSocket = serverSocket.accept();
                ClientHandler handler = new ClientHandler(clientSocket);
                Thread t = new Thread(handler, "ClientHandler-" + clientSocket.getRemoteSocketAddress());
                t.setDaemon(true);
                t.start();
            }
        } catch (IOException e) {
            if (running.get()) {
                log("ERROR", "Loi Control Server: " + e.getMessage());
            }
        } finally {
            stop();
        }
    }

    private void startHeartbeatScheduler() {
        heartbeatScheduler = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "Server-Heartbeat");
                t.setDaemon(true);
                return t;
            }
        });
        heartbeatScheduler.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                if (!running.get()) {
                    return;
                }
                long now = System.currentTimeMillis();
                for (ClientHandler h : new ArrayList<ClientHandler>(clients.values())) {
                    if (now - h.getLastSeenMs() > HEARTBEAT_TIMEOUT_MS) {
                        log("WARN", "[HEARTBEAT] Timeout '" + h.getUsername() + "' -> dong ket noi.");
                        h.closeConnection("Het thoi gian phan hoi Heartbeat (PING/PONG).");
                    } else {
                        h.send("PING|" + now);
                    }
                }
                relayManager.cleanupStaleSessions(STALE_SESSION_TIMEOUT_MS);
                notifyUsersChanged();
            }
        }, HEARTBEAT_INTERVAL_SEC, HEARTBEAT_INTERVAL_SEC, TimeUnit.SECONDS);
    }

    public void stop() {
        boolean wasRunning = running.getAndSet(false);
        if (heartbeatScheduler != null) {
            heartbeatScheduler.shutdownNow();
            heartbeatScheduler = null;
        }
        if (serverSocket != null && !serverSocket.isClosed()) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        relayManager.stop();
        for (ClientHandler h : new ArrayList<ClientHandler>(clients.values())) {
            h.send("SYS|Server dang tam dung.");
            h.closeConnection("Server da dung.");
        }
        clients.clear();
        notifyUsersChanged();
        if (listener != null && wasRunning) {
            listener.onStatusChanged(false, controlPort, dataPort);
        }
        if (wasRunning) {
            log("INFO", "Server da dung an toan.");
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    public boolean kickUser(String username) {
        ClientHandler h = clients.get(username);
        if (h == null) {
            return false;
        }
        h.send("SYS|Ban da bi ngat ket noi boi Quan tri vien Server.");
        h.closeConnection("Bi ngat ket noi boi Quan tri vien.");
        log("WARN", "Da ngat ket noi nguoi dung '" + username + "'.");
        return true;
    }

    private void broadcastUserList() {
        List<String> names = new ArrayList<String>(clients.keySet());
        Collections.sort(names);
        StringBuilder sb = new StringBuilder("USER_LIST|");
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(names.get(i));
        }
        String packet = sb.toString();
        for (ClientHandler h : clients.values()) {
            h.send(packet);
        }
        notifyUsersChanged();
    }

    private String sanitizeFileName(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "file.bin";
        }
        String clean = raw.replace('\\', '/');
        int idx = clean.lastIndexOf('/');
        if (idx >= 0) {
            clean = clean.substring(idx + 1);
        }
        clean = clean.replaceAll("[<>:\"/\\\\|?*\\r\\n]", "_").trim();
        return clean.isEmpty() ? "file.bin" : clean;
    }

    private class ClientHandler implements Runnable {
        private final Socket socket;
        private BufferedReader rawIn;
        private PrintWriter rawOut;
        private SecretKey controlKey;
        private final BlockingQueue<String> sendQueue = new LinkedBlockingQueue<String>(1024);
        private final AtomicBoolean active = new AtomicBoolean(true);
        private Thread writerThread;
        private volatile String username;
        private volatile long lastSeenMs = System.currentTimeMillis();
        private volatile long lastRttMs = 0L;

        public ClientHandler(Socket socket) {
            this.socket = socket;
        }

        public String getUsername() {
            return username;
        }

        public String getRemoteIp() {
            return socket.getInetAddress() != null ? socket.getInetAddress().getHostAddress() : "?";
        }

        public long getLastSeenMs() {
            return lastSeenMs;
        }

        public long getLastRttMs() {
            return lastRttMs;
        }

        /**
         * Day thong diep vao hang doi gui rieng (khong chan luong goi, chong xen lan du lieu).
         */
        public void send(String plaintextCommand) {
            if (!active.get() || controlKey == null) {
                return;
            }
            if (!sendQueue.offer(plaintextCommand)) {
                log("WARN", "Hang doi gui cua '" + username + "' bi day -> dong ket noi.");
                closeConnection("Hang doi gui bi tran.");
            }
        }

        private void startWriterThread() {
            writerThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        while (true) {
                            String item = sendQueue.poll(1, TimeUnit.SECONDS);
                            if (item == null) {
                                if (!active.get()) {
                                    break;
                                }
                                continue;
                            }
                            if (item == SHUTDOWN_PILL) {
                                break;
                            }
                            String encrypted = CryptoUtil.encryptLine(controlKey, item);
                            rawOut.println(encrypted);
                            if (rawOut.checkError()) {
                                closeConnection("Loi ghi socket.");
                                break;
                            }
                        }
                    } catch (InterruptedException ignored) {
                    } catch (Exception e) {
                        if (active.get()) {
                            log("ERROR", "Loi ma hoa / gui cho '" + username + "': " + e.getMessage());
                            closeConnection("Loi ma hoa kenh Control.");
                        }
                    }
                }
            }, "Writer-" + getRemoteIp() + ":" + socket.getPort());
            writerThread.setDaemon(true);
            writerThread.start();
        }

        @Override
        public void run() {
            try {
                socket.setSoTimeout(60000);
                rawIn = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                rawOut = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);

                // 1. Trao doi khoa ECDH (secp256r1)
                KeyPair serverKp = CryptoUtil.generateEcKeyPair();
                rawOut.println("KEY_EXCHANGE|" + CryptoUtil.encodePublicKey(serverKp.getPublic()));
                if (rawOut.checkError()) {
                    closeConnection("Loi gui khoa cong khai.");
                    return;
                }
                String clientKx = rawIn.readLine();
                if (clientKx == null || !clientKx.startsWith("KEY_EXCHANGE|")) {
                    closeConnection("Handshake ECDH khong hop le.");
                    return;
                }
                String clientPubB64 = clientKx.substring("KEY_EXCHANGE|".length()).trim();
                controlKey = CryptoUtil.deriveAesKey(serverKp.getPrivate(), clientPubB64, "CHAT-CONTROL-V3");
                startWriterThread();

                // 2. Xac thuc tai khoan (da ma hoa AES-256-GCM)
                String encAuthLine = rawIn.readLine();
                if (encAuthLine == null) {
                    closeConnection("Client ngat ket noi truoc khi dang nhap.");
                    return;
                }
                String authLine = CryptoUtil.decryptLine(controlKey, encAuthLine);
                if (!handleAuth(authLine)) {
                    // Cho phep writer thread gui AUTH_FAIL truoc khi dong socket
                    Thread.sleep(150);
                    closeConnection("Xac thuc that bai.");
                    return;
                }

                // 3. Sau khi dang nhap thanh cong: bat timeout 25s (Heartbeat PING moi 5s)
                socket.setSoTimeout(25000);
                lastSeenMs = System.currentTimeMillis();

                String encLine;
                while (active.get() && (encLine = rawIn.readLine()) != null) {
                    lastSeenMs = System.currentTimeMillis();
                    String plainLine = CryptoUtil.decryptLine(controlKey, encLine);
                    handleCommand(plainLine);
                }
            } catch (Exception e) {
                if (active.get() && running.get()) {
                    String who = (username != null) ? username : getRemoteIp();
                    log("WARN", "Ket noi voi '" + who + "' ket thuc: " + e.getMessage());
                }
            } finally {
                closeConnection("Dong ket noi.");
            }
        }

        private boolean handleAuth(String line) {
            String[] parts = line.split("\\|", 3);
            if (parts.length < 3) {
                send("AUTH_FAIL|Lenh xac thuc khong hop le.");
                return false;
            }
            String cmd = parts[0];
            String reqUser = parts[1].trim();
            String password = parts[2];

            UserStore.AuthOutcome outcome;
            if ("AUTH_REGISTER".equals(cmd)) {
                outcome = userStore.register(reqUser, password);
            } else if ("AUTH_LOGIN".equals(cmd)) {
                outcome = userStore.authenticate(reqUser, password);
            } else {
                send("AUTH_FAIL|Yeu cau dang nhap/dang ky truoc khi su dung.");
                return false;
            }

            if (!outcome.success) {
                send("AUTH_FAIL|" + outcome.message);
                log("WARN", "Xac thuc that bai cho '" + reqUser + "' (" + getRemoteIp() + "): " + outcome.message);
                return false;
            }

            if (clients.putIfAbsent(reqUser, this) != null) {
                send("AUTH_FAIL|Tai khoan '" + reqUser + "' dang online o noi khac.");
                return false;
            }

            this.username = reqUser;
            send("AUTH_OK|" + username);
            send("SYS|Da kich hoat kenh ma hoa ECDH + AES-256-GCM.");
            log("INFO", "'" + username + "' (" + getRemoteIp() + ") da " +
                    ("AUTH_REGISTER".equals(cmd) ? "dang ky & dang nhap." : "dang nhap."));
            broadcastUserList();
            return true;
        }

        private void handleCommand(String line) {
            String[] parts = line.split("\\|", 2);
            String cmd = parts[0];

            switch (cmd) {
                case "PONG": {
                    if (parts.length >= 2) {
                        try {
                            long sentTs = Long.parseLong(parts[1]);
                            lastRttMs = Math.max(0L, System.currentTimeMillis() - sentTs);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    break;
                }
                case "PING": {
                    String ts = (parts.length >= 2) ? parts[1] : String.valueOf(System.currentTimeMillis());
                    send("PONG|" + ts);
                    break;
                }
                case "LOGOUT": {
                    log("INFO", "[LOGOUT] '" + username + "' chu dong dang xuat.");
                    send("SYS|Da dang xuat thanh cong.");
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException ignored) {
                    }
                    closeConnection("Nguoi dung dang xuat.");
                    break;
                }
                case "MSG": {
                    String[] mp = line.split("\\|", 3);
                    if (mp.length < 3) {
                        return;
                    }
                    String receiver = mp[1];
                    String content = mp[2].replace('\r', ' ').replace('\n', ' ');
                    if ("ALL".equals(receiver)) {
                        String packet = "MSG|" + username + "|ALL|" + content;
                        for (ClientHandler h : clients.values()) {
                            h.send(packet);
                        }
                        log("INFO", "[ALL] " + username + ": " + content);
                    } else {
                        ClientHandler target = clients.get(receiver);
                        if (target == null) {
                            send("SYS|Nguoi dung '" + receiver + "' khong online.");
                            return;
                        }
                        String packet = "MSG|" + username + "|" + receiver + "|" + content;
                        target.send(packet);
                        if (!receiver.equals(username)) {
                            send(packet);
                        }
                        log("INFO", "[1-1] " + username + " -> " + receiver + ": " + content);
                    }
                    break;
                }
                case "FILE_REQ": {
                    // FILE_REQ|receiver|fileName|fileSize|sha256|senderPubB64
                    String[] fp = line.split("\\|", 6);
                    if (fp.length < 6) {
                        send("SYS|Yeu cau truyen file khong hop le.");
                        return;
                    }
                    String receiver = fp[1];
                    String fileName = sanitizeFileName(fp[2]);
                    long fileSize;
                    try {
                        fileSize = Long.parseLong(fp[3]);
                    } catch (NumberFormatException e) {
                        send("SYS|Kich thuoc file khong hop le.");
                        return;
                    }
                    if (fileSize < 0) {
                        send("SYS|Kich thuoc file khong hop le.");
                        return;
                    }
                    if (receiver.equals(username)) {
                        send("SYS|Khong the tu gui file cho chinh minh.");
                        return;
                    }
                    String sha256 = fp[4];
                    String senderPubB64 = fp[5];

                    ClientHandler target = clients.get(receiver);
                    if (target == null) {
                        send("SYS|Khong the gui file: '" + receiver + "' khong online.");
                        return;
                    }
                    String transferId = relayManager.createSession(username, receiver, fileName, fileSize);
                    send("FILE_PENDING|" + transferId + "|" + receiver + "|" + fileName);
                    target.send("FILE_OFFER|" + username + "|" + fileName + "|" + fileSize + "|" + transferId + "|" + sha256 + "|" + senderPubB64);
                    send("SYS|Da gui yeu cau truyen file '" + fileName + "' den " + receiver + " (ma phien: " + transferId + "). Dang cho phan hoi...");
                    log("INFO", "FILE_REQ " + username + " -> " + receiver + " '" + fileName + "' (" + fileSize + " B, id=" + transferId + ")");
                    break;
                }
                case "FILE_ACCEPT": {
                    // FILE_ACCEPT|sender|transferId|receiverPubB64
                    String[] ap = line.split("\\|", 4);
                    if (ap.length < 4) {
                        return;
                    }
                    String sender = ap[1];
                    String transferId = ap[2];
                    String receiverPubB64 = ap[3];

                    FileRelayManager.TransferSession session = relayManager.getSession(transferId);
                    if (session == null || session.cancelled.get()
                            || !username.equals(session.receiver) || !sender.equals(session.sender)) {
                        send("SYS|Phien truyen file khong ton tai hoac da bi huy.");
                        return;
                    }
                    ClientHandler senderHandler = clients.get(sender);
                    if (senderHandler == null) {
                        relayManager.cancelSession(transferId, "Nguoi gui da ngat ket noi.");
                        send("SYS|Nguoi gui '" + sender + "' da offline.");
                        return;
                    }
                    relayManager.markAccepted(transferId);
                    senderHandler.send("FILE_START_SEND|" + transferId + "|" + username + "|" + session.fileName + "|" + receiverPubB64);
                    break;
                }
                case "FILE_REJECT": {
                    // FILE_REJECT|sender|transferId
                    String[] rp = line.split("\\|", 3);
                    if (rp.length < 3) {
                        return;
                    }
                    String sender = rp[1];
                    String transferId = rp[2];

                    FileRelayManager.TransferSession session = relayManager.getSession(transferId);
                    if (session == null || !username.equals(session.receiver) || !sender.equals(session.sender)) {
                        return;
                    }
                    relayManager.removeAndMarkRejected(transferId);
                    ClientHandler senderHandler = clients.get(sender);
                    if (senderHandler != null) {
                        senderHandler.send("FILE_REJECTED|" + username + "|" + session.fileName + "|" + transferId);
                    }
                    log("INFO", "'" + username + "' tu choi nhan file '" + session.fileName + "' (id=" + transferId + ").");
                    break;
                }
                case "FILE_CANCEL": {
                    // FILE_CANCEL|peer|transferId
                    String[] cp = line.split("\\|", 3);
                    if (cp.length < 3) {
                        return;
                    }
                    String transferId = cp[2];
                    FileRelayManager.TransferSession session = relayManager.getSession(transferId);
                    if (session == null) {
                        return;
                    }
                    if (!username.equals(session.sender) && !username.equals(session.receiver)) {
                        return;
                    }
                    String peer = username.equals(session.sender) ? session.receiver : session.sender;
                    relayManager.cancelSession(transferId, "Huy boi " + username);

                    ClientHandler peerHandler = clients.get(peer);
                    if (peerHandler != null) {
                        peerHandler.send("FILE_CANCELLED|" + transferId + "|" + username + "|" + session.fileName);
                    }
                    send("FILE_CANCELLED|" + transferId + "|" + username + "|" + session.fileName);
                    break;
                }
                default:
                    send("SYS|Lenh khong duoc ho tro: " + cmd);
                    break;
            }
        }

        public void closeConnection(String reason) {
            if (!active.compareAndSet(true, false)) {
                return;
            }
            sendQueue.offer(SHUTDOWN_PILL);
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            if (username != null) {
                boolean removed = clients.remove(username, this);
                if (removed) {
                    List<FileRelayManager.TransferSession> cancelled =
                            relayManager.cancelSessionsForUser(username, "Nguoi dung ngat ket noi: " + reason);
                    for (FileRelayManager.TransferSession s : cancelled) {
                        String other = username.equals(s.sender) ? s.receiver : s.sender;
                        ClientHandler otherHandler = clients.get(other);
                        if (otherHandler != null) {
                            otherHandler.send("FILE_CANCELLED|" + s.transferId + "|" + username + "|" + s.fileName);
                        }
                    }
                    log("INFO", "'" + username + "' da roi khoi he thong (" + reason + ").");
                    broadcastUserList();
                }
            }
        }
    }

    public static void main(String[] args) {
        ChatServer server = new ChatServer(CONTROL_PORT, DATA_PORT);
        server.start();
    }
}
