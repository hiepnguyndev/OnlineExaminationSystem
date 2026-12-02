package vn.ltm.exam.common.model;

/** Các enum trạng thái dùng chung, khớp với ràng buộc CHECK trong schema.sql */
public final class Enums {
    private Enums() { }

    public enum Role { ADMIN, STUDENT }

    public enum ExamStatus { DRAFT, OPEN, RUNNING, ENDED }

    public enum AttemptStatus { WAITING, IN_PROGRESS, SUBMITTED, AUTO_SUBMITTED }
}
