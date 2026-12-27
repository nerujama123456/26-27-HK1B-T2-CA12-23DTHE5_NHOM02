package chatapp;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Quan ly tai khoan nguoi dung (luu dang username:saltHex:sha256Hex trong users.db).
 * Khong bao gio luu mat khau dang van ban ro (plaintext).
 *
 * @author Phung Van Hieu (2280600974) - 22DTHH3 (Nhom 02)
 */
public class UserStore {
    public static class AuthOutcome {
        public final boolean success;
        public final String message;

        public AuthOutcome(boolean success, String message) {
            this.success = success;
            this.message = message;
        }
    }

    private final File dbFile;
    private final Map<String, String[]> users = new LinkedHashMap<String, String[]>(); // user -> [saltHex, hashHex]

    public UserStore(String filePath) {
        this.dbFile = new File(filePath);
        load();
    }

    private synchronized void load() {
        users.clear();
        if (!dbFile.exists()) {
            return;
        }
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(dbFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] parts = line.split(":", 3);
                if (parts.length == 3) {
                    users.put(parts[0], new String[]{parts[1], parts[2]});
                }
            }
        } catch (IOException e) {
            System.err.println("[USER STORE] Khong doc duoc " + dbFile.getPath() + ": " + e.getMessage());
        }
    }

    private synchronized void save() throws IOException {
        File tmpFile = new File(dbFile.getAbsolutePath() + ".tmp");
        try (BufferedWriter bw = new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(tmpFile), StandardCharsets.UTF_8))) {
            bw.write("# username:saltHex:sha256Hex (Salted SHA-256)");
            bw.newLine();
            for (Map.Entry<String, String[]> entry : users.entrySet()) {
                bw.write(entry.getKey() + ":" + entry.getValue()[0] + ":" + entry.getValue()[1]);
                bw.newLine();
            }
        }
        try {
            Files.move(tmpFile.toPath(), dbFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(tmpFile.toPath(), dbFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static String validateUsername(String username) {
        if (username == null) {
            return "Ten dang nhap khong duoc de trong.";
        }
        String u = username.trim();
        if (u.length() < 2 || u.length() > 24) {
            return "Ten dang nhap phai tu 2 den 24 ky tu.";
        }
        if ("ALL".equalsIgnoreCase(u) || "SYSTEM".equalsIgnoreCase(u)) {
            return "Ten nay da duoc he thong su dung.";
        }
        for (int i = 0; i < u.length(); i++) {
            char c = u.charAt(i);
            if (Character.isWhitespace(c) || c == '|' || c == ',' || c == ':' || c == '\r' || c == '\n') {
                return "Ten dang nhap khong duoc chua khoang trang hoac ky tu '|', ',', ':'.";
            }
        }
        return null;
    }

    public synchronized AuthOutcome register(String username, String password) {
        String err = validateUsername(username);
        if (err != null) {
            return new AuthOutcome(false, err);
        }
        if (password == null || password.length() < 4) {
            return new AuthOutcome(false, "Mat khau phai co it nhat 4 ky tu.");
        }
        String cleanUser = username.trim();
        if (users.containsKey(cleanUser)) {
            return new AuthOutcome(false, "Tai khoan '" + cleanUser + "' da ton tai.");
        }
        try {
            String salt = CryptoUtil.generateSaltHex();
            String hash = CryptoUtil.hashPassword(password, salt);
            users.put(cleanUser, new String[]{salt, hash});
            save();
            return new AuthOutcome(true, "Dang ky thanh cong.");
        } catch (Exception e) {
            users.remove(cleanUser);
            return new AuthOutcome(false, "Loi luu tai khoan: " + e.getMessage());
        }
    }

    public synchronized AuthOutcome authenticate(String username, String password) {
        if (username == null || username.trim().isEmpty() || password == null || password.isEmpty()) {
            return new AuthOutcome(false, "Vui long nhap day du ten dang nhap va mat khau.");
        }
        String cleanUser = username.trim();
        String[] record = users.get(cleanUser);
        if (record == null) {
            return new AuthOutcome(false, "Tai khoan khong ton tai (chon 'Dang ky' neu la nguoi dung moi).");
        }
        try {
            String expectedHash = CryptoUtil.hashPassword(password, record[0]);
            if (CryptoUtil.constantTimeEquals(expectedHash, record[1])) {
                return new AuthOutcome(true, "Dang nhap thanh cong.");
            }
            return new AuthOutcome(false, "Sai mat khau.");
        } catch (Exception e) {
            return new AuthOutcome(false, "Loi xac thuc: " + e.getMessage());
        }
    }

    public synchronized int getUserCount() {
        return users.size();
    }

    public String getDbPath() {
        return dbFile.getAbsolutePath();
    }
}
