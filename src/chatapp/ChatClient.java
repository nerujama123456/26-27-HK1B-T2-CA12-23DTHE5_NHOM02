package chatapp;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.SecretKey;

/**
 * Client v3.0:
 * - Kenh Control (cong 5000): ECDH + AES-256-GCM, hang doi gui rieng (BlockingQueue),
 *   dang nhap/dang ky mat khau (Salted SHA-256 phia Server), Heartbeat PONG va lenh LOGOUT.
 * - Kenh Data (cong 5001): Ma hoa End-to-End AES-256-GCM theo khoi 64 KB,
 *   SHA-256 single-pass, ghi file tam .part va ho tro huy phien giua chung (FILE_CANCEL).
 *
 * @author Phan Van Thang (2280603010) - 22DTHH3 (Nhom 02)
 */
public class ChatClient {
    private static final int PLAIN_CHUNK_SIZE = 65536; // 64 KB
    private static final int MAX_ENCRYPTED_FRAME_BYTES = 131072; // 128 KB
    private static final String SHUTDOWN_PILL = new String("__CLIENT_SHUTDOWN__");

    public interface ClientListener {
        void onMessageReceived(String sender, String receiver, String content);
        void onSystemMessage(String message);
        void onUserListUpdated(String[] users);
        void onFileOffer(String sender, String fileName, long fileSize, String transferId, String expectedSha256, String senderPubB64);
        void onTransferProgress(String transferId, String label, int percent, boolean active);
        void onHeartbeat(long rttMs);
        void onDisconnected(String reason);
    }

    public static class AuthResult {
        public final boolean ok;
        public final String message;

