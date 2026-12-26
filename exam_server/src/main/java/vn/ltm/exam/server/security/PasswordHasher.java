package vn.ltm.exam.server.security;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Băm mật khẩu bằng PBKDF2-HMAC-SHA256 + salt ngẫu nhiên. CSDL chỉ lưu (salt, hash), không bao giờ lưu mật khẩu gốc.
 * Dạng lưu: "pbkdf2$<số vòng>$<Base64>" nên sau này tăng số vòng không làm hỏng mật khẩu cũ.
 * Bản cũ (SHA-256 lặp 10.000 vòng, chỉ có Base64) vẫn kiểm tra được; đăng nhập đúng thì AuthService băm lại.
 */
public final class PasswordHasher {
    private static final String PREFIX = "pbkdf2$";
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;
    /** Mật khẩu do người dùng đặt (thường yếu). */
    private static final int ITERATIONS = 120_000;
    /** Mật khẩu do server sinh ngẫu nhiên (~49 bit): ít vòng hơn để nhập hàng nghìn thí sinh không quá lâu. */
    private static final int GENERATED_ITERATIONS = 20_000;
    private static final int LEGACY_ITERATIONS = 10_000;
    /** Bỏ các ký tự dễ nhầm khi đọc phiếu in: 0/o, 1/l/i. */
    private static final String ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";
    private static final int GENERATED_LENGTH = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordHasher() { }

    public static String newSalt() {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        return Base64.getEncoder().encodeToString(salt);
    }

    /** Mật khẩu ngẫu nhiên cho phiếu tài khoản. */
    public static String generate() {
        StringBuilder sb = new StringBuilder(GENERATED_LENGTH);
        for (int i = 0; i < GENERATED_LENGTH; i++) sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return sb.toString();
    }

    public static String hash(String password, String saltB64) {
        return pbkdf2(password, saltB64, ITERATIONS);
    }

    public static String hashGenerated(String password, String saltB64) {
        return pbkdf2(password, saltB64, GENERATED_ITERATIONS);
    }

    /**
     * So sánh thời gian hằng (MessageDigest.isEqual) để tránh tấn công đo thời gian. Khi SAI thì băm bù cho đủ
     * ITERATIONS vòng: nếu không, tài khoản dùng mật khẩu server sinh trả lời nhanh hơn hẳn tài khoản không tồn tại.
     */
    public static boolean verify(String password, String saltB64, String stored) {
        if (password == null || saltB64 == null || stored == null) return false;
        String actual;
        int done = 0;
        if (stored.startsWith(PREFIX)) {
            String[] p = stored.split("\\$");
            if (p.length != 3) return false;
            done = Integer.parseInt(p[1]);
            actual = pbkdf2(password, saltB64, done);
        } else {
            actual = legacy(password, saltB64);
        }
        boolean ok = MessageDigest.isEqual(actual.getBytes(StandardCharsets.US_ASCII), stored.getBytes(StandardCharsets.US_ASCII));
        if (!ok && done < ITERATIONS) pbkdf2(password, saltB64, ITERATIONS - done);
        return ok;
    }

    public static boolean isLegacy(String stored) {
        return !stored.startsWith(PREFIX);
    }

    private static String pbkdf2(String password, String saltB64, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), Base64.getDecoder().decode(saltB64), iterations, KEY_BITS);
            byte[] h = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return PREFIX + iterations + "$" + Base64.getEncoder().encodeToString(h);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("JVM không hỗ trợ PBKDF2", e);
        }
    }

    static String legacy(String password, String saltB64) {
        try {
            byte[] salt = Base64.getDecoder().decode(saltB64);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt);
            byte[] h = md.digest(password.getBytes(StandardCharsets.UTF_8));
            for (int i = 1; i < LEGACY_ITERATIONS; i++) {
                md.update(salt);
                h = md.digest(h); // digest() tự reset md
            }
            return Base64.getEncoder().encodeToString(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM không hỗ trợ SHA-256", e);
        }
    }
}
