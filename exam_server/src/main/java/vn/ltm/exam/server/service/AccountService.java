package vn.ltm.exam.server.service;

import vn.ltm.exam.common.dto.Dtos.AccountDeleted;
import vn.ltm.exam.common.dto.Dtos.AccountsLocked;
import vn.ltm.exam.common.dto.Dtos.Credential;
import vn.ltm.exam.common.dto.Dtos.CsvImportResult;
import vn.ltm.exam.common.dto.Dtos.ImportError;
import vn.ltm.exam.common.dto.Dtos.PasswordsIssued;
import vn.ltm.exam.common.dto.Dtos.ProctorCreateRequest;
import vn.ltm.exam.common.dto.Dtos.ProctorDto;
import vn.ltm.exam.common.dto.Dtos.RoomAssignRequest;
import vn.ltm.exam.common.dto.Dtos.RoomAssignResult;
import vn.ltm.exam.common.dto.Dtos.StudentCreateRequest;
import vn.ltm.exam.common.dto.Dtos.StudentDto;
import vn.ltm.exam.common.dto.Dtos.StudentListResult;
import vn.ltm.exam.common.model.Enums.ExamStatus;
import vn.ltm.exam.common.model.Enums.Role;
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
import vn.ltm.exam.server.session.SessionManager;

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
 * Mật khẩu luôn được băm (PBKDF2 + salt) trước khi ghi CSDL. Không có mật khẩu mặc định: để trống thì server sinh
 * ngẫu nhiên cho từng người và trả về ĐÚNG MỘT LẦN để in phiếu tài khoản.
 */
