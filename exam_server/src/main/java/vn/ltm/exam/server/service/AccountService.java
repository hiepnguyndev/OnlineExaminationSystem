package vn.ltm.exam.server.service;

import vn.ltm.exam.common.dto.Dtos.CsvImportResult;
import vn.ltm.exam.common.dto.Dtos.ImportError;
import vn.ltm.exam.common.dto.Dtos.ProctorCreateRequest;
import vn.ltm.exam.common.dto.Dtos.ProctorDto;
import vn.ltm.exam.common.dto.Dtos.RoomAssignRequest;
import vn.ltm.exam.common.dto.Dtos.RoomAssignResult;
import vn.ltm.exam.common.dto.Dtos.StudentCreateRequest;
import vn.ltm.exam.common.dto.Dtos.StudentDto;
import vn.ltm.exam.common.dto.Dtos.StudentListResult;
import vn.ltm.exam.common.model.Enums.ExamStatus;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.common.util.Csv;
import vn.ltm.exam.server.dao.AssignmentDao;
import vn.ltm.exam.server.dao.ExamDao;
import vn.ltm.exam.server.dao.Rows.ExamRow;
import vn.ltm.exam.server.dao.Rows.ProctorRow;
import vn.ltm.exam.server.dao.Rows.StudentRow;
import vn.ltm.exam.server.dao.UserDao;
import vn.ltm.exam.server.dao.UserDao.NewStudent;
import vn.ltm.exam.server.dao.UserDao.UpsertResult;
import vn.ltm.exam.server.db.DataAccessException;
import vn.ltm.exam.server.db.Database;
import vn.ltm.exam.server.handler.ApiException;
import vn.ltm.exam.server.log.EventLogger;
import vn.ltm.exam.server.log.EventLogger.Actor;
import vn.ltm.exam.server.security.PasswordHasher;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Nghiệp vụ của quản trị: tạo tài khoản giám thị, tạo/nhập thí sinh, phân công phòng thi.
 * Mật khẩu luôn được băm (SHA-256 + salt) trước khi ghi CSDL.
 */
