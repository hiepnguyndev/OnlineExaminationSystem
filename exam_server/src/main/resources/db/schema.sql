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
-- 1. Tài khoản quản trị
-- ---------------------------------------------------------------------
IF OBJECT_ID(N'dbo.admins', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.admins (
        id              BIGINT IDENTITY(1,1) PRIMARY KEY,
        username        NVARCHAR(50)  NOT NULL UNIQUE,
        password_hash   VARCHAR(100)  NOT NULL,     -- pbkdf2$<số vòng>$<Base64> (bản cũ: chỉ có Base64)
        salt            VARCHAR(50)   NOT NULL,     -- Base64(16 byte ngẫu nhiên)
        full_name       NVARCHAR(100) NOT NULL,
        created_at      BIGINT        NOT NULL
    );
END
GO

-- ---------------------------------------------------------------------
-- 1b. Tài khoản giám thị (đăng nhập ở cổng giám thị; chỉ thấy các phòng thi được phân công)
-- ---------------------------------------------------------------------
IF OBJECT_ID(N'dbo.proctors', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.proctors (
        id              BIGINT IDENTITY(1,1) PRIMARY KEY,
        username        NVARCHAR(50)  NOT NULL UNIQUE,
        password_hash   VARCHAR(100)  NOT NULL,     -- pbkdf2$<số vòng>$<Base64> (bản cũ: chỉ có Base64)
        salt            VARCHAR(50)   NOT NULL,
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

-- Nâng cấp CSDL cũ: mức độ khó 1 = Dễ, 2 = Trung bình, 3 = Khó (câu cũ mặc định Trung bình)
IF COL_LENGTH(N'dbo.questions', N'difficulty') IS NULL
    ALTER TABLE dbo.questions ADD difficulty TINYINT NOT NULL CONSTRAINT df_questions_difficulty DEFAULT 2;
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
-- 3b. Kỳ thi (nhóm nhiều PHÒNG THI). Mỗi phòng thi là một dòng trong bảng exams bên dưới.
-- ---------------------------------------------------------------------
IF OBJECT_ID(N'dbo.exam_series', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.exam_series (
        id              BIGINT IDENTITY(1,1) PRIMARY KEY,
        name            NVARCHAR(200) NOT NULL,
        created_by      BIGINT        NULL REFERENCES dbo.admins(id),
        created_at      BIGINT        NOT NULL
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
        created_at          BIGINT        NOT NULL,
        series_id           BIGINT        NULL CONSTRAINT fk_exams_series REFERENCES dbo.exam_series(id)
    );
    CREATE INDEX idx_exams_status ON dbo.exams(status);
END
GO

-- Nâng cấp CSDL cũ (chạy lại nhiều lần không lỗi): thêm cột series_id nếu chưa có
IF COL_LENGTH(N'dbo.exams', N'series_id') IS NULL
    ALTER TABLE dbo.exams ADD series_id BIGINT NULL CONSTRAINT fk_exams_series REFERENCES dbo.exam_series(id);
GO

-- ---------------------------------------------------------------------
-- 4b. Phân công: giám thị nào giám sát phòng thi nào, thí sinh nào thi phòng nào.
--     Giám thị chỉ thấy/điều khiển phòng được gán; thí sinh chỉ vào được phòng được gán.
-- ---------------------------------------------------------------------
IF OBJECT_ID(N'dbo.room_proctors', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.room_proctors (
        exam_id         BIGINT NOT NULL REFERENCES dbo.exams(id),
        proctor_id      BIGINT NOT NULL REFERENCES dbo.proctors(id),
        CONSTRAINT pk_room_proctors PRIMARY KEY (exam_id, proctor_id)
    );
    CREATE INDEX idx_room_proctors_proctor ON dbo.room_proctors(proctor_id);
END
GO

IF OBJECT_ID(N'dbo.room_students', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.room_students (
        exam_id         BIGINT NOT NULL REFERENCES dbo.exams(id),
        student_id      BIGINT NOT NULL REFERENCES dbo.students(id),
        CONSTRAINT pk_room_students PRIMARY KEY (exam_id, student_id)
    );
    CREATE INDEX idx_room_students_student ON dbo.room_students(student_id);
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
        actor_type      VARCHAR(10)    NOT NULL CONSTRAINT ck_event_actor CHECK (actor_type IN ('ADMIN','PROCTOR','STUDENT','SYSTEM')),
        actor_id        NVARCHAR(50)   NULL,
        event_type      VARCHAR(30)    NOT NULL,
        detail          NVARCHAR(1000) NULL,
        ip_address      VARCHAR(45)    NULL,
        created_at      BIGINT         NOT NULL
    );
    CREATE INDEX idx_logs_exam_time ON dbo.event_logs(exam_id, created_at);
END
GO

-- Nâng cấp CSDL cũ: ràng buộc actor_type của event_logs chưa có 'PROCTOR' -> thay bằng ràng buộc mới
DECLARE @cn sysname = (SELECT TOP 1 cc.name FROM sys.check_constraints cc
                       WHERE cc.parent_object_id = OBJECT_ID(N'dbo.event_logs')
                         AND cc.definition LIKE N'%SYSTEM%' AND cc.definition NOT LIKE N'%PROCTOR%');
IF @cn IS NOT NULL
BEGIN
    EXEC(N'ALTER TABLE dbo.event_logs DROP CONSTRAINT [' + @cn + N']');
    ALTER TABLE dbo.event_logs ADD CONSTRAINT ck_event_actor CHECK (actor_type IN ('ADMIN','PROCTOR','STUDENT','SYSTEM'));
END
GO

-- Khóa tài khoản (không đăng nhập được, dữ liệu vẫn giữ)
IF COL_LENGTH(N'dbo.students', N'is_locked') IS NULL
    ALTER TABLE dbo.students ADD is_locked BIT NOT NULL CONSTRAINT df_students_locked DEFAULT 0;
GO
IF COL_LENGTH(N'dbo.proctors', N'is_locked') IS NULL
    ALTER TABLE dbo.proctors ADD is_locked BIT NOT NULL CONSTRAINT df_proctors_locked DEFAULT 0;
GO

-- unique_papers = 1: exam_questions là KHO câu của phòng, mỗi thí sinh rút riêng theo *_count (hoặc question_count nếu NULL)
IF COL_LENGTH(N'dbo.exams', N'unique_papers') IS NULL
    ALTER TABLE dbo.exams ADD unique_papers BIT NOT NULL CONSTRAINT df_exams_unique DEFAULT 0,
        easy_count INT NULL, medium_count INT NULL, hard_count INT NULL;
GO
-- Trang web chỉ hiện đề khi đang toàn màn hình
IF COL_LENGTH(N'dbo.exams', N'require_fullscreen') IS NULL
    ALTER TABLE dbo.exams ADD require_fullscreen BIT NOT NULL CONSTRAINT df_exams_fullscreen DEFAULT 1;
GO

IF COL_LENGTH(N'dbo.exams', N'require_camera') IS NULL
    ALTER TABLE dbo.exams ADD require_camera BIT NOT NULL CONSTRAINT df_exams_camera DEFAULT 0;
GO

-- Cộng giờ riêng và đình chỉ từng thí sinh
IF COL_LENGTH(N'dbo.attempts', N'extra_minutes') IS NULL
    ALTER TABLE dbo.attempts ADD extra_minutes INT NOT NULL CONSTRAINT df_attempts_extra DEFAULT 0,
        suspended_reason NVARCHAR(300) NULL;
GO

-- Tra cứu thí sinh theo lớp (phân công cả lớp vào phòng thi)
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = N'idx_students_class' AND object_id = OBJECT_ID(N'dbo.students'))
    CREATE INDEX idx_students_class ON dbo.students(class_name);
GO
