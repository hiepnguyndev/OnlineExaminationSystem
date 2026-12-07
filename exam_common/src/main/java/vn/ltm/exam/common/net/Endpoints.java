package vn.ltm.exam.common.net;

import vn.ltm.exam.common.model.Enums.Role;

/**
 * Địa chỉ và cổng mặc định của từng loại client. Mỗi vai trò có cổng RIÊNG trên cùng một server:
 *   Quản trị  admin.ngdhiep-fithau.id.vn   : 2203
 *   Giám thị  proctor.ngdhiep-fithau.id.vn : 1702
 *   Thí sinh  student.ngdhiep-fithau.id.vn : 2009
 * Có thể ghi đè trong client.properties (admin.host, admin.port, proctor.host, ...).
 */
public final class Endpoints {
    public static final String DOMAIN = "ngdhiep-fithau.id.vn";
    public static final int ADMIN_PORT = 2203;
    public static final int PROCTOR_PORT = 1702;
    public static final int STUDENT_PORT = 2009;

    private Endpoints() { }

    public static int port(Role role) {
        return switch (role) {
            case ADMIN -> ADMIN_PORT;
            case PROCTOR -> PROCTOR_PORT;
            case STUDENT -> STUDENT_PORT;
        };
    }

    public static String host(Role role) {
        return switch (role) {
            case ADMIN -> "admin." + DOMAIN;
            case PROCTOR -> "proctor." + DOMAIN;
            case STUDENT -> "student." + DOMAIN;
        };
    }
}
