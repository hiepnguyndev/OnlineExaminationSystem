package vn.ltm.exam.server.session;

import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.server.net.ClientHandler;

/** Một phiên đăng nhập = 1 tài khoản gắn với 1 kết nối (ClientHandler). */
public class Session {
    private final Role role;
    private final long userId;
    private final String username;   // username giám thị hoặc mã sinh viên
    private final String fullName;
    private final ClientHandler handler;
    private final long loginAt;
    private volatile Long examId;     // phòng thi đang tham gia (thí sinh)

    public Session(Role role, long userId, String username, String fullName, ClientHandler handler) {
        this.role = role;
        this.userId = userId;
        this.username = username;
        this.fullName = fullName;
        this.handler = handler;
        this.loginAt = System.currentTimeMillis();
    }

    /** Khóa duy nhất của tài khoản trong SessionManager (giám thị và thí sinh có thể trùng tên). */
    public String key() {
        return role + ":" + username;
    }

    public Role role()              { return role; }
    public long userId()            { return userId; }
    public String username()        { return username; }
    public String fullName()        { return fullName; }
    public ClientHandler handler()  { return handler; }
    public long loginAt()           { return loginAt; }
    public Long examId()            { return examId; }
    public void setExamId(Long id)  { this.examId = id; }
}
