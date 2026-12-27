package chatapp;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Tien ich mat ma va toan ven du lieu:
 * - Trao doi khoa ECDH (secp256r1) khong can file keystore (.jks).
 * - Ma hoa AES-256-GCM (IV ngau nhien 12 byte moi thong diep / moi chunk).
 * - Bam mat khau SHA-256 co salt ngau nhien va kiem tra SHA-256 file.
 *
 * @author Phung Van Hieu (2280600974) - 22DTHH3 (Nhom 02)
 */
public final class CryptoUtil {
    private static final String AES_TRANSFORM = "AES/GCM/NoPadding";
    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private CryptoUtil() {
    }

    public static KeyPair generateEcKeyPair() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
        return kpg.generateKeyPair();
    }

    public static String encodePublicKey(PublicKey publicKey) {
        return Base64.getEncoder().encodeToString(publicKey.getEncoded());
    }

    public static PublicKey decodePublicKey(String base64Key) throws Exception {
        byte[] keyBytes = Base64.getDecoder().decode(base64Key);
        KeyFactory kf = KeyFactory.getInstance("EC");
        return kf.generatePublic(new X509EncodedKeySpec(keyBytes));
    }

    public static SecretKey deriveAesKey(PrivateKey myPrivateKey, String peerPublicBase64, String contextLabel) throws Exception {
        PublicKey peerPublic = decodePublicKey(peerPublicBase64);
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(myPrivateKey);
        ka.doPhase(peerPublic, true);
        byte[] sharedSecret = ka.generateSecret();

        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        sha256.update(sharedSecret);
        if (contextLabel != null && !contextLabel.isEmpty()) {
            sha256.update((byte) ':');
            sha256.update(contextLabel.getBytes(StandardCharsets.UTF_8));
        }
        byte[] keyBytes = sha256.digest(); // 32 byte = AES-256
        return new SecretKeySpec(keyBytes, "AES");
    }

    public static String encryptLine(SecretKey key, String plaintext) throws Exception {
        byte[] plainBytes = plaintext.getBytes(StandardCharsets.UTF_8);
        byte[] packet = encryptBytes(key, plainBytes, plainBytes.length);
        return Base64.getEncoder().encodeToString(packet);
    }

    public static String decryptLine(SecretKey key, String base64Packet) throws Exception {
        byte[] packet = Base64.getDecoder().decode(base64Packet);
        byte[] plainBytes = decryptBytes(key, packet);
        return new String(plainBytes, StandardCharsets.UTF_8);
    }

    public static byte[] encryptBytes(SecretKey key, byte[] plainBuffer, int length) throws Exception {
        byte[] iv = new byte[GCM_IV_LENGTH];
        RANDOM.nextBytes(iv);

        Cipher cipher = Cipher.getInstance(AES_TRANSFORM);
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        byte[] cipherBytes = cipher.doFinal(plainBuffer, 0, length);

        byte[] packet = new byte[GCM_IV_LENGTH + cipherBytes.length];
        System.arraycopy(iv, 0, packet, 0, GCM_IV_LENGTH);
        System.arraycopy(cipherBytes, 0, packet, GCM_IV_LENGTH, cipherBytes.length);
        return packet;
    }

    public static byte[] decryptBytes(SecretKey key, byte[] packet) throws Exception {
        if (packet == null || packet.length < GCM_IV_LENGTH + (GCM_TAG_BITS / 8)) {
            throw new IllegalArgumentException("Goi du lieu ma hoa khong hop le.");
        }
        byte[] iv = new byte[GCM_IV_LENGTH];
        System.arraycopy(packet, 0, iv, 0, GCM_IV_LENGTH);

        Cipher cipher = Cipher.getInstance(AES_TRANSFORM);
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        return cipher.doFinal(packet, GCM_IV_LENGTH, packet.length - GCM_IV_LENGTH);
    }

    public static String generateSaltHex() {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return bytesToHex(salt);
    }

    public static String hashPassword(String password, String saltHex) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        String input = saltHex + ":" + password;
        return bytesToHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
    }

    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8)
        );
    }

    public static String calculateSHA256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            int bytesRead;
            while ((bytesRead = fis.read(buffer)) != -1) {
                digest.update(buffer, 0, bytesRead);
            }
        }
        return bytesToHex(digest.digest());
    }

    public static String bytesToHex(byte[] hash) {
        StringBuilder sb = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }
}