public class AccountService {
    public static final int MIN_PASSWORD = AuthService.MIN_PASSWORD;
    private static final int MAX_RESET = 5_000;
    public static final int MAX_STUDENT_IMPORT = 20_000;
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9._-]{3,50}");
    private static final Pattern STUDENT_CODE = Pattern.compile("[A-Z0-9._-]{2,20}");

    private final UserDao users;
    private final AssignmentDao assignments;
    private final ExamDao exams;
    private final EventLogger logger;
    private final SessionManager sessions;
    private final AuthService auth;

    public AccountService(UserDao users, AssignmentDao assignments, ExamDao exams, EventLogger logger,
                          SessionManager sessions, AuthService auth) {
        this.users = users;
        this.assignments = assignments;
        this.exams = exams;
        this.logger = logger;
        this.sessions = sessions;
        this.auth = auth;
    }

    // ------------------------------------------------------------ cấp lại mật khẩu, khóa tài khoản

    private record Account(Role role, long id, String username, String fullName, String className) { }

    /** Sinh mật khẩu mới cho từng tài khoản; phiên đang đăng nhập bị ngắt. */
    public PasswordsIssued resetPasswords(String kind, List<String> usernames, String admin) {
        List<Account> list = find(kind, usernames);
        List<Credential> out = list.parallelStream().map(a -> {
            String pass = PasswordHasher.generate();
            String salt = PasswordHasher.newSalt();
            users.updatePassword(AuthService.tableOf(a.role()), a.id(), PasswordHasher.hashGenerated(pass, salt), salt);
            return new Credential(a.username(), a.fullName(), a.className(), pass);
        }).toList();
        for (Account a : list) {
            auth.accountChanged(a.role(), a.username());
            sessions.kick(a.role(), a.username(), "PASSWORD_RESET", "Mật khẩu của bạn đã được cấp lại. Hãy đăng nhập bằng mật khẩu mới.");
        }
        logger.log(null, Actor.ADMIN, admin, "PASSWORD_RESET", kind + ": " + summary(list), null);
        return new PasswordsIssued(kind, out);
    }

    public AccountsLocked setLocked(String kind, List<String> usernames, boolean locked, String admin) {
        List<Account> list = find(kind, usernames);
        for (Account a : list) {
            users.setLocked(AuthService.tableOf(a.role()), a.id(), locked);
            auth.accountChanged(a.role(), a.username());
            if (locked) sessions.kick(a.role(), a.username(), "ACCOUNT_LOCKED", "Tài khoản của bạn đã bị quản trị viên khóa.");
        }
        logger.log(null, Actor.ADMIN, admin, locked ? "ACCOUNT_LOCK" : "ACCOUNT_UNLOCK", kind + ": " + summary(list), null);
        return new AccountsLocked(kind, list.stream().map(Account::username).toList(), locked);
    }

    private List<Account> find(String kind, List<String> usernames) {
        if (usernames == null || usernames.isEmpty()) fail("Chưa chọn tài khoản nào");
        if (usernames.size() > MAX_RESET) fail("Mỗi lần chỉ xử lý tối đa " + MAX_RESET + " tài khoản");
        List<Account> list = new ArrayList<>();
        if ("PROCTOR".equals(kind)) {
            Set<String> want = new LinkedHashSet<>(usernames);
            for (ProctorRow p : users.listProctors()) {
                if (want.contains(p.username())) list.add(new Account(Role.PROCTOR, p.id(), p.username(), p.fullName(), null));
            }
        } else if ("STUDENT".equals(kind)) {
            Set<String> codes = new LinkedHashSet<>();
            for (String u : usernames) codes.add(normalizeCode(u));
            for (StudentRow s : users.findStudents(codes)) {
                list.add(new Account(Role.STUDENT, s.id(), s.studentCode(), s.fullName(), s.className()));
            }
            list.sort(java.util.Comparator.comparing(Account::username));
        } else {
            throw new ApiException(ErrorCode.BAD_REQUEST, "kind phải là PROCTOR hoặc STUDENT");
        }
        if (list.isEmpty()) fail("Không tìm thấy tài khoản nào trong danh sách");
        return list;
    }

    private static String summary(List<Account> list) {
        return list.size() + " tài khoản: " + String.join(", ", list.stream().limit(20).map(Account::username).toList())
                + (list.size() > 20 ? "..." : "");
    }

    // ------------------------------------------------------------ xóa tài khoản

    public AccountDeleted deleteProctors(List<Long> ids, String admin) {
        if (ids == null || ids.isEmpty()) fail("Chưa chọn giám thị nào");
        List<String> deleted = users.deleteProctors(new LinkedHashSet<>(ids));
        for (String u : deleted) {
            sessions.kick(Role.PROCTOR, u, "ACCOUNT_DELETED", "Tài khoản của bạn đã bị quản trị viên xóa.");
        }
        logger.log(null, Actor.ADMIN, admin, "PROCTOR_DELETE", String.join(", ", deleted), null);
        return new AccountDeleted("PROCTOR", deleted, List.of());
    }

    public AccountDeleted deleteStudents(List<String> codes, String admin) {
        Set<String> set = new LinkedHashSet<>();
        if (codes != null) for (String c : codes) { String n = normalizeCode(c); if (!n.isEmpty()) set.add(n); }
        if (set.isEmpty()) fail("Chưa chọn thí sinh nào");
        UserDao.StudentDeleteResult r = users.deleteStudents(set);
        for (String code : r.deleted()) {
            sessions.kick(Role.STUDENT, code, "ACCOUNT_DELETED", "Tài khoản của bạn đã bị quản trị viên xóa.");
        }
        logger.log(null, Actor.ADMIN, admin, "STUDENT_DELETE", r.deleted().size() + " thí sinh"
                + (r.withAttempts().isEmpty() ? "" : ", giữ lại " + r.withAttempts().size() + " đã có bài làm"), null);
        return new AccountDeleted("STUDENT", r.deleted(), r.withAttempts());
    }

    // ------------------------------------------------------------ giám thị

    /** @return mật khẩu server vừa sinh, hoặc null nếu quản trị tự đặt */
    public String createProctor(ProctorCreateRequest req, String admin) {
        String username = trim(req.username());
        String fullName = trim(req.fullName());
        if (!USERNAME.matcher(username).matches()) fail("Tên đăng nhập gồm 3-50 ký tự chữ, số, '.', '_' hoặc '-'");
        if (fullName.isEmpty() || fullName.length() > 100) fail("Họ tên không được trống (tối đa 100 ký tự)");
        String given = req.password() == null || req.password().isEmpty() ? null : req.password();
        if (given != null) requirePassword(given);
        String issued = given == null ? PasswordHasher.generate() : null;
        String salt = PasswordHasher.newSalt();
        try {
            users.insertProctor(username, fullName, given != null ? PasswordHasher.hash(given, salt)
                    : PasswordHasher.hashGenerated(issued, salt), salt, System.currentTimeMillis());
        } catch (DataAccessException e) {
            if (isDuplicate(e)) fail("Tên đăng nhập \"" + username + "\" đã tồn tại");
            throw e;
        }
        logger.log(null, Actor.ADMIN, admin, "PROCTOR_CREATE", username, null);
        return issued;
    }

    public List<ProctorDto> listProctors() {
        return users.listProctors().stream().map(AccountService::toDto).toList();
    }

    // ------------------------------------------------------------ thí sinh

    /** action: "CREATED" | "UPDATED"; issued: mật khẩu server vừa sinh cho thí sinh mới (null nếu không sinh). */
    public record StudentSaved(String action, String issued) { }

    public StudentSaved createStudent(StudentCreateRequest req, String admin) {
        String code = normalizeCode(req.studentCode());
        String name = trim(req.fullName());
        String cls = emptyToNull(trim(req.className()));
        validateStudent(code, name, cls);
        boolean exists = users.findStudent(code).isPresent();
        String password = req.password() == null || req.password().isEmpty() ? null : req.password();
        if (password != null) requirePassword(password);
        String issued = !exists && password == null ? PasswordHasher.generate() : null;
        UpsertResult r = users.upsertStudents(List.of(newStudent(code, name, cls, password, issued)));
        if (password != null) auth.accountChanged(Role.STUDENT, code);
        logger.log(null, Actor.ADMIN, admin, "STUDENT_SAVE", code, null);
        return new StudentSaved(r.created() > 0 ? "CREATED" : "UPDATED", issued);
    }

    public StudentListResult listStudents(String keyword, String className) {
        UserDao.StudentPage p = users.listStudents(emptyToNull(trim(keyword)), emptyToNull(trim(className)), 1000);
        return new StudentListResult(p.total(), p.items().stream().map(AccountService::toDto).toList(), users.listClassNames());
    }

    /**
     * Nhập danh sách thí sinh từ CSV: student_code,full_name,class_name[,password]
     * Mã SV đã có thì cập nhật họ tên/lớp (đổi mật khẩu chỉ khi có cột password); mã mới mà để trống mật khẩu
     * thì server sinh mật khẩu ngẫu nhiên và trả về trong issued.
     */
    public CsvImportResult importStudents(String csv, String admin) {
        if (csv == null || csv.isBlank()) throw new ApiException(ErrorCode.BAD_REQUEST, "File rỗng");
        List<ImportError> errors = new ArrayList<>();
        Map<String, String[]> rows = new LinkedHashMap<>();      // mã SV -> {tên, lớp, mật khẩu}
        int dupInFile = 0;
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
                String[] prev = rows.get(code);
                if (prev != null) {
                    if (prev[0].equals(name) && java.util.Objects.equals(prev[1], cls)
                            && java.util.Objects.equals(prev[2], pass.isEmpty() ? null : pass)) {
                        dupInFile++;           // dòng lặp y hệt: bỏ qua
                        continue;
                    }
                    throw new ApiException(ErrorCode.VALIDATION_FAILED, "Mã SV " + code
                            + " xuất hiện nhiều lần trong file với thông tin khác nhau");
                }
                rows.put(code, new String[]{name, cls, pass.isEmpty() ? null : pass});
            } catch (ApiException e) {
                errors.add(new ImportError(row.line(), e.getMessage()));
            }
        }
        int imported = 0, created = 0, updated = 0, unchanged = 0;
        List<Credential> issued = new ArrayList<>();
        if (!rows.isEmpty()) {
            // Thí sinh đã có với cùng họ tên, lớp và không đổi mật khẩu: không cần ghi lại
            for (StudentRow old : users.findStudents(rows.keySet())) {
                String[] v = rows.get(old.studentCode().toUpperCase());
                if (v != null && v[2] == null && v[0].equals(old.fullName()) && java.util.Objects.equals(v[1], old.className())) {
                    rows.remove(old.studentCode().toUpperCase());
                    unchanged++;
                }
            }
        }
        if (!rows.isEmpty()) {
            Set<String> existing = users.findStudentIds(rows.keySet()).keySet();
            List<String[]> list = new ArrayList<>();
            rows.forEach((code, v) -> list.add(new String[]{code, v[0], v[1], v[2], existing.contains(code) ? "1" : "0"}));
            Map<String, String> generated = new java.util.HashMap<>();
            for (String[] v : list) {
                if (v[3] != null || v[4].equals("1")) continue;
                String pass = PasswordHasher.generate();
                generated.put(v[0], pass);
                issued.add(new Credential(v[0], v[1], v[2], pass));
            }
            // Băm mật khẩu song song vì PBKDF2 cố tình chậm
            List<NewStudent> students = list.parallelStream()
                    .map(v -> newStudent(v[0], v[1], v[2], v[3], generated.get(v[0]))).toList();
            UpsertResult r = users.upsertStudents(students);
            created = r.created();
            updated = r.updated();
            imported = created + updated;
        }
        int duplicates = dupInFile + unchanged;
        List<String> parts = new ArrayList<>();
        parts.add(created + " thí sinh mới");
        if (updated > 0) parts.add(updated + " cập nhật thông tin");
        if (unchanged > 0) parts.add(unchanged + " đã có sẵn, không đổi");
        if (dupInFile > 0) parts.add(dupInFile + " dòng lặp trong file");
        logger.log(null, Actor.ADMIN, admin, "STUDENT_IMPORT", String.join(", ", parts) + ", " + errors.size() + " dòng lỗi", null);
        return new CsvImportResult(imported, errors, duplicates, String.join(", ", parts), issued);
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

        int skippedOther = 0;
        if (touchStudents && !studentIds.isEmpty()) {
            Map<Long, String> other = assignments.inOtherRoomOfSeries(exam.id(), exam.seriesId(), studentIds);
            if (!other.isEmpty()) {
                int before = studentIds.size();
                studentIds.removeIf(other::containsKey);
                skippedOther = before - studentIds.size();
            }
        }
        if (proctorIds != null) assignments.setProctors(exam.id(), proctorIds);
        if (touchStudents) assignments.assignStudents(exam.id(), studentIds, replace);
        logger.log(exam.id(), Actor.ADMIN, admin, "ROOM_ASSIGN", "giám thị="
                + (proctorIds == null ? "giữ nguyên" : proctorIds.size()) + ", thí sinh +" + studentIds.size()
                + (replace ? " (thay thế)" : "")
                + (skippedOther > 0 ? ", bỏ qua " + skippedOther + " đã ở phòng khác cùng kỳ thi" : ""), null);
        return current(exam.id());
    }

    /** inOtherRoom: "MÃSV (P102)" – đã thuộc phòng khác của cùng kỳ thi nên không thêm. */
    public record RosterImport(int added, int alreadyInRoom, List<String> notFound, List<String> inOtherRoom) { }

    private static final Pattern CODE_TOKEN = Pattern.compile("[A-Za-z0-9._-]{2,20}");
    private static final int MAX_ROSTER_TOKENS = 50_000;

    /**
     * Thêm thí sinh vào phòng từ văn bản của file danh sách (CSV/Word/PDF): mọi "từ" có chữ số và trùng một mã SV
     * trong CSDL được coi là thí sinh của phòng, nên file có cột tên, lớp, STT... vẫn đọc được.
     * notFound: các từ trông giống mã SV (≥ 5 ký tự, có chữ số) nhưng không có tài khoản.
     */
    public RosterImport assignFromText(long examId, String text, String admin) {
        ExamRow exam = exams.findById(examId)
                .orElseThrow(() -> new ApiException(ErrorCode.ROOM_NOT_FOUND, "Không có phòng thi id=" + examId));
        Set<String> candidates = new LinkedHashSet<>();
        var m = CODE_TOKEN.matcher(text);
        while (m.find() && candidates.size() < MAX_ROSTER_TOKENS) {
            String t = m.group().toUpperCase();
            if (t.chars().anyMatch(Character::isDigit) && STUDENT_CODE.matcher(t).matches()) candidates.add(t);
        }
        Map<String, Long> found = users.findStudentIds(candidates);
        if (found.isEmpty()) fail("Không tìm thấy mã sinh viên nào trong file khớp với tài khoản thí sinh đã có");
        Set<Long> before = new java.util.HashSet<>();
        for (StudentRow s : assignments.studentsOf(examId)) before.add(s.id());
        Map<Long, String> other = assignments.inOtherRoomOfSeries(examId, exam.seriesId(), found.values());
        List<Long> ids = new ArrayList<>();
        List<String> inOther = new ArrayList<>();
        found.forEach((code, id) -> {
            if (other.containsKey(id)) inOther.add(code + " (" + other.get(id) + ")");
            else ids.add(id);
        });
        int already = (int) ids.stream().filter(before::contains).count();
        if (!ids.isEmpty()) assignments.assignStudents(examId, ids, false);
        List<String> notFound = candidates.stream()
                .filter(c -> !found.containsKey(c) && c.length() >= 5).toList();
        logger.log(exam.id(), Actor.ADMIN, admin, "ROOM_ASSIGN", "nhập file: thí sinh +" + (ids.size() - already)
                + (inOther.isEmpty() ? "" : ", bỏ qua " + inOther.size() + " đã ở phòng khác cùng kỳ thi"), null);
        return new RosterImport(ids.size() - already, already, notFound, inOther);
    }

    public RoomAssignResult current(long examId) {
        exams.findById(examId).orElseThrow(() -> new ApiException(ErrorCode.ROOM_NOT_FOUND, "Không có phòng thi id=" + examId));
        List<ProctorDto> proctors = assignments.proctorsOf(examId).stream()
                .map(AccountService::toDto).toList();
        List<StudentDto> students = assignments.studentsOf(examId).stream().map(AccountService::toDto).toList();
        return new RoomAssignResult(examId, proctors, students);
    }

    // ------------------------------------------------------------ tiện ích

    /** password: quản trị tự đặt; issued: server sinh; cả hai null = giữ mật khẩu cũ. */
    private static NewStudent newStudent(String code, String name, String cls, String password, String issued) {
        if (password == null && issued == null) return new NewStudent(code, name, cls, null, null);
        String salt = PasswordHasher.newSalt();
        return new NewStudent(code, name, cls, password != null ? PasswordHasher.hash(password, salt)
                : PasswordHasher.hashGenerated(issued, salt), salt);
    }

    private static ProctorDto toDto(ProctorRow p) {
        return new ProctorDto(p.id(), p.username(), p.fullName(), p.locked());
    }

    private static StudentDto toDto(StudentRow s) {
        return new StudentDto(s.studentCode(), s.fullName(), s.className(), s.locked());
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
