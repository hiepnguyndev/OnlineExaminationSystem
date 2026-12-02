package vn.ltm.exam.server.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Băm mật khẩu bằng SHA-256 + salt ngẫu nhiên, lặp nhiều vòng (key stretching)
 * để việc dò mật khẩu bằng vét cạn chậm hơn đáng kể.
 * CSDL chỉ lưu (salt, hash) dạng Base64, không bao giờ lưu mật khẩu gốc.
 */
public final class PasswordHasher {
    private static final int SALT_BYTES = 16;
    private static final int ITERATIONS = 10_000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordHasher() { }

    public static String newSalt() {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        return Base64.getEncoder().encodeToString(salt);
    }

    public static String hash(String password, String saltB64) {
        try {
            byte[] salt = Base64.getDecoder().decode(saltB64);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt);
            byte[] h = md.digest(password.getBytes(StandardCharsets.UTF_8));
            for (int i = 1; i < ITERATIONS; i++) {
                md.update(salt);
                h = md.digest(h); // digest() tự reset md
            }
            return Base64.getEncoder().encodeToString(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM không hỗ trợ SHA-256", e);
        }
    }

    /** So sánh thời gian hằng (MessageDigest.isEqual) để tránh tấn công đo thời gian. */
    public static boolean verify(String password, String saltB64, String expectedHashB64) {
        if (password == null || saltB64 == null || expectedHashB64 == null) return false;
        byte[] actual = hash(password, saltB64).getBytes(StandardCharsets.US_ASCII);
        byte[] expected = expectedHashB64.getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(actual, expected);
    }
}