        public AuthResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }
    }

    private static class PendingUpload {
        final String receiver;
        final String fileName;
        final File file;
        final KeyPair dataKp;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile String transferId;

        PendingUpload(String receiver, String fileName, File file, KeyPair dataKp) {
            this.receiver = receiver;
            this.fileName = fileName;
            this.file = file;
            this.dataKp = dataKp;
        }
    }

    private static class ActiveTransfer {
        final String transferId;
        final String peer;
        final String fileName;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile Socket dataSocket;

        ActiveTransfer(String transferId, String peer, String fileName) {
            this.transferId = transferId;
            this.peer = peer;
            this.fileName = fileName;
        }
    }

    private final String host;
    private final int controlPort;
    private final int dataPort;
    private final ClientListener listener;

    private Socket controlSocket;
    private BufferedReader rawIn;
    private PrintWriter rawOut;
    private SecretKey controlKey;
    private final BlockingQueue<String> sendQueue = new LinkedBlockingQueue<String>(1024);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean disconnectNotified = new AtomicBoolean(false);
    private String username;
    private volatile long lastPingAtMs = 0L;

    // Quan ly cac yeu cau gui file dang cho Server cap transferId
    private final ConcurrentHashMap<String, Deque<PendingUpload>> awaitingIdQueue = new ConcurrentHashMap<String, Deque<PendingUpload>>();
    private final ConcurrentHashMap<String, PendingUpload> pendingById = new ConcurrentHashMap<String, PendingUpload>();
    private final ConcurrentHashMap<String, ActiveTransfer> activeTransfers = new ConcurrentHashMap<String, ActiveTransfer>();

    public ChatClient(String host, int controlPort, int dataPort, ClientListener listener) {
        this.host = host;
        this.controlPort = controlPort;
        this.dataPort = dataPort;
        this.listener = listener;
    }

    public String getUsername() {
        return username;
    }

    public static String calculateSHA256(File file) throws Exception {
        return CryptoUtil.calculateSHA256(file);
    }

    private void enqueue(String plaintextCommand) {
        if (!running.get() || controlKey == null) {
            return;
        }
        sendQueue.offer(plaintextCommand);
    }

    public AuthResult connectAndAuth(String user, String password, boolean isRegister) {
        try {
            controlSocket = new Socket(host, controlPort);
            controlSocket.setSoTimeout(15000);
            rawIn = new BufferedReader(new InputStreamReader(controlSocket.getInputStream(), StandardCharsets.UTF_8));
            rawOut = new PrintWriter(new OutputStreamWriter(controlSocket.getOutputStream(), StandardCharsets.UTF_8), true);

            // 1. Trao doi khoa ECDH
            String serverKx = rawIn.readLine();
            if (serverKx == null || !serverKx.startsWith("KEY_EXCHANGE|")) {
                closeSocketQuietly();
                return new AuthResult(false, "Server khong ho tro giao thuc ma hoa ECDH (v3.0).");
            }
            String serverPubB64 = serverKx.substring("KEY_EXCHANGE|".length()).trim();
            KeyPair clientKp = CryptoUtil.generateEcKeyPair();
            rawOut.println("KEY_EXCHANGE|" + CryptoUtil.encodePublicKey(clientKp.getPublic()));
            if (rawOut.checkError()) {
                closeSocketQuietly();
                return new AuthResult(false, "Khong gui duoc khoa cong khai den Server.");
            }
            controlKey = CryptoUtil.deriveAesKey(clientKp.getPrivate(), serverPubB64, "CHAT-CONTROL-V3");

            // 2. Gui lenh dang nhap / dang ky da ma hoa AES-256-GCM
            String cmd = (isRegister ? "AUTH_REGISTER|" : "AUTH_LOGIN|") + user.trim() + "|" + password;
            rawOut.println(CryptoUtil.encryptLine(controlKey, cmd));
            if (rawOut.checkError()) {
                closeSocketQuietly();
                return new AuthResult(false, "Khong gui duoc thong tin xac thuc.");
            }

            String encResp = rawIn.readLine();
            if (encResp == null) {
                closeSocketQuietly();
                return new AuthResult(false, "Server dong ket noi khi xac thuc.");
            }
            String resp = CryptoUtil.decryptLine(controlKey, encResp);
            if (resp.startsWith("AUTH_OK|")) {
                this.username = resp.substring("AUTH_OK|".length());
                controlSocket.setSoTimeout(25000); // Heartbeat PING moi 5s
                running.set(true);
                startWriterThread();
                startControlListener();
                return new AuthResult(true, "Ket noi an toan (ECDH + AES-256-GCM) thanh cong.");
            }
            String errMsg = resp.startsWith("AUTH_FAIL|") ? resp.substring("AUTH_FAIL|".length()) : resp;
            closeSocketQuietly();
            return new AuthResult(false, errMsg);
        } catch (Exception e) {
            closeSocketQuietly();
            return new AuthResult(false, "Loi ket noi: " + e.getMessage());
        }
    }

    private void startWriterThread() {
        Thread writer = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (true) {
                        String item = sendQueue.poll(1, TimeUnit.SECONDS);
                        if (item == null) {
                            if (!running.get()) {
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
                            handleDisconnect("Mat ket noi ghi den Server.");
                            break;
                        }
                    }
                } catch (InterruptedException ignored) {
                } catch (Exception e) {
                    if (running.get()) {
                        handleDisconnect("Loi ma hoa kenh Control: " + e.getMessage());
                    }
                }
            }
        }, "Client-Writer");
        writer.setDaemon(true);
        writer.start();
    }

    private void startControlListener() {
        Thread reader = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String encLine;
                    while (running.get() && (encLine = rawIn.readLine()) != null) {
                        String line = CryptoUtil.decryptLine(controlKey, encLine);
                        handleIncomingCommand(line);
                    }
                    if (running.get()) {
                        handleDisconnect("Server da dong ket noi.");
                    }
                } catch (Exception e) {
                    if (running.get()) {
                        handleDisconnect("Mat ket noi voi Server: " + e.getMessage());
                    }
                }
            }
        }, "Client-ControlReader");
        reader.setDaemon(true);
        reader.start();
    }

    private void handleIncomingCommand(String line) {
        String[] parts = line.split("\\|", 2);
        String cmd = parts[0];

        switch (cmd) {
            case "PING": {
                String ts = (parts.length >= 2) ? parts[1] : String.valueOf(System.currentTimeMillis());
                enqueue("PONG|" + ts);
                long now = System.currentTimeMillis();
                long interval = (lastPingAtMs == 0L) ? 0L : Math.max(0L, now - lastPingAtMs);
                lastPingAtMs = now;
                listener.onHeartbeat(interval);
                break;
            }
            case "USER_LIST": {
                String listStr = (parts.length >= 2) ? parts[1] : "";
                String[] users = listStr.isEmpty() ? new String[0] : listStr.split(",");
                listener.onUserListUpdated(users);
                break;
            }
            case "MSG": {
                String[] mp = line.split("\\|", 4);
                if (mp.length >= 4) {
                    listener.onMessageReceived(mp[1], mp[2], mp[3]);
                }
                break;
            }
            case "SYS": {
                String msg = (parts.length >= 2) ? parts[1] : "";
                listener.onSystemMessage(msg);
                break;
            }
            case "FILE_PENDING": {
                // FILE_PENDING|transferId|receiver|fileName
                String[] pp = line.split("\\|", 4);
                if (pp.length >= 4) {
                    String transferId = pp[1];
                    String receiver = pp[2];
                    String fileName = pp[3];
                    String key = receiver + "|" + fileName;
                    PendingUpload upload = popAwaitingUpload(key);
                    if (upload != null) {
                        upload.transferId = transferId;
                        pendingById.put(transferId, upload);
                        if (upload.cancelled.get()) {
                            enqueue("FILE_CANCEL|" + receiver + "|" + transferId);
                        } else {
                            listener.onTransferProgress(transferId, "Đang chờ chấp nhận: " + fileName, 0, true);
                        }
                    }
                }
                break;
            }
            case "FILE_OFFER": {
                // FILE_OFFER|sender|fileName|fileSize|transferId|sha256|senderPubB64
                String[] fp = line.split("\\|", 7);
                if (fp.length >= 7) {
                    String sender = fp[1];
                    String fileName = fp[2];
                    long fileSize = Long.parseLong(fp[3]);
                    String transferId = fp[4];
                    String expectedSha256 = fp[5];
                    String senderPubB64 = fp[6];
                    listener.onFileOffer(sender, fileName, fileSize, transferId, expectedSha256, senderPubB64);
                }
                break;
            }
            case "FILE_START_SEND": {
                // FILE_START_SEND|transferId|receiver|fileName|receiverPubB64
                String[] sp = line.split("\\|", 5);
                if (sp.length >= 5) {
                    final String transferId = sp[1];
                    final String receiver = sp[2];
                    final String fileName = sp[3];
                    final String receiverPubB64 = sp[4];
                    final PendingUpload upload = pendingById.remove(transferId);
                    if (upload != null && !upload.cancelled.get()) {
                        Thread sendThread = new Thread(new Runnable() {
                            @Override
                            public void run() {
                                sendFileOverDataChannel(transferId, receiver, fileName, upload, receiverPubB64);
                            }
                        }, "FileSender-" + transferId);
                        sendThread.setDaemon(true);
                        sendThread.start();
                    }
                }
                break;
            }
            case "FILE_REJECTED": {
                // FILE_REJECTED|receiver|fileName|transferId
                String[] rp = line.split("\\|", 4);
                if (rp.length >= 3) {
                    String receiver = rp[1];
                    String fileName = rp[2];
                    String transferId = (rp.length >= 4) ? rp[3] : "";
                    if (!transferId.isEmpty()) {
                        pendingById.remove(transferId);
                    }
                    listener.onTransferProgress(transferId, "Bị từ chối: " + fileName, 0, false);
                    listener.onSystemMessage(receiver + " da tu choi nhan file '" + fileName + "'.");
                }
                break;
            }
            case "FILE_CANCELLED": {
                // FILE_CANCELLED|transferId|byUser|fileName
                String[] cp = line.split("\\|", 4);
                if (cp.length >= 4) {
                    String transferId = cp[1];
                    String byUser = cp[2];
                    String fileName = cp[3];
                    PendingUpload pending = pendingById.remove(transferId);
                    if (pending != null) {
                        pending.cancelled.set(true);
                    }
                    ActiveTransfer active = activeTransfers.get(transferId);
                    if (active != null) {
                        active.cancelled.set(true);
                        closeSocket(active.dataSocket);
                    }
                    listener.onTransferProgress(transferId, "Đã hủy: " + fileName, 0, false);
                    listener.onSystemMessage("[DA HUY] Phien truyen file '" + fileName + "' (id=" + transferId + ") da bi huy boi " + byUser + ".");
                }
                break;
            }
            default:
                break;
        }
    }

    private void pushAwaitingUpload(String key, PendingUpload upload) {
        synchronized (awaitingIdQueue) {
            Deque<PendingUpload> q = awaitingIdQueue.get(key);
            if (q == null) {
                q = new ArrayDeque<PendingUpload>();
                awaitingIdQueue.put(key, q);
            }
            q.addLast(upload);
        }
    }

    private PendingUpload popAwaitingUpload(String key) {
        synchronized (awaitingIdQueue) {
            Deque<PendingUpload> q = awaitingIdQueue.get(key);
            if (q == null || q.isEmpty()) {
                return null;
            }
            PendingUpload item = q.removeFirst();
            if (q.isEmpty()) {
                awaitingIdQueue.remove(key);
            }
            return item;
        }
    }

    public void sendMessage(String receiver, String content) {
        if (content == null) {
            return;
        }
        String sanitized = content.replace('\r', ' ').replace('\n', ' ');
        enqueue("MSG|" + receiver + "|" + sanitized);
    }

    public void sendFileRequest(final String receiver, final File file) {
        final String safeName = file.getName().replaceAll("[<>:\"/\\\\|?*\\r\\n]", "_");
        Thread prep = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    listener.onSystemMessage("Dang tinh ma SHA-256 & tao khoa ECDH cho file '" + safeName + "'...");
                    String sha256 = calculateSHA256(file);
                    KeyPair dataKp = CryptoUtil.generateEcKeyPair();
                    String pubB64 = CryptoUtil.encodePublicKey(dataKp.getPublic());

                    PendingUpload upload = new PendingUpload(receiver, safeName, file, dataKp);
                    pushAwaitingUpload(receiver + "|" + safeName, upload);
                    enqueue("FILE_REQ|" + receiver + "|" + safeName + "|" + file.length() + "|" + sha256 + "|" + pubB64);
                } catch (Exception e) {
                    listener.onSystemMessage("[CANH BAO] Loi chuan bi file '" + safeName + "': " + e.getMessage());
                }
            }
        }, "FilePrep-" + safeName);
        prep.setDaemon(true);
        prep.start();
    }

    public void rejectFile(String sender, String transferId) {
        enqueue("FILE_REJECT|" + sender + "|" + transferId);
    }

    public void acceptFile(final String sender, final String fileName, final long fileSize,
                           final String transferId, final String expectedSha256,
                           final String senderPubB64, final File saveFile) {
        Thread recvThread = new Thread(new Runnable() {
            @Override
            public void run() {
                receiveFileOverDataChannel(sender, fileName, fileSize, transferId, expectedSha256, senderPubB64, saveFile);
            }
        }, "FileReceiver-" + transferId);
        recvThread.setDaemon(true);
        recvThread.start();
    }

    public boolean cancelTransfer(String transferId) {
        if (transferId == null || transferId.isEmpty()) {
            return false;
        }
        ActiveTransfer active = activeTransfers.get(transferId);
        if (active != null) {
            active.cancelled.set(true);
            enqueue("FILE_CANCEL|" + active.peer + "|" + transferId);
            closeSocket(active.dataSocket);
            return true;
        }
        PendingUpload pending = pendingById.remove(transferId);
        if (pending != null) {
            pending.cancelled.set(true);
            enqueue("FILE_CANCEL|" + pending.receiver + "|" + transferId);
            listener.onTransferProgress(transferId, "Đã hủy chờ: " + pending.fileName, 0, false);
            return true;
        }
        return false;
    }

    private void sendFileOverDataChannel(String transferId, String receiver, String fileName,
                                         PendingUpload upload, String receiverPubB64) {
        ActiveTransfer transfer = new ActiveTransfer(transferId, receiver, fileName);
        if (upload.cancelled.get()) {
            return;
        }
        activeTransfers.put(transferId, transfer);
        Socket dataSocket = null;
        try {
            SecretKey dataKey = CryptoUtil.deriveAesKey(
                    upload.dataKp.getPrivate(), receiverPubB64, "DATA|" + transferId);
            File file = upload.file;
            long fileSize = file.length();

            dataSocket = new Socket(host, dataPort);
            transfer.dataSocket = dataSocket;
            DataOutputStream dos = new DataOutputStream(dataSocket.getOutputStream());
            dos.writeUTF("SENDER|" + transferId);
            dos.flush();

            listener.onTransferProgress(transferId, "Đang gửi (E2EE): " + fileName, 0, true);
            try (FileInputStream fis = new FileInputStream(file)) {
                byte[] plainBuf = new byte[PLAIN_CHUNK_SIZE];
                long totalSent = 0;
                int lastPct = -1;
                int bytesRead;
                while ((bytesRead = fis.read(plainBuf)) != -1) {
                    if (transfer.cancelled.get()) {
                        break;
                    }
                    byte[] encFrame = CryptoUtil.encryptBytes(dataKey, plainBuf, bytesRead);
                    dos.writeInt(encFrame.length);
                    dos.write(encFrame);
                    dos.flush();

                    totalSent += bytesRead;
                    int percent = (fileSize == 0) ? 100 : (int) Math.min(100L, (totalSent * 100L) / fileSize);
                    if (percent != lastPct) {
                        lastPct = percent;
                        listener.onTransferProgress(transferId, "Đang gửi (E2EE): " + fileName, percent, true);
                    }
                }
            }

            if (transfer.cancelled.get()) {
                listener.onTransferProgress(transferId, "Đã hủy gửi: " + fileName, 0, false);
                listener.onSystemMessage("[DA HUY] Da dung gui file '" + fileName + "'.");
            } else {
                listener.onTransferProgress(transferId, "Đã gửi xong: " + fileName, 100, false);
                listener.onSystemMessage("[GUI XONG] Da gui file '" + fileName + "' den " + receiver + " (ma hoa E2EE AES-256-GCM).");
            }
        } catch (Exception e) {
            if (transfer.cancelled.get()) {
                listener.onTransferProgress(transferId, "Đã hủy gửi: " + fileName, 0, false);
            } else {
                listener.onTransferProgress(transferId, "Lỗi gửi: " + fileName, 0, false);
                listener.onSystemMessage("[CANH BAO] Loi gui file '" + fileName + "': " + e.getMessage());
            }
        } finally {
            activeTransfers.remove(transferId);
            closeSocket(dataSocket);
        }
    }

    private void receiveFileOverDataChannel(String sender, String fileName, long fileSize,
                                            String transferId, String expectedSha256,
                                            String senderPubB64, File saveFile) {
        ActiveTransfer transfer = new ActiveTransfer(transferId, sender, fileName);
        activeTransfers.put(transferId, transfer);
        File partFile = new File(saveFile.getAbsolutePath() + ".part");
        Socket dataSocket = null;
        boolean completedOk = false;

        try {
            KeyPair receiverKp = CryptoUtil.generateEcKeyPair();
            String receiverPubB64 = CryptoUtil.encodePublicKey(receiverKp.getPublic());
            SecretKey dataKey = CryptoUtil.deriveAesKey(
                    receiverKp.getPrivate(), senderPubB64, "DATA|" + transferId);

            dataSocket = new Socket(host, dataPort);
            transfer.dataSocket = dataSocket;
            DataOutputStream dos = new DataOutputStream(dataSocket.getOutputStream());
            DataInputStream dis = new DataInputStream(dataSocket.getInputStream());

            dos.writeUTF("RECEIVER|" + transferId);
            dos.flush();

            // Bao cho Server biet kenh Data phia nhan da san sang
            enqueue("FILE_ACCEPT|" + sender + "|" + transferId + "|" + receiverPubB64);

            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long totalReceived = 0;
            int lastPct = -1;

            listener.onTransferProgress(transferId, "Đang nhận (E2EE): " + saveFile.getName(), 0, true);
            listener.onSystemMessage("Dang nhan file '" + saveFile.getName() + "' (E2EE AES-256-GCM)...");

            try (FileOutputStream fos = new FileOutputStream(partFile)) {
                while (totalReceived < fileSize && !transfer.cancelled.get()) {
                    int frameLen = dis.readInt();
                    if (frameLen <= 0 || frameLen > MAX_ENCRYPTED_FRAME_BYTES) {
                        throw new IOException("Khung du lieu ma hoa khong hop le: " + frameLen);
                    }
                    byte[] encFrame = new byte[frameLen];
                    dis.readFully(encFrame);

                    byte[] plainBytes = CryptoUtil.decryptBytes(dataKey, encFrame);
                    fos.write(plainBytes);
                    digest.update(plainBytes); // Bam truc tiep tung khoi (single-pass)

                    totalReceived += plainBytes.length;
                    int percent = (fileSize == 0) ? 100 : (int) Math.min(100L, (totalReceived * 100L) / fileSize);
                    if (percent != lastPct) {
                        lastPct = percent;
                        listener.onTransferProgress(transferId, "Đang nhận (E2EE): " + saveFile.getName(), percent, true);
                    }
                }
                fos.flush();
            }

            if (transfer.cancelled.get()) {
                listener.onTransferProgress(transferId, "Đã hủy nhận: " + saveFile.getName(), 0, false);
                listener.onSystemMessage("[DA HUY] Da huy nhan file '" + saveFile.getName() + "' va xoa file tam.");
            } else {
                String actualSha256 = CryptoUtil.bytesToHex(digest.digest());
                String shortActual = actualSha256.substring(0, Math.min(12, actualSha256.length()));

                if (totalReceived == fileSize && actualSha256.equalsIgnoreCase(expectedSha256)) {
                    try {
                        Files.move(partFile.toPath(), saveFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException moveEx) {
                        if (saveFile.exists()) {
                            saveFile.delete();
                        }
                        if (!partFile.renameTo(saveFile)) {
                            throw moveEx;
                        }
                    }
                    completedOk = true;
                    listener.onTransferProgress(transferId, "Hoàn tất & Toàn vẹn OK: " + saveFile.getName(), 100, false);
                    listener.onSystemMessage("[TOAN VEN OK] [E2EE] File '" + saveFile.getName()
                            + "' khop SHA-256 (" + shortActual + "...). Da luu tai: " + saveFile.getAbsolutePath());
                } else {
                    String shortExpected = expectedSha256.substring(0, Math.min(12, expectedSha256.length()));
                    listener.onTransferProgress(transferId, "Lỗi toàn vẹn: " + saveFile.getName(), 0, false);
                    listener.onSystemMessage("[CANH BAO] File '" + saveFile.getName()
                            + "' bi hong hoac thieu du lieu (" + totalReceived + "/" + fileSize + " bytes). "
                            + "SHA-256 mong doi: " + shortExpected + "..., thuc te: " + shortActual + "...");
                }
            }
        } catch (Exception e) {
            if (transfer.cancelled.get()) {
                listener.onTransferProgress(transferId, "Đã hủy nhận: " + saveFile.getName(), 0, false);
            } else {
                listener.onTransferProgress(transferId, "Lỗi nhận: " + saveFile.getName(), 0, false);
                listener.onSystemMessage("[CANH BAO] Loi nhan file '" + saveFile.getName() + "': " + e.getMessage());
            }
        } finally {
            activeTransfers.remove(transferId);
            closeSocket(dataSocket);
            if (!completedOk && partFile.exists()) {
                partFile.delete();
            }
        }
    }

    public void logout() {
        if (!running.get()) {
            return;
        }
        sendQueue.offer("LOGOUT");
        try {
            Thread.sleep(150);
        } catch (InterruptedException ignored) {
        }
        handleDisconnect("Đã đăng xuất.");
    }

    private void handleDisconnect(String reason) {
        running.set(false);
        sendQueue.offer(SHUTDOWN_PILL);
        for (ActiveTransfer t : new ArrayList<ActiveTransfer>(activeTransfers.values())) {
            t.cancelled.set(true);
            closeSocket(t.dataSocket);
        }
        activeTransfers.clear();
        pendingById.clear();
        closeSocketQuietly();
        if (disconnectNotified.compareAndSet(false, true)) {
            listener.onDisconnected(reason);
        }
    }

    private void closeSocketQuietly() {
        closeSocket(controlSocket);
    }

    private static void closeSocket(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }
}
