package vn.ltm.exam.server.handler;

import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.server.dao.AssignmentDao;
import vn.ltm.exam.server.session.Session;

/**
 * Kiểm tra quyền theo PHÒNG THI:
 *  - Quản trị: mọi phòng.
 *  - Giám thị: chỉ phòng được phân công; phòng khác bị từ chối (không xem, không điều khiển được).
 */
public final class RoomGuard {
    private final AssignmentDao assignments;

    public RoomGuard(AssignmentDao assignments) {
        this.assignments = assignments;
    }

    public void requireStaffAccess(Session s, long examId) {
        if (s.role() == Role.ADMIN) return;
        if (s.role() == Role.PROCTOR && assignments.isProctorAssigned(examId, s.userId())) return;
        throw new ApiException(ErrorCode.NOT_ASSIGNED, "Bạn không được phân công giám sát phòng thi này");
    }
}
