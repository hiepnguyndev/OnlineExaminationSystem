-- =====================================================================
-- Lược đồ CSDL SQLite cho hệ thống thi trắc nghiệm
-- Quy ước:
--   * Thời gian lưu dạng INTEGER = epoch milliseconds (UTC) do SERVER sinh ra.
--   * Boolean lưu INTEGER 0/1.
--   * Script idempotent (IF NOT EXISTS) -> server chạy mỗi lần khởi động.
-- =====================================================================

PRAGMA foreign_keys = ON;
-- WAL cho phép đọc song song khi đang ghi (nhiều thí sinh auto-save cùng lúc)
PRAGMA journal_mode = WAL;

-- ---------------------------------------------------------------------
-- 1. Tài khoản giám thị
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS admins (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    username        TEXT    NOT NULL UNIQUE,
    password_hash   TEXT    NOT NULL,          -- Base64(SHA-256 lặp nhiều vòng của salt+password)
    salt            TEXT    NOT NULL,          -- Base64(16 byte ngẫu nhiên)
    full_name       TEXT    NOT NULL,
    created_at      INTEGER NOT NULL
);

-- ---------------------------------------------------------------------
-- 2. Thí sinh (đăng nhập bằng mã sinh viên + mật khẩu)
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS students (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    student_code    TEXT    NOT NULL UNIQUE,   -- mã sinh viên, dùng làm tên đăng nhập
    full_name       TEXT    NOT NULL,
    class_name      TEXT,
    password_hash   TEXT    NOT NULL,
    salt            TEXT    NOT NULL,
    created_at      INTEGER NOT NULL
);

-- ---------------------------------------------------------------------
-- 3. Ngân hàng câu hỏi (1 đáp án đúng / câu)
--    Xóa mềm (is_deleted) để không làm hỏng các kỳ thi cũ đã dùng câu hỏi.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS questions (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    content         TEXT    NOT NULL,
    topic           TEXT,                      -- chủ đề/chương (tùy chọn, để lọc)
    is_deleted      INTEGER NOT NULL DEFAULT 0 CHECK (is_deleted IN (0,1)),
    created_by      INTEGER REFERENCES admins(id),
    created_at      INTEGER NOT NULL,
    updated_at      INTEGER NOT NULL
);

-- Mỗi phương án có ID riêng. Client chỉ thấy option_id + nội dung,
-- KHÔNG thấy is_correct -> xáo thứ tự thoải mái mà server vẫn chấm đúng.
CREATE TABLE IF NOT EXISTS question_options (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    question_id     INTEGER NOT NULL REFERENCES questions(id) ON DELETE CASCADE,
    position        INTEGER NOT NULL,          -- thứ tự gốc: 0=A, 1=B, 2=C, 3=D
    content         TEXT    NOT NULL,
    is_correct      INTEGER NOT NULL DEFAULT 0 CHECK (is_correct IN (0,1)),
    UNIQUE (question_id, position)
);
CREATE INDEX IF NOT EXISTS idx_options_question ON question_options(question_id);

