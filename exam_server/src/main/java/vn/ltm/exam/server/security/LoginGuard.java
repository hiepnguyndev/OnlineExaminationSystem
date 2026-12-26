package vn.ltm.exam.server.security;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Chống dò mật khẩu. Đếm theo tài khoản và địa chỉ IP, KHÔNG theo kết nối (kết nối lại là đếm từ đầu thì vô nghĩa).
 *
 *  - cùng tài khoản + cùng IP: sai 5 lần thì chờ 1 phút, mỗi lần tái phạm gấp đôi (tối đa 15 phút);
 *  - cùng tài khoản, mọi IP:   sai 30 lần thì chờ 1 phút – ngưỡng cao để kẻ xấu khó cố tình khóa bạn cùng lớp;
 *  - cùng IP, mọi tài khoản:   sai 200 lần thì chờ 1 phút – cả phòng máy có thể đi ra bằng MỘT IP nên không đặt thấp.
 */
public class LoginGuard {
    static final int PAIR_LIMIT = 5;
    static final int ACCOUNT_LIMIT = 30;
    static final int IP_LIMIT = 200;
    private static final long WINDOW_MS = 15 * 60_000L;
    private static final long BASE_BLOCK_MS = 60_000L;
    private static final long MAX_BLOCK_MS = 15 * 60_000L;
    private static final int PURGE_SIZE = 10_000;

    private static final class Entry {
        int fails;
        int strikes;
        long lastFail;
        long blockedUntil;
    }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final LongSupplier clock;

    public LoginGuard() {
        this(System::currentTimeMillis);
    }

    LoginGuard(LongSupplier clock) {
        this.clock = clock;
    }

    /** @return số giây còn phải chờ; 0 = được thử */
    public long waitSeconds(String account, String ip) {
        long now = clock.getAsLong();
        long until = Math.max(blockedUntil(pair(account, ip)), Math.max(blockedUntil(acc(account)), blockedUntil(ip(ip))));
        return until <= now ? 0 : (until - now + 999) / 1000;
    }

    public void failed(String account, String ip) {
        if (entries.size() > PURGE_SIZE) purge();
        add(pair(account, ip), PAIR_LIMIT, true);
        add(acc(account), ACCOUNT_LIMIT, false);
        add(ip(ip), IP_LIMIT, false);
    }

    /** Đăng nhập đúng: xóa bộ đếm của tài khoản ở máy này (không xóa bộ đếm IP, tránh bị lợi dụng để reset). */
    public void succeeded(String account, String ip) {
        entries.remove(pair(account, ip));
    }

    /** Quản trị cấp lại mật khẩu / mở khóa: bỏ mọi hạn chế của tài khoản. */
    public void clear(String account) {
        entries.keySet().removeIf(k -> k.equals(acc(account)) || k.startsWith("P|" + account + "|"));
    }

    private void add(String key, int limit, boolean escalate) {
        long now = clock.getAsLong();
        entries.compute(key, (k, e) -> {
            if (e == null || now - Math.max(e.lastFail, e.blockedUntil) > WINDOW_MS) e = new Entry();
            e.lastFail = now;
            if (++e.fails >= limit) {
                e.fails = 0;
                long block = escalate ? Math.min(MAX_BLOCK_MS, BASE_BLOCK_MS << Math.min(e.strikes, 10)) : BASE_BLOCK_MS;
                e.strikes++;
                e.blockedUntil = now + block;
            }
            return e;
        });
    }

    private long blockedUntil(String key) {
        long[] v = new long[1];
        entries.computeIfPresent(key, (k, e) -> { v[0] = e.blockedUntil; return e; });
        return v[0];
    }

    private void purge() {
        long now = clock.getAsLong();
        entries.values().removeIf(e -> now - Math.max(e.lastFail, e.blockedUntil) > WINDOW_MS);
    }

    private static String pair(String a, String ip) { return "P|" + a + "|" + ip; }
    private static String acc(String a)             { return "A|" + a; }
    private static String ip(String ip)             { return "I|" + ip; }
}
