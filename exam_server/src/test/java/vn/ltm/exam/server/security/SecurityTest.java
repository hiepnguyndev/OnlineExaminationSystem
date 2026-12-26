package vn.ltm.exam.server.security;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecurityTest {
    @Test
    void verifiesNewAndLegacyHashes() {
        String salt = PasswordHasher.newSalt();
        String hash = PasswordHasher.hash("mật khẩu", salt), old = PasswordHasher.legacy("mật khẩu", salt);
        assertTrue(PasswordHasher.verify("mật khẩu", salt, hash));
        assertFalse(PasswordHasher.verify("mat khau", salt, hash));
        assertTrue(PasswordHasher.verify("mật khẩu", salt, old), "tài khoản tạo bằng bản cũ vẫn đăng nhập được");
        assertTrue(PasswordHasher.isLegacy(old));
        assertTrue(hash.length() <= 100, "cột password_hash là VARCHAR(100)");
        assertTrue(PasswordHasher.generate().matches("[a-hjkmnp-z2-9]{10}"));
    }

    /** Tài khoản dùng mật khẩu server sinh (ít vòng băm) không được trả lời nhanh hơn tài khoản không tồn tại. */
    @Test
    void wrongPasswordCostsTheSameForEveryKindOfHash() {
        String salt = PasswordHasher.newSalt();
        String full = PasswordHasher.hash("dung", salt);
        for (String stored : new String[]{PasswordHasher.hashGenerated("dung", salt), PasswordHasher.legacy("dung", salt)}) {
            long[] a = new long[9], b = new long[9];
            for (int i = 0; i < a.length; i++) {
                a[i] = nanos(() -> PasswordHasher.verify("sai", salt, full));
                b[i] = nanos(() -> PasswordHasher.verify("sai", salt, stored));
            }
            java.util.Arrays.sort(a);
            java.util.Arrays.sort(b);
            assertTrue(b[4] > a[4] * 0.6, "sai mật khẩu trả lời nhanh bất thường: " + b[4] + " so với " + a[4]);
        }
    }

    private static long nanos(Runnable r) {
        long t = System.nanoTime();
        r.run();
        return System.nanoTime() - t;
    }

    @Test
    void blockGrowsAndExpires() {
        AtomicLong now = new AtomicLong(1_000_000);
        LoginGuard g = new LoginGuard(now::get);
        for (int i = 0; i < 5; i++) g.failed("SV1", "1.1.1.1");
        assertEquals(60, g.waitSeconds("SV1", "1.1.1.1"));
        assertEquals(0, g.waitSeconds("SV1", "2.2.2.2"), "kẻ phá ở máy khác không khóa được máy của chính chủ");
        assertEquals(0, g.waitSeconds("SV2", "1.1.1.1"), "bạn cùng phòng máy (chung IP) không bị ảnh hưởng");
        now.addAndGet(60_000);
        assertEquals(0, g.waitSeconds("SV1", "1.1.1.1"));
        for (int i = 0; i < 5; i++) g.failed("SV1", "1.1.1.1");
        assertEquals(120, g.waitSeconds("SV1", "1.1.1.1"), "tái phạm thì chờ lâu gấp đôi");
        g.clear("SV1");
        assertEquals(0, g.waitSeconds("SV1", "1.1.1.1"));
    }

    @Test
    void manyAddressesAgainstOneAccountAreBlocked() {
        LoginGuard g = new LoginGuard(() -> 1_000_000);
        for (int i = 0; i < LoginGuard.ACCOUNT_LIMIT; i++) g.failed("SV1", "10.0.0." + i);
        assertTrue(g.waitSeconds("SV1", "9.9.9.9") > 0);
    }
}
