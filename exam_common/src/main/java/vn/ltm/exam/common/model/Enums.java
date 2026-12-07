package vn.ltm.exam.common.model;

/** Các enum trạng thái dùng chung, khớp với ràng buộc CHECK trong schema.sql */
public final class Enums {
    private Enums() { }

    /** ADMIN: quản trị (cổng 2203) · PROCTOR: giám thị (cổng 1702) · STUDENT: thí sinh (cổng 2009). */
    public enum Role { ADMIN, PROCTOR, STUDENT }

    public enum ExamStatus { DRAFT, OPEN, RUNNING, ENDED }

    public enum AttemptStatus { WAITING, IN_PROGRESS, SUBMITTED, AUTO_SUBMITTED }
}
