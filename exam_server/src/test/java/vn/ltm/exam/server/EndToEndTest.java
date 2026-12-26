package vn.ltm.exam.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import vn.ltm.exam.server.dao.UserDao;
import vn.ltm.exam.server.db.DataSeeder;
import vn.ltm.exam.server.db.Database;
import vn.ltm.exam.server.security.PasswordHasher;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Chạy cả server (web + CSDL) và nói chuyện qua WebSocket như trình duyệt thật. */
class EndToEndTest {
    private static final String ADMIN_PASS = "mat-khau-admin-dai";
    private String url;
    private Database db;
    private ServerMain.Running server;
    private int port;
    private final List<TestClient> clients = new ArrayList<>();
    private TestClient admin;

    @BeforeEach
    void start() throws Exception {
        url = TestDb.newUrl();
        launch(true);
        admin = client("admin");
        admin.login("ADMIN", "admin", ADMIN_PASS);
    }

    @AfterEach
    void stop() throws Exception {
        clients.forEach(TestClient::close);
        server.close();
        TestDb.drop(url);
    }

    private void launch(boolean first) throws Exception {
        db = TestDb.open(url, first);
        Map<String, String> env = new HashMap<>(Map.of("ALLOW_PLAINTEXT", "true", "ADMIN_PASSWORD", ADMIN_PASS, "DB_URL", url));
        List<ServerSocket> held = new ArrayList<>();         // giữ cả 4 cổng cùng lúc để chắc chắn không trùng nhau
        for (String k : List.of("ADMIN_PORT", "PROCTOR_PORT", "STUDENT_PORT", "WEB_PORT")) {
            held.add(new ServerSocket(0));
            env.put(k, String.valueOf(held.get(held.size() - 1).getLocalPort()));
        }
        for (ServerSocket s : held) s.close();
        ServerConfig config = ServerConfig.fromSources(new String[0], env);
        new DataSeeder(db, ADMIN_PASS, false).seedIfEmpty();
        server = ServerMain.launch(config, db);
        port = config.webPort();
    }

    private void restart() throws Exception {
        clients.forEach(TestClient::close);
        server.close();
        launch(false);
        admin = client("admin");
        admin.login("ADMIN", "admin", ADMIN_PASS);
    }

    private TestClient client(String role) throws Exception {
        TestClient c = new TestClient(port, role);
        clients.add(c);
        return c;
    }

    // ------------------------------------------------------------------ dựng dữ liệu

    /** Tạo thí sinh, trả về mật khẩu server sinh. */
    private String student(String code) {
        return admin.ask("STUDENT_CREATE", Map.of("studentCode", code, "fullName", "Thí sinh " + code, "className", "K1"), "ACCOUNT_SAVED")
                .get("issuedPassword").getAsString();
    }

    private void questions(int n) {
        for (int i = 0; i < n; i++) {
            admin.ask("QUESTION_CREATE", Map.of("content", "Câu số " + i + "?", "topic", "LTM",
                    "options", List.of("đúng " + i, "sai a", "sai b", "sai c"), "correctIndex", 0, "level", 1 + i % 3), "QUESTION_SAVED");
        }
    }

    private long exam(String room, int count, List<String> students, Map<String, Object> extra) {
        long series = admin.ask("SERIES_CREATE", Map.of("name", "Kỳ " + room), "SERIES_SAVED").get("seriesId").getAsLong();
        Map<String, Object> req = new HashMap<>(Map.of("name", "Phòng " + room, "roomCode", room, "durationMinutes", 10,
                "questionCount", count, "shuffleQuestions", true, "shuffleOptions", true, "allowLateJoin", true, "seriesId", series));
        req.putAll(extra);
        long id = admin.ask("EXAM_CREATE", req, "EXAM_UPDATED").get("examId").getAsLong();
        admin.ask("ROOM_ASSIGN_SET", Map.of("examId", id, "studentCodes", students), "ROOM_ASSIGN_RESULT");
        admin.ask("EXAM_OPEN", Map.of("examId", id), "EXAM_UPDATED");
        return id;
    }

    private TestClient join(String code, String pass) throws Exception {
        TestClient c = client("student");
        c.login("STUDENT", code, pass);
        c.ask("JOIN_ROOM", Map.of("roomCode", ""), "JOIN_OK");
        return c;
    }