public class AccountService {
    public static final String DEFAULT_STUDENT_PASSWORD = "HAU@123";
    public static final int MIN_PASSWORD = 6;
    public static final int MAX_STUDENT_IMPORT = 20_000;
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9._-]{3,50}");
    private static final Pattern STUDENT_CODE = Pattern.compile("[A-Z0-9._-]{2,20}");

    private final UserDao users;
    private final AssignmentDao assignments;
    private final ExamDao exams;
    private final EventLogger logger;

    public AccountService(UserDao users, AssignmentDao assignments, ExamDao exams, EventLogger logger) {
        this.users = users;
        this.assignments = assignments;
        this.exams = exams;
        this.logger = logger;
    }

    // ------------------------------------------------------------ giám thị

    public ProctorDto createProctor(ProctorCreateRequest req, String admin) {
        String username = trim(req.username());
        String fullName = trim(req.fullName());
        if (!USERNAME.matcher(username).matches()) fail("Tên đăng nhập gồm 3-50 ký tự chữ, số, '.', '_' hoặc '-'");
        if (fullName.isEmpty() || fullName.length() > 100) fail("Họ tên không được trống (tối đa 100 ký tự)");
        requirePassword(req.password());
        String salt = PasswordHasher.newSalt();
        long id;
        try {
            id = users.insertProctor(username, fullName, PasswordHasher.hash(req.password(), salt), salt,
                    System.currentTimeMillis());
        } catch (DataAccessException e) {
            if (isDuplicate(e)) fail("Tên đăng nhập \"" + username + "\" đã tồn tại");
            throw e;
        }
        logger.log(null, Actor.ADMIN, admin, "PROCTOR_CREATE", username, null);
        return new ProctorDto(id, username, fullName);
    }

    public List<ProctorDto> listProctors() {
        return users.listProctors().stream().map(p -> new ProctorDto(p.id(), p.username(), p.fullName())).toList();
    }

    // ------------------------------------------------------------ thí sinh

    /** @return "CREATED" hoặc "UPDATED" */
    public String createStudent(StudentCreateRequest req, String admin) {
        String code = normalizeCode(req.studentCode());
        String name = trim(req.fullName());
        String cls = emptyToNull(trim(req.className()));
        validateStudent(code, name, cls);
        boolean exists = users.findStudent(code).isPresent();
        String password = req.password() == null || req.password().isEmpty() ? null : req.password();
        if (password != null) requirePassword(password);
        if (!exists && password == null) password = DEFAULT_STUDENT_PASSWORD;
        UpsertResult r = users.upsertStudents(List.of(newStudent(code, name, cls, password)));
        logger.log(null, Actor.ADMIN, admin, "STUDENT_SAVE", code, null);
        return r.created() > 0 ? "CREATED" : "UPDATED";
    }

    public StudentListResult listStudents(String keyword, String className) {
        UserDao.StudentPage p = users.listStudents(emptyToNull(trim(keyword)), emptyToNull(trim(className)), 1000);
        return new StudentListResult(p.total(), p.items().stream().map(AccountService::toDto).toList());
    }

    /**
     * Nhập danh sách thí sinh từ CSV: student_code,full_name,class_name[,password]
     * Mã SV đã có thì cập nhật họ tên/lớp (đổi mật khẩu chỉ khi có cột password); mã mới mà để trống mật khẩu
     * thì dùng mật khẩu mặc định.
     */
    public CsvImportResult importStudents(String csv, String admin) {
        if (csv == null || csv.isBlank()) throw new ApiException(ErrorCode.BAD_REQUEST, "File rỗng");
        List<ImportError> errors = new ArrayList<>();
        Map<String, String[]> rows = new LinkedHashMap<>();      // mã SV -> {tên, lớp, mật khẩu}
        boolean first = true;
        for (Csv.Row row : Csv.parse(csv)) {
            if (row.isBlank()) continue;
            if (first) {
                first = false;
                String h = row.get(0).toLowerCase().replace(" ", "").replace("_", "");
                if (h.equals("studentcode") || h.equals("masv") || h.equals("mssv") || h.equals("mãsv")
                        || h.equals("mãsinhviên") || h.equals("masinhvien")) continue;     // dòng tiêu đề
            }
            if (rows.size() + errors.size() >= MAX_STUDENT_IMPORT) {
                errors.add(new ImportError(row.line(), "Vượt quá " + MAX_STUDENT_IMPORT + " dòng, phần còn lại bị bỏ qua"));
                break;
            }
            String code = normalizeCode(row.get(0));
            String name = row.get(1);
            String cls = emptyToNull(row.get(2));
            String pass = row.get(3);
            try {
                validateStudent(code, name, cls);
                if (!pass.isEmpty()) requirePassword(pass);
                if (rows.containsKey(code)) throw new ApiException(ErrorCode.VALIDATION_FAILED, "Mã SV " + code + " bị lặp trong file");
                rows.put(code, new String[]{name, cls, pass.isEmpty() ? null : pass});
            } catch (ApiException e) {
                errors.add(new ImportError(row.line(), e.getMessage()));
            }
        }
        int imported = 0;
        if (!rows.isEmpty()) {
            Set<String> existing = users.findStudentIds(rows.keySet()).keySet();
            List<String[]> list = new ArrayList<>();
            rows.forEach((code, v) -> list.add(new String[]{code, v[0], v[1], v[2], existing.contains(code) ? "1" : "0"}));
            // Băm mật khẩu song song (mỗi mật khẩu ~10.000 vòng SHA-256)
            List<NewStudent> students = list.parallelStream().map(v -> {
                String pass = v[3];
                if (pass == null && v[4].equals("0")) pass = DEFAULT_STUDENT_PASSWORD;
                return newStudent(v[0], v[1], v[2], pass);
            }).toList();
            UpsertResult r = users.upsertStudents(students);
            imported = r.created() + r.updated();
        }
        logger.log(null, Actor.ADMIN, admin, "STUDENT_IMPORT", imported + " thí sinh, " + errors.size() + " dòng lỗi", null);
        return new CsvImportResult(imported, errors);
    }

    // ------------------------------------------------------------ phân công phòng thi

    public RoomAssignResult assign(RoomAssignRequest req, String admin) {
        if (req.examId() == null) throw new ApiException(ErrorCode.BAD_REQUEST, "Thiếu examId");
        ExamRow exam = exams.findById(req.examId())
                .orElseThrow(() -> new ApiException(ErrorCode.ROOM_NOT_FOUND, "Không có phòng thi id=" + req.examId()));

        List<Long> proctorIds = null;
        if (req.proctorIds() != null) {
            Set<Long> valid = new LinkedHashSet<>();
            for (ProctorRow p : users.listProctors()) valid.add(p.id());
            for (Long id : req.proctorIds()) {
                if (id == null || !valid.contains(id)) fail("Giám thị id=" + id + " không tồn tại");
            }
            proctorIds = new ArrayList<>(new LinkedHashSet<>(req.proctorIds()));
        }

        List<Long> studentIds = new ArrayList<>();
        boolean replace = Boolean.TRUE.equals(req.replaceStudents());
        boolean touchStudents = (req.studentCodes() != null && !req.studentCodes().isEmpty())
                || (req.className() != null && !req.className().isBlank()) || replace;
        if (touchStudents) {
            if (replace && exam.status() != ExamStatus.DRAFT && exam.status() != ExamStatus.OPEN) {
                fail("Chỉ thay thế danh sách thí sinh khi phòng chưa bắt đầu (trạng thái hiện tại: " + exam.status() + ")");
            }
            if (req.studentCodes() != null && !req.studentCodes().isEmpty()) {
                Set<String> codes = new LinkedHashSet<>();
                for (String c : req.studentCodes()) {
                    String n = normalizeCode(c);
                    if (!n.isEmpty()) codes.add(n);
                }
                Map<String, Long> found = users.findStudentIds(codes);
                List<String> missing = codes.stream().filter(c -> !found.containsKey(c)).toList();
                if (!missing.isEmpty()) {
                    fail("Không có thí sinh nào với mã: " + String.join(", ", missing.stream().limit(10).toList())
                            + (missing.size() > 10 ? " ... (+" + (missing.size() - 10) + ")" : "")
                            + ". Hãy tạo tài khoản trước khi phân phòng.");
                }
                studentIds.addAll(found.values());
            }
            if (req.className() != null && !req.className().isBlank()) {
                List<Long> byClass = users.findStudentIdsByClass(req.className().trim());
                if (byClass.isEmpty()) fail("Không có thí sinh nào thuộc lớp \"" + req.className().trim() + "\"");
                studentIds.addAll(byClass);
            }
        }

        if (proctorIds != null) assignments.setProctors(exam.id(), proctorIds);
        if (touchStudents) assignments.assignStudents(exam.id(), studentIds, replace);
        logger.log(exam.id(), Actor.ADMIN, admin, "ROOM_ASSIGN", "giám thị="
                + (proctorIds == null ? "giữ nguyên" : proctorIds.size()) + ", thí sinh +" + studentIds.size()
                + (replace ? " (thay thế)" : ""), null);
        return current(exam.id());
    }

    public RoomAssignResult current(long examId) {
        exams.findById(examId).orElseThrow(() -> new ApiException(ErrorCode.ROOM_NOT_FOUND, "Không có phòng thi id=" + examId));
        List<ProctorDto> proctors = assignments.proctorsOf(examId).stream()
                .map(p -> new ProctorDto(p.id(), p.username(), p.fullName())).toList();
        List<StudentDto> students = assignments.studentsOf(examId).stream().map(AccountService::toDto).toList();
        return new RoomAssignResult(examId, proctors, students);
    }

    // ------------------------------------------------------------ tiện ích

    private static NewStudent newStudent(String code, String name, String cls, String password) {
        if (password == null) return new NewStudent(code, name, cls, null, null);
        String salt = PasswordHasher.newSalt();
        return new NewStudent(code, name, cls, PasswordHasher.hash(password, salt), salt);
    }

    private static StudentDto toDto(StudentRow s) {
        return new StudentDto(s.studentCode(), s.fullName(), s.className());
    }

    private static void validateStudent(String code, String name, String cls) {
        if (!STUDENT_CODE.matcher(code).matches()) fail("Mã sinh viên gồm 2-20 ký tự chữ, số, '.', '_' hoặc '-' (\"" + code + "\")");
        if (name.isEmpty() || name.length() > 100) fail("Họ tên không được trống (tối đa 100 ký tự)");
        if (cls != null && cls.length() > 50) fail("Tên lớp tối đa 50 ký tự");
    }

    private static void requirePassword(String password) {
        if (password == null || password.length() < MIN_PASSWORD) fail("Mật khẩu phải có ít nhất " + MIN_PASSWORD + " ký tự");
    }

    private static boolean isDuplicate(DataAccessException e) {
        return e.getCause() instanceof SQLException sql && Database.isDuplicateKey(sql);
    }

    private static String normalizeCode(String s) {
        return trim(s).toUpperCase();
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    private static void fail(String message) {
        throw new ApiException(ErrorCode.VALIDATION_FAILED, message);
    }
}