-- ---------------------------------------------------------------------
-- 4. Kỳ thi
--    status: DRAFT -> OPEN (thí sinh vào phòng chờ) -> RUNNING -> ENDED
--    ends_at là mốc kết thúc DUY NHẤT do server quản lý; gia hạn = cộng thêm vào ends_at.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS exams (
    id                  INTEGER PRIMARY KEY AUTOINCREMENT,
    name                TEXT    NOT NULL,
    room_code           TEXT    NOT NULL UNIQUE,
    duration_minutes    INTEGER NOT NULL CHECK (duration_minutes > 0),
    question_count      INTEGER NOT NULL CHECK (question_count > 0),
    shuffle_questions   INTEGER NOT NULL DEFAULT 1 CHECK (shuffle_questions IN (0,1)),
    shuffle_options     INTEGER NOT NULL DEFAULT 1 CHECK (shuffle_options IN (0,1)),
    allow_late_join     INTEGER NOT NULL DEFAULT 1 CHECK (allow_late_join IN (0,1)),
    status              TEXT    NOT NULL DEFAULT 'DRAFT'
                        CHECK (status IN ('DRAFT','OPEN','RUNNING','ENDED')),
    started_at          INTEGER,               -- lúc giám thị bấm Bắt đầu
    ends_at             INTEGER,               -- started_at + duration (+ gia hạn)
    ended_at            INTEGER,               -- lúc thực sự kết thúc (hết giờ / kết thúc sớm)
    created_by          INTEGER REFERENCES admins(id),
    created_at          INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_exams_status ON exams(status);

-- Bộ câu hỏi CỐ ĐỊNH của kỳ thi (rút ngẫu nhiên từ ngân hàng khi tạo kỳ thi).
-- Mọi thí sinh cùng bộ câu, chỉ khác thứ tự.
CREATE TABLE IF NOT EXISTS exam_questions (
    exam_id         INTEGER NOT NULL REFERENCES exams(id) ON DELETE CASCADE,
    question_id     INTEGER NOT NULL REFERENCES questions(id),
    order_no        INTEGER NOT NULL,          -- thứ tự gốc (khi tắt xáo đề)
    PRIMARY KEY (exam_id, question_id)
);

-- ---------------------------------------------------------------------
-- 5. Lượt thi của từng thí sinh trong một kỳ thi
--    status: WAITING (đã vào phòng, chờ bắt đầu) -> IN_PROGRESS -> SUBMITTED | AUTO_SUBMITTED
--    question_order / option_order lưu JSON để vào lại vẫn thấy ĐÚNG thứ tự cũ.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS attempts (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    exam_id         INTEGER NOT NULL REFERENCES exams(id) ON DELETE CASCADE,
    student_id      INTEGER NOT NULL REFERENCES students(id),
    status          TEXT    NOT NULL DEFAULT 'WAITING'
                    CHECK (status IN ('WAITING','IN_PROGRESS','SUBMITTED','AUTO_SUBMITTED')),
    question_order  TEXT,                      -- JSON: [12, 5, 33, ...]
    option_order    TEXT,                      -- JSON: {"12":[47,45,48,46], ...}
    joined_at       INTEGER NOT NULL,
    started_at      INTEGER,                   -- lúc thí sinh nhận đề (vào muộn thì > exams.started_at)
    submitted_at    INTEGER,
    correct_count   INTEGER,
    total_questions INTEGER,
    score           REAL,                      -- thang 10, làm tròn 2 chữ số
    UNIQUE (exam_id, student_id)               -- mỗi thí sinh chỉ có 1 lượt / kỳ thi
);
CREATE INDEX IF NOT EXISTS idx_attempts_exam ON attempts(exam_id);

-- ---------------------------------------------------------------------
-- 6. Đáp án đã chọn (auto-save: UPSERT mỗi lần thí sinh chọn/đổi)
--    Lưu option_id chứ KHÔNG lưu chữ cái A/B/C/D -> xáo đáp án không ảnh hưởng chấm.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS answers (
    attempt_id          INTEGER NOT NULL REFERENCES attempts(id) ON DELETE CASCADE,
    question_id         INTEGER NOT NULL REFERENCES questions(id),
    selected_option_id  INTEGER REFERENCES question_options(id),   -- NULL = bỏ chọn
    flagged             INTEGER NOT NULL DEFAULT 0 CHECK (flagged IN (0,1)),
    updated_at          INTEGER NOT NULL,
    PRIMARY KEY (attempt_id, question_id)
);

-- ---------------------------------------------------------------------
-- 7. Nhật ký sự kiện
--    event_type: LOGIN, LOGIN_REJECTED, LOGOUT, JOIN_ROOM, DISCONNECT, RECONNECT,
--                FOCUS_LOST, FOCUS_GAINED, SUBMIT, AUTO_SUBMIT,
--                EXAM_OPEN, EXAM_START, EXAM_END, EXAM_EXTEND, SERVER_RECOVERY
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS event_logs (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    exam_id         INTEGER REFERENCES exams(id),
    actor_type      TEXT    NOT NULL CHECK (actor_type IN ('ADMIN','STUDENT','SYSTEM')),
    actor_id        TEXT,                      -- username hoặc mã sinh viên
    event_type      TEXT    NOT NULL,
    detail          TEXT,                      -- JSON/ghi chú tự do
    ip_address      TEXT,
    created_at      INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_logs_exam_time ON event_logs(exam_id, created_at);