    /** Trả lời đúng mọi câu, trừ câu đầu nếu firstWrong. */
    private static void answerAll(TestClient c, JsonObject paper, boolean firstWrong) {
        boolean first = true;
        for (JsonElement q : paper.getAsJsonArray("questions")) {
            JsonArray opts = q.getAsJsonObject().getAsJsonArray("options");
            for (JsonElement o : opts) {
                boolean right = o.getAsJsonObject().get("content").getAsString().startsWith("đúng");
                if (right == (firstWrong && first)) continue;
                c.ask("ANSWER", Map.of("questionId", q.getAsJsonObject().get("questionId").getAsLong(),
                        "optionId", o.getAsJsonObject().get("optionId").getAsLong()), "ANSWER_ACK");
                break;
            }
            first = false;
        }
    }

    private long count(String sql) throws Exception {
        try (Connection c = db.getConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private void execute(String sql) throws Exception {
        try (Connection c = db.getConnection(); Statement st = c.createStatement()) { st.execute(sql); }
    }

    private static Set<Long> questionIds(JsonObject paper) {
        Set<Long> ids = new HashSet<>();
        paper.getAsJsonArray("questions").forEach(q -> ids.add(q.getAsJsonObject().get("questionId").getAsLong()));
        return ids;
    }

    // ------------------------------------------------------------------ tài khoản và phân quyền

    @Test
    void bruteForceIsBlockedAcrossConnections() throws Exception {
        String pass = student("SV1");
        Map<String, String> wrong = Map.of("role", "STUDENT", "username", "SV1", "password", "sai-roi");
        for (int i = 0; i < 5; i++) {
            try (TestClient c = client("student")) { assertEquals("INVALID_CREDENTIALS", c.error("LOGIN", wrong)); }
        }
        TestClient c = client("student");
        assertEquals("TOO_MANY_ATTEMPTS", c.error("LOGIN", Map.of("role", "STUDENT", "username", "SV1", "password", pass)),
                "đúng mật khẩu cũng phải chờ, nếu không kẻ dò biết ngay là đã trúng");
        // Cấp lại mật khẩu thì vào được ngay, mật khẩu cũ hết hiệu lực
        String fresh = admin.ask("PASSWORD_RESET", Map.of("kind", "STUDENT", "usernames", List.of("SV1")), "PASSWORDS_ISSUED")
                .getAsJsonArray("items").get(0).getAsJsonObject().get("password").getAsString();
        assertNotEquals(pass, fresh);
        c.login("STUDENT", "SV1", fresh);
    }

    @Test
    void lockKicksAndBlocksLoginAndResume() throws Exception {
        String pass = student("SV1");
        TestClient c = client("student");
        String token = c.login("STUDENT", "SV1", pass).get("resumeToken").getAsString();
        admin.ask("ACCOUNT_LOCK", Map.of("kind", "STUDENT", "usernames", List.of("SV1"), "locked", true), "ACCOUNTS_LOCKED");
        assertEquals("ACCOUNT_LOCKED", c.await("KICKED").get("reason").getAsString());
        TestClient again = client("student");
        assertEquals("ACCOUNT_LOCKED", again.error("LOGIN", Map.of("role", "STUDENT", "username", "SV1", "password", pass)));
        assertEquals("ERROR", again.ask("RESUME", Map.of("role", "STUDENT", "token", token)).get("type").getAsString());
        admin.ask("ACCOUNT_LOCK", Map.of("kind", "STUDENT", "usernames", List.of("SV1"), "locked", false), "ACCOUNTS_LOCKED");
        again.login("STUDENT", "SV1", pass);
    }

    @Test
    void passwordChangeRevokesOldTokenAndChecksRules() throws Exception {
        String pass = student("SV1");
        TestClient c = client("student");
        String oldToken = c.login("STUDENT", "SV1", pass).get("resumeToken").getAsString();
        assertEquals("VALIDATION_FAILED", c.error("PASSWORD_CHANGE", Map.of("oldPassword", pass, "newPassword", "ngan")));
        assertEquals("INVALID_CREDENTIALS", c.error("PASSWORD_CHANGE", Map.of("oldPassword", "sai", "newPassword", "mat-khau-moi")));
        String token = c.ask("PASSWORD_CHANGE", Map.of("oldPassword", pass, "newPassword", "mat-khau-moi"), "PASSWORD_CHANGED")
                .get("resumeToken").getAsString();
        c.close();
        TestClient d = client("student");
        assertEquals("ERROR", d.ask("RESUME", Map.of("role", "STUDENT", "token", oldToken)).get("type").getAsString());
        d.ask("RESUME", Map.of("role", "STUDENT", "token", token));       // LOGIN_OK hoặc phiên cũ chưa đóng kịp
        assertEquals(0, count("SELECT COUNT(*) FROM students WHERE password_hash NOT LIKE 'pbkdf2$%'"));
    }

    @Test
    void studentsCannotUseStaffCommandsAndProctorsOnlySeeTheirRooms() throws Exception {
        String pass = student("SV1");
        questions(3);
        long id = exam("P1", 3, List.of("SV1"), Map.of());
        TestClient s = client("student");
        s.login("STUDENT", "SV1", pass);
        for (String type : List.of("EXAM_START", "EXAM_END", "RESULTS_EXPORT", "STATS_GET", "STUDENT_EXTEND", "STUDENT_SUSPEND",
                "CAMERA_WATCH", "PASSWORD_RESET", "ACCOUNT_LOCK", "EXAM_REGRADE", "QUESTION_LIST")) {
            assertEquals("FORBIDDEN", s.error(type, Map.of("examId", id)), type);
        }
        String pp = admin.ask("PROCTOR_CREATE", Map.of("username", "gt1", "fullName", "Giám thị"), "ACCOUNT_SAVED").get("issuedPassword").getAsString();
        TestClient p = client("proctor");
        p.login("PROCTOR", "gt1", pp);
        for (String type : List.of("EXAM_START", "RESULTS_EXPORT", "EXAM_REGRADE", "CAMERA_WATCH")) {
            assertEquals("ERROR", p.ask(type, Map.of("examId", id, "on", true)).get("type").getAsString(), type + " phòng không được phân công");
        }
        assertEquals("FORBIDDEN", p.error("STATS_GET", Map.of("examId", id)), "thống kê có nội dung câu hỏi");
    }

    // ------------------------------------------------------------------ một ca thi đầy đủ

    @Test
    void fullExamWithViolationsExtensionSuspensionAndReports() throws Exception {
        String p1 = student("SV1"), p2 = student("SV2"), p3 = student("SV3");
        questions(12);
        long id = exam("P1", 4, List.of("SV1", "SV2", "SV3"), Map.of("requireCamera", true));
        TestClient a = join("SV1", p1), b = join("SV2", p2), c = join("SV3", p3);
        assertFalse(a.has("EXAM_STARTED"), "chưa bắt đầu thì không được lộ đề");
        admin.ask("MONITOR_SUBSCRIBE", Map.of("examId", id), "MONITOR_SNAPSHOT");
        admin.ask("EXAM_START", Map.of("examId", id), "EXAM_UPDATED");
        JsonObject pa = a.await("EXAM_STARTED"), pb = b.await("EXAM_STARTED"), pc = c.await("EXAM_STARTED");
        assertFalse(pa.toString().contains("correct"), "đề gửi cho thí sinh không được chứa đáp án");
        assertEquals(questionIds(pa), questionIds(pb));

        // Thoát toàn màn hình kéo theo mất tiêu điểm: chỉ tính MỘT lần vi phạm
        a.send("FULLSCREEN_EVENT", Map.of("active", false));
        a.send("FOCUS_EVENT", Map.of("focused", false));
        assertEquals("FULLSCREEN_EXIT", admin.await("VIOLATION").get("kind").getAsString());
        a.send("FOCUS_EVENT", Map.of("focused", true));
        a.send("FULLSCREEN_EVENT", Map.of("active", true));
        admin.await("VIOLATION", v -> v.get("kind").getAsString().equals("FOCUS_GAINED"));
        assertEquals(1, admin.await("MONITOR_UPDATE", u -> u.getAsJsonObject("student").get("studentCode").getAsString().equals("SV1")
                && u.getAsJsonObject("student").get("focusLost").getAsInt() > 0).getAsJsonObject("student").get("focusLost").getAsInt());

        // Camera: chỉ gửi ảnh khi có người xem
        a.send("CAMERA_STATUS", Map.of("on", true));
        admin.await("VIOLATION", v -> v.get("kind").getAsString().equals("CAMERA_ON"));
        assertFalse(a.has("CAMERA_RATE"));
        admin.send("CAMERA_WATCH", Map.of("examId", id, "on", true, "focus", "SV1"));
        assertEquals(1000, a.await("CAMERA_RATE").get("intervalMs").getAsInt());
        a.send("CAMERA_FRAME", Map.of("image", "/9j/AAAA"));
        assertEquals("/9j/AAAA", admin.await("CAMERA_SHOTS").getAsJsonArray("items").get(0).getAsJsonObject().get("image").getAsString());
        assertEquals("BAD_REQUEST", a.error("CAMERA_FRAME", Map.of("image", "\" onerror=alert(1)")));
        a.send("CAMERA_ALERT", Map.of("kind", "MULTI_FACE"));
        admin.await("VIOLATION", v -> v.get("kind").getAsString().equals("MULTI_FACE"));
        admin.send("CAMERA_WATCH", Map.of("examId", id, "on", false));
        assertEquals(0, a.await("CAMERA_RATE").get("intervalMs").getAsInt());

        // Cộng giờ riêng
        long before = pb.get("endsAt").getAsLong();
        admin.ask("STUDENT_EXTEND", Map.of("examId", id, "studentCode", "SV2", "extraMinutes", 7), "STUDENT_CONTROLLED");
        assertEquals(before + 7 * 60_000, b.await("TIME_SYNC", t -> "EXTENDED".equals(t.get("reason").getAsString())).get("endsAt").getAsLong());

        answerAll(a, pa, false);
        a.ask("SUBMIT", Map.of(), "SUBMIT_OK");
        // Phòng chưa kết thúc: không được biết câu nào đúng (bạn cùng phòng còn đang làm)
        JsonObject early = a.ask("REVIEW_GET", Map.of(), "REVIEW_RESULT");
        for (JsonElement i : early.getAsJsonArray("items")) {
            assertEquals("ANSWERED", i.getAsJsonObject().get("status").getAsString());
            assertFalse(i.getAsJsonObject().has("correctOptionId"));
        }
        answerAll(c, pc, true);
        assertEquals("VALIDATION_FAILED", admin.error("STUDENT_SUSPEND", Map.of("examId", id, "studentCode", "SV3", "reason", " ")));
        admin.ask("STUDENT_SUSPEND", Map.of("examId", id, "studentCode", "SV3", "reason", "Dùng điện thoại"), "STUDENT_CONTROLLED");
        assertEquals("Dùng điện thoại", c.await("SUSPENDED").get("reason").getAsString());
        assertEquals(7.5, c.await("SUBMIT_OK").get("score").getAsDouble());
        long q = questionIds(pc).iterator().next();
        assertEquals("ERROR", c.ask("ANSWER", Map.of("questionId", q)).get("type").getAsString(), "bị đình chỉ thì không sửa bài được");

        admin.ask("EXAM_END", Map.of("examId", id), "EXAM_UPDATED");
        assertTrue(b.await("SUBMIT_OK").get("auto").getAsBoolean());
        assertEquals("CORRECT", a.ask("REVIEW_GET", Map.of(), "REVIEW_RESULT").getAsJsonArray("items").get(0).getAsJsonObject().get("status").getAsString());

        JsonArray rows = admin.ask("RESULTS_GET", Map.of("examId", id), "RESULTS").getAsJsonArray("rows");
        assertEquals(3, rows.size());
        byte[] xlsx = Base64.getDecoder().decode(admin.ask("RESULTS_EXPORT", Map.of("examId", id), "RESULTS_FILE").get("base64").getAsString());
        assertEquals('P', xlsx[0]);
        JsonObject stats = admin.ask("STATS_GET", Map.of("examId", id), "STATS_RESULT");
        assertEquals(3, stats.get("submitted").getAsInt());
        assertEquals(10.0, stats.get("highest").getAsDouble());
        assertEquals(7.5, stats.get("median").getAsDouble());
        assertEquals(4, stats.getAsJsonArray("questions").size());

        // Đăng nhập lại sau khi thi: về đúng kết quả cũ
        a.close();
        TestClient a2 = client("student");
        loginRetry(a2, "SV1", p1);
        assertEquals("ALREADY_SUBMITTED", a2.error("JOIN_ROOM", Map.of("roomCode", "")));
        assertEquals(10.0, a2.ask("REVIEW_GET", Map.of(), "REVIEW_RESULT").get("score").getAsDouble());
    }

    private static void loginRetry(TestClient c, String code, String pass) throws Exception {
        for (int i = 0; ; i++) {
            JsonObject m = c.ask("LOGIN", Map.of("role", "STUDENT", "username", code, "password", pass));
            if (m.get("type").getAsString().equals("LOGIN_OK")) return;
            if (i == 40) throw new AssertionError(m);
            Thread.sleep(100);                      // server chưa kịp nhận ra kết nối cũ đã đóng
        }
    }

    @Test
    void uniquePapersKeepSizeAndLevelMix() throws Exception {
        List<String> codes = new ArrayList<>();
        Map<String, String> pass = new HashMap<>();
        for (int i = 1; i <= 6; i++) { codes.add("SV" + i); pass.put("SV" + i, student("SV" + i)); }
        questions(36);
        long id = exam("P1", 6, codes, Map.of("uniquePapers", true, "easyCount", 3, "mediumCount", 2, "hardCount", 1));
        List<TestClient> list = new ArrayList<>();
        for (String c : codes) list.add(join(c, pass.get(c)));
        admin.ask("EXAM_START", Map.of("examId", id), "EXAM_UPDATED");
        Set<Set<Long>> papers = new HashSet<>();
        for (TestClient c : list) {
            Set<Long> ids = questionIds(c.await("EXAM_STARTED"));
            assertEquals(6, ids.size());
            String in = ids.toString().replace('[', '(').replace(']', ')');
            assertEquals(3, count("SELECT COUNT(*) FROM questions WHERE difficulty = 1 AND id IN " + in));
            assertEquals(1, count("SELECT COUNT(*) FROM questions WHERE difficulty = 3 AND id IN " + in));
            papers.add(ids);
        }
        assertTrue(papers.size() >= 4, "các đề phải khác nhau: " + papers.size());
        admin.ask("EXAM_END", Map.of("examId", id), "EXAM_UPDATED");
        list.get(0).await("SUBMIT_OK");
    }

    // ------------------------------------------------------------------ sự cố

    @Test
    void unchangedAnswerIsNotWrittenAgain() throws Exception {
        String pass = student("SV1");
        questions(2);
        long id = exam("P1", 2, List.of("SV1"), Map.of());
        TestClient a = join("SV1", pass);
        admin.ask("EXAM_START", Map.of("examId", id), "EXAM_UPDATED");
        JsonObject q = a.await("EXAM_STARTED").getAsJsonArray("questions").get(0).getAsJsonObject();
        Map<String, Object> ans = Map.of("questionId", q.get("questionId").getAsLong(),
                "optionId", q.getAsJsonArray("options").get(0).getAsJsonObject().get("optionId").getAsLong());
        a.ask("ANSWER", ans, "ANSWER_ACK");
        execute("UPDATE answers SET updated_at = 1");
        a.ask("ANSWER", ans, "ANSWER_ACK");
        assertEquals(1, count("SELECT updated_at FROM answers"), "đáp án không đổi thì không ghi CSDL");
    }

    @Test
    void restartKeepsAnswersAndExpiredExamIsSubmitted() throws Exception {
        String pass = student("SV1");
        questions(4);
        long id = exam("P1", 4, List.of("SV1"), Map.of());
        TestClient a = join("SV1", pass);
        admin.ask("EXAM_START", Map.of("examId", id), "EXAM_UPDATED");
        JsonObject paper = a.await("EXAM_STARTED");
        answerAll(a, paper, false);

        restart();
        TestClient b = join("SV1", pass);
        JsonObject again = b.await("EXAM_STARTED");
        assertEquals(paper.get("questions"), again.get("questions"), "vào lại phải thấy đúng thứ tự cũ");
        assertEquals(4, again.getAsJsonObject("answers").size());

        // Server chết tới quá giờ thi rồi mới bật lại
        execute("UPDATE exams SET ends_at = " + (System.currentTimeMillis() - 1000));
        restart();
        for (int i = 0; count("SELECT COUNT(*) FROM attempts WHERE status = 'AUTO_SUBMITTED' AND score = 10") == 0; i++) {
            assertTrue(i < 50, "bài phải được tự nộp và chấm");
            Thread.sleep(100);
        }
        assertEquals(1, count("SELECT COUNT(*) FROM exams WHERE status = 'ENDED'"));
    }

    @Test
    void databaseFailureAtTheEndDoesNotLoseSubmissions() throws Exception {
        String pass = student("SV1");
        questions(4);
        long id = exam("P1", 4, List.of("SV1"), Map.of());
        TestClient a = join("SV1", pass);
        admin.ask("EXAM_START", Map.of("examId", id), "EXAM_UPDATED");
        answerAll(a, a.await("EXAM_STARTED"), false);
        execute(TestDb.REAL ? "EXEC sp_rename 'attempts', 'attempts_x'" : "ALTER TABLE attempts RENAME TO attempts_x");     // giả lập CSDL hỏng
        admin.send("EXAM_END", Map.of("examId", id));
        Thread.sleep(1500);
        assertEquals(1, count("SELECT COUNT(*) FROM exams WHERE status = 'RUNNING'"), "chưa lưu được bài thì chưa được ghi là đã kết thúc");
        execute(TestDb.REAL ? "EXEC sp_rename 'attempts_x', 'attempts'" : "ALTER TABLE attempts_x RENAME TO attempts");
        for (int i = 0; count("SELECT COUNT(*) FROM exams WHERE status = 'ENDED'") == 0; i++) {
            assertTrue(i < 100, "CSDL sống lại thì phải tự lưu");
            Thread.sleep(100);
        }
        assertEquals(1, count("SELECT COUNT(*) FROM attempts WHERE status = 'AUTO_SUBMITTED' AND score = 10"));
    }

    @Test
    void editingAQuestionUsedInAFinishedExamCreatesANewOne() throws Exception {
        String pass = student("SV1");
        questions(1);
        long id = exam("P1", 1, List.of("SV1"), Map.of());
        TestClient a = join("SV1", pass);
        admin.ask("EXAM_START", Map.of("examId", id), "EXAM_UPDATED");
        long q = questionIds(a.await("EXAM_STARTED")).iterator().next();
        admin.ask("EXAM_END", Map.of("examId", id), "EXAM_UPDATED");
        a.await("SUBMIT_OK");
        long newId = admin.ask("QUESTION_UPDATE", Map.of("questionId", q, "content", "Nội dung mới?", "topic", "LTM",
                "options", List.of("x", "y"), "correctIndex", 1, "level", 1), "QUESTION_SAVED").get("questionId").getAsLong();
        assertNotEquals(q, newId);
        assertTrue(a.ask("REVIEW_GET", Map.of(), "REVIEW_RESULT").toString().contains("Câu số 0?"), "bài cũ xem lại vẫn như lúc thi");
        assertEquals(1, admin.ask("QUESTION_LIST", Map.of("page", 1, "pageSize", 10), "QUESTION_LIST_RESULT").get("total").getAsInt());
    }

    @Test
    void unchangedFlagIsNotWrittenAgain() throws Exception {
        String pass = student("SV1");
        questions(1);
        long id = exam("P1", 1, List.of("SV1"), Map.of());
        TestClient a = join("SV1", pass);
        admin.ask("EXAM_START", Map.of("examId", id), "EXAM_UPDATED");
        long q = questionIds(a.await("EXAM_STARTED")).iterator().next();
        a.ask("FLAG", Map.of("questionId", q, "flagged", true), "FLAG_ACK");
        execute("UPDATE answers SET updated_at = 1");
        a.ask("FLAG", Map.of("questionId", q, "flagged", true), "FLAG_ACK");
        assertEquals(1, count("SELECT updated_at FROM answers"));
        a.ask("FLAG", Map.of("questionId", q, "flagged", false), "FLAG_ACK");
        assertEquals(0, count("SELECT flagged FROM answers"));
    }

    // ------------------------------------------------------------------ cấu hình và file mẫu

    @Test
    void oldDefaultAdminPasswordIsReplacedOrStopsTheServer() throws Exception {
        String salt = PasswordHasher.newSalt();
        UserDao users = new UserDao(db);
        long id = users.findAdmin("admin").orElseThrow().id();
        users.updatePassword("admins", id, PasswordHasher.hash("admin123", salt), salt);
        Map<String, String> env = new HashMap<>(Map.of("ALLOW_PLAINTEXT", "true", "DB_PASSWORD", "x"));
        assertFalse(ServerMain.checkSecurity(ServerConfig.fromSources(new String[0], env), users), "chưa đặt ADMIN_PASSWORD thì phải dừng");
        env.put("ADMIN_PASSWORD", "mat-khau-moi-du-dai");
        assertTrue(ServerMain.checkSecurity(ServerConfig.fromSources(new String[0], env), users));
        client("admin").error("LOGIN", Map.of("role", "ADMIN", "username", "admin", "password", "admin123"));
        admin.close();
        env.put("DB_PASSWORD", ServerConfig.DEFAULT_DB_PASSWORD);
        assertFalse(ServerMain.checkSecurity(ServerConfig.fromSources(new String[0], env), users), "mật khẩu CSDL mặc định thì phải dừng");
    }

    @Test
    void adminPasswordAlwaysFollowsAdminPasswordSetting() throws Exception {
        UserDao users = new UserDao(db);
        String salt = PasswordHasher.newSalt();
        long id = users.findAdmin("admin").orElseThrow().id();
        users.updatePassword("admins", id, PasswordHasher.hash("mat-khau-doi-tren-giao-dien", salt), salt);
        Map<String, String> env = new HashMap<>(Map.of("ALLOW_PLAINTEXT", "true", "DB_PASSWORD", "x",
                "ADMIN_PASSWORD", "mat-khau-trong-env-2026"));
        assertTrue(ServerMain.checkSecurity(ServerConfig.fromSources(new String[0], env), users));
        var a = users.findAdmin("admin").orElseThrow();
        assertTrue(PasswordHasher.verify("mat-khau-trong-env-2026", a.salt(), a.passwordHash()), "phải đặt lại theo ADMIN_PASSWORD");
        env.put("ADMIN_PASSWORD", "ngan123");
        assertFalse(ServerMain.checkSecurity(ServerConfig.fromSources(new String[0], env), users), "ADMIN_PASSWORD ngắn thì phải dừng");
        a = users.findAdmin("admin").orElseThrow();
        assertTrue(PasswordHasher.verify("mat-khau-trong-env-2026", a.salt(), a.passwordHash()), "không được đặt mật khẩu ngắn");
    }

    @Test
    void sampleFilesInTheRepositoryImportCleanly() throws Exception {
        JsonObject q = admin.ask("QUESTION_IMPORT_CSV", Map.of("csv", Files.readString(Path.of("../questions_sample.csv"))), "QUESTION_IMPORT_RESULT");
        assertEquals(5, q.get("imported").getAsInt(), q.toString());
        JsonObject s = admin.ask("STUDENT_IMPORT_CSV", Map.of("csv", Files.readString(Path.of("../students_sample.csv"))), "STUDENT_IMPORT_RESULT");
        assertEquals(3, s.getAsJsonArray("issued").size(), s.toString());
        String token = admin.ask("UPLOAD_TOKEN", Map.of(), "UPLOAD_TOKEN_RESULT").get("token").getAsString();
        HttpResponse<String> r = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/import?kind=questions&preview=true&name=questions_sample.txt"))
                .header("X-Upload-Token", token).POST(HttpRequest.BodyPublishers.ofFile(Path.of("../questions_sample.txt"))).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode(), r.body());
        // 3 câu trong file, trong đó câu "TCP hoạt động ở tầng nào?" có thể trùng với file CSV
        JsonObject p = com.google.gson.JsonParser.parseString(r.body()).getAsJsonObject();
        assertEquals(3, p.get("count").getAsInt() + p.get("duplicates").getAsInt(), r.body());
    }

    // ------------------------------------------------------------------ web

    @Test
    void webPagesHealthAndSecurityHeaders() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        for (String path : List.of("/", "/admin", "/camera.js", "/vendor/mediapipe/vision_bundle.mjs", "/health")) {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, r.statusCode(), path);
            assertTrue(r.headers().firstValue("Content-Security-Policy").orElse("").contains("frame-ancestors 'none'"), path);
            if (path.endsWith("js")) assertTrue(r.headers().firstValue("Content-Type").orElse("").contains("javascript"), path);
        }
        assertNotNull(server.web());
    }
}
