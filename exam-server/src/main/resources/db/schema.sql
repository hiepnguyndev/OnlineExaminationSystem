-- =====================================================================
-- Lược đồ CSDL SQL Server (T-SQL) cho hệ thống thi trắc nghiệm
-- Quy ước:
--   * Thời gian lưu BIGINT = epoch milliseconds (UTC) do SERVER sinh ra.
--   * Chuỗi dùng NVARCHAR để lưu đúng tiếng Việt (Unicode).
--   * Cờ true/false dùng BIT (0/1).
--   * Mỗi bảng được tạo trong khối IF OBJECT_ID(...) IS NULL -> chạy lại nhiều lần không lỗi.
--   * Các khối ngăn cách bằng dòng GO (server tự tách khi chạy qua JDBC; cũng chạy được trong SSMS).
--   * Không dùng ON DELETE CASCADE: hệ thống chỉ xóa mềm (questions.is_deleted), không xóa vật lý.
-- =====================================================================

-- ---------------------------------------------------------------------
-- 1. Tài khoản giám thị
-- ---------------------------------------------------------------------
IF OBJECT_ID(N'dbo.admins', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.admins (
        id              BIGINT IDENTITY(1,1) PRIMARY KEY,
        username        NVARCHAR(50)  NOT NULL UNIQUE,
        password_hash   VARCHAR(100)  NOT NULL,     -- Base64(SHA-256 lặp nhiều vòng của salt+password)
        salt            VARCHAR(50)   NOT NULL,     -- Base64(16 byte ngẫu nhiên)
        full_name       NVARCHAR(100) NOT NULL,
        created_at      BIGINT        NOT NULL
    );
END
GO

-- ---------------------------------------------------------------------
-- 2. Thí sinh (đăng nhập bằng mã sinh viên + mật khẩu)
-- ---------------------------------------------------------------------
IF OBJECT_ID(N'dbo.students', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.students (
        id              BIGINT IDENTITY(1,1) PRIMARY KEY,
        student_code    NVARCHAR(20)  NOT NULL UNIQUE,
        full_name       NVARCHAR(100) NOT NULL,
        class_name      NVARCHAR(50)  NULL,
        password_hash   VARCHAR(100)  NOT NULL,
        salt            VARCHAR(50)   NOT NULL,
        created_at      BIGINT        NOT NULL
    );
END
GO

-- ---------------------------------------------------------------------
-- 3. Ngân hàng câu hỏi (1 đáp án đúng / câu). Xóa mềm bằng is_deleted.
-- ---------------------------------------------------------------------
IF OBJECT_ID(N'dbo.questions', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.questions (
        id              BIGINT IDENTITY(1,1) PRIMARY KEY,
        content         NVARCHAR(2000) NOT NULL,
        topic           NVARCHAR(100)  NULL,
        is_deleted      BIT            NOT NULL DEFAULT 0,
        created_by      BIGINT         NULL REFERENCES dbo.admins(id),
        created_at      BIGINT         NOT NULL,
        updated_at      BIGINT         NOT NULL
    );
END
GO

-- Mỗi phương án có ID riêng; client chỉ thấy option id + nội dung, KHÔNG thấy is_correct
-- -> xáo thứ tự thoải mái mà server vẫn chấm đúng.
IF OBJECT_ID(N'dbo.question_options', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.question_options (
        id              BIGINT IDENTITY(1,1) PRIMARY KEY,
        question_id     BIGINT         NOT NULL REFERENCES dbo.questions(id),
        position        INT            NOT NULL,     -- thứ tự gốc: 0=A, 1=B, 2=C...
        content         NVARCHAR(1000) NOT NULL,
        is_correct      BIT            NOT NULL DEFAULT 0,
        CONSTRAINT uq_option_position UNIQUE (question_id, position)
    );
END
GO

-- ---------------------------------------------------------------------
-- 4. Kỳ thi. status: DRAFT -> OPEN -> RUNNING -> ENDED
--    ends_at là mốc kết thúc DUY NHẤT do server quản lý; gia hạn = cộng thêm vào ends_at.
-- ---------------------------------------------------------------------
IF OBJECT_ID(N'dbo.exams', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.exams (
        id                  BIGINT IDENTITY(1,1) PRIMARY KEY,
        name                NVARCHAR(200) NOT NULL,
        room_code           NVARCHAR(20)  NOT NULL UNIQUE,
        duration_minutes    INT           NOT NULL CHECK (duration_minutes > 0),
        question_count      INT           NOT NULL CHECK (question_count > 0),
        shuffle_questions   BIT           NOT NULL DEFAULT 1,
        shuffle_options     BIT           NOT NULL DEFAULT 1,
        allow_late_join     BIT           NOT NULL DEFAULT 1,
        status              VARCHAR(10)   NOT NULL DEFAULT 'DRAFT'
                            CHECK (status IN ('DRAFT','OPEN','RUNNING','ENDED')),
        started_at          BIGINT        NULL,
        ends_at             BIGINT        NULL,
        ended_at            BIGINT        NULL,
        created_by          BIGINT        NULL REFERENCES dbo.admins(id),
        created_at          BIGINT        NOT NULL
    );
    CREATE INDEX idx_exams_status ON dbo.exams(status);
END
GO

-- Bộ câu hỏi CỐ ĐỊNH của kỳ thi (rút ngẫu nhiên khi tạo kỳ thi); mọi thí sinh cùng bộ, khác thứ tự.
IF OBJECT_ID(N'dbo.exam_questions', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.exam_questions (
        exam_id         BIGINT NOT NULL REFERENCES dbo.exams(id),
        question_id     BIGINT NOT NULL REFERENCES dbo.questions(id),
        order_no        INT    NOT NULL,
        CONSTRAINT pk_exam_questions PRIMARY KEY (exam_id, question_id)
    );
END
GO

-- ---------------------------------------------------------------------
-- 5. Lượt thi của từng thí sinh
--    status: WAITING -> IN_PROGRESS -> SUBMITTED | AUTO_SUBMITTED
--    question_order / option_order lưu JSON để vào lại vẫn thấy ĐÚNG thứ tự cũ.
-- ---------------------------------------------------------------------
IF OBJECT_ID(N'dbo.attempts', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.attempts (
        id              BIGINT IDENTITY(1,1) PRIMARY KEY,
        exam_id         BIGINT        NOT NULL REFERENCES dbo.exams(id),
        student_id      BIGINT        NOT NULL REFERENCES dbo.students(id),
        status          VARCHAR(20)   NOT NULL DEFAULT 'WAITING'
                        CHECK (status IN ('WAITING','IN_PROGRESS','SUBMITTED','AUTO_SUBMITTED')),
        question_order  NVARCHAR(MAX) NULL,          -- JSON: [12, 5, 33, ...]
        option_order    NVARCHAR(MAX) NULL,          -- JSON: {"12":[47,45,48,46], ...}
        joined_at       BIGINT        NOT NULL,
        started_at      BIGINT        NULL,
        submitted_at    BIGINT        NULL,
        correct_count   INT           NULL,
        total_questions INT           NULL,
        score           FLOAT         NULL,          -- thang 10, làm tròn 2 chữ số
        CONSTRAINT uq_attempt UNIQUE (exam_id, student_id)   -- mỗi thí sinh chỉ có 1 lượt / kỳ thi
    );
END
GO

-- ---------------------------------------------------------------------
-- 6. Đáp án (auto-save: cập nhật mỗi lần thí sinh chọn/đổi).
--    Lưu option id chứ KHÔNG lưu chữ A/B/C/D -> xáo đáp án không ảnh hưởng chấm.
-- ---------------------------------------------------------------------
IF OBJECT_ID(N'dbo.answers', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.answers (
        attempt_id          BIGINT NOT NULL REFERENCES dbo.attempts(id),
        question_id         BIGINT NOT NULL REFERENCES dbo.questions(id),
        selected_option_id  BIGINT NULL REFERENCES dbo.question_options(id),   -- NULL = bỏ chọn
        flagged             BIT    NOT NULL DEFAULT 0,
        updated_at          BIGINT NOT NULL,
        CONSTRAINT pk_answers PRIMARY KEY (attempt_id, question_id)
    );
END
GO

-- ---------------------------------------------------------------------
-- 7. Nhật ký sự kiện: LOGIN, LOGIN_REJECTED, LOGOUT, JOIN_ROOM, DISCONNECT, RECONNECT, KICKED,
--    FOCUS_LOST, FOCUS_GAINED, SUBMIT, AUTO_SUBMIT, EXAM_*, QUESTION_*, TLS_REJECTED, SERVER_RECOVERY...
-- ---------------------------------------------------------------------
IF OBJECT_ID(N'dbo.event_logs', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.event_logs (
        id              BIGINT IDENTITY(1,1) PRIMARY KEY,
        exam_id         BIGINT         NULL REFERENCES dbo.exams(id),
        actor_type      VARCHAR(10)    NOT NULL CHECK (actor_type IN ('ADMIN','STUDENT','SYSTEM')),
        actor_id        NVARCHAR(50)   NULL,
        event_type      VARCHAR(30)    NOT NULL,
        detail          NVARCHAR(1000) NULL,
        ip_address      VARCHAR(45)    NULL,
        created_at      BIGINT         NOT NULL
    );
    CREATE INDEX idx_logs_exam_time ON dbo.event_logs(exam_id, created_at);
END
GO
