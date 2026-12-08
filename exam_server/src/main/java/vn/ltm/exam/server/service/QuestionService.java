package vn.ltm.exam.server.service;

import vn.ltm.exam.common.dto.Dtos.CsvImportResult;
import vn.ltm.exam.common.dto.Dtos.ImportError;
import vn.ltm.exam.common.dto.Dtos.QuestionAdminDto;
import vn.ltm.exam.common.dto.Dtos.QuestionSaveRequest;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.common.util.Csv;
import vn.ltm.exam.common.util.Levels;
import vn.ltm.exam.server.dao.QuestionDao;
import vn.ltm.exam.server.dao.QuestionDao.NewQuestion;
import vn.ltm.exam.server.handler.ApiException;
import vn.ltm.exam.server.log.EventLogger;
import vn.ltm.exam.server.log.EventLogger.Actor;

import java.util.ArrayList;
import java.util.List;

/**
 * Nghiệp vụ ngân hàng câu hỏi: kiểm tra dữ liệu, chặn sửa câu đang dùng trong kỳ thi, nhập CSV.
 *
 * Định dạng CSV (UTF-8, có hoặc không có dòng tiêu đề):
 *   content,topic,A,B,C,D,correct,level
 *   "Cổng mặc định của HTTP?",HTTP,21,25,80,443,C,Dễ
 * Cột level không bắt buộc (trống = Trung bình).
 * C, D có thể để trống (câu 2-3 phương án) nhưng phải liền nhau; correct là A-D.
 */
public class QuestionService {
    public static final int MIN_OPTIONS = 2;
    public static final int MAX_OPTIONS = 6;
    public static final int MAX_CONTENT = 2000;
    public static final int MAX_IMPORT_ROWS = 50_000;
    private static final int CSV_OPTION_COLUMNS = 4;

    private final QuestionDao dao;
    private final EventLogger logger;

    public QuestionService(QuestionDao dao, EventLogger logger) {
        this.dao = dao;
        this.logger = logger;
    }

    public long create(QuestionSaveRequest req, long adminId, String admin) {
        NewQuestion q = validate(req.content(), req.topic(), req.options(), req.correctIndex(),
                req.level());
        long id = dao.create(q, adminId);
        logger.log(null, Actor.ADMIN, admin, "QUESTION_CREATE", "id=" + id, null);
        return id;
    }

    public void update(QuestionSaveRequest req, String admin) {
        if (req.questionId() == null) throw new ApiException(ErrorCode.BAD_REQUEST, "Thiếu questionId");
        long id = req.questionId();
        QuestionAdminDto old = dao.findById(id)
                .orElseThrow(() -> new ApiException(ErrorCode.VALIDATION_FAILED, "Không có câu hỏi id=" + id));
        NewQuestion q = validate(req.content(), req.topic(), req.options(), req.correctIndex(),
                req.level() == null ? old.level() : req.level());
        if (dao.usedInExam(id, "OPEN", "RUNNING")) {
            throw new ApiException(ErrorCode.INVALID_STATE, "Câu hỏi đang thuộc kỳ thi đang mở/đang thi, không sửa được");
        }
        if (q.options().size() != old.options().size() && dao.usedInExam(id)) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED,
                    "Câu hỏi đã dùng trong kỳ thi nên không đổi được số phương án (chỉ sửa nội dung)");
        }
        dao.update(id, q);
        logger.log(null, Actor.ADMIN, admin, "QUESTION_UPDATE", "id=" + id, null);
    }

    public void delete(Long id, String admin) {
        if (id == null) throw new ApiException(ErrorCode.BAD_REQUEST, "Thiếu questionId");
        if (dao.usedInExam(id, "OPEN", "RUNNING")) {
            throw new ApiException(ErrorCode.INVALID_STATE, "Câu hỏi đang thuộc kỳ thi đang mở/đang thi, không xóa được");
        }
        if (!dao.softDelete(id)) throw new ApiException(ErrorCode.VALIDATION_FAILED, "Không có câu hỏi id=" + id);
        logger.log(null, Actor.ADMIN, admin, "QUESTION_DELETE", "id=" + id, null);
    }

    /** Nhập CSV: dòng hợp lệ được lưu (trong 1 transaction), dòng lỗi được báo lại kèm số dòng. */
    public CsvImportResult importCsv(String csv, long adminId, String admin) {
        if (csv == null || csv.isBlank()) throw new ApiException(ErrorCode.BAD_REQUEST, "File CSV rỗng");
        List<Csv.Row> rows = Csv.parse(csv);
        List<NewQuestion> valid = new ArrayList<>();
        List<ImportError> errors = new ArrayList<>();
        boolean first = true;
        for (Csv.Row row : rows) {
            if (row.isBlank()) continue;
            if (first) {
                first = false;
                String h = row.get(0).toLowerCase();
                if (h.equals("content") || h.equals("nội dung") || h.equals("noi dung")) continue; // dòng tiêu đề
            }
            if (valid.size() + errors.size() >= MAX_IMPORT_ROWS) {
                errors.add(new ImportError(row.line(), "Vượt quá " + MAX_IMPORT_ROWS + " dòng, phần còn lại bị bỏ qua"));
                break;
            }
            try {
                valid.add(parseRow(row));
            } catch (ApiException e) {
                errors.add(new ImportError(row.line(), e.getMessage()));
            }
        }
        int imported = valid.isEmpty() ? 0 : dao.insertAll(valid, adminId);
        logger.log(null, Actor.ADMIN, admin, "QUESTION_IMPORT", imported + " câu, " + errors.size() + " dòng lỗi", null);
        return new CsvImportResult(imported, errors);
    }

    private NewQuestion parseRow(Csv.Row row) {
        if (row.cells().size() < 2 + MIN_OPTIONS + 1) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Thiếu cột (cần: content,topic,A,B,C,D,correct)");
        }
        List<String> options = new ArrayList<>();
        boolean gap = false;
        for (int i = 0; i < CSV_OPTION_COLUMNS; i++) {
            String opt = row.get(2 + i);
            if (opt.isEmpty()) gap = true;
            else if (gap) throw new ApiException(ErrorCode.VALIDATION_FAILED, "Phương án bị trống xen giữa");
            else options.add(opt);
        }
        String correct = row.get(2 + CSV_OPTION_COLUMNS).toUpperCase();
        if (correct.length() != 1 || correct.charAt(0) < 'A' || correct.charAt(0) >= 'A' + options.size()) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED,
                    "Cột correct phải là chữ từ A đến " + (char) ('A' + Math.max(options.size(), 1) - 1));
        }
        Integer level = Levels.parse(row.cells().size() > 3 + CSV_OPTION_COLUMNS ? row.get(3 + CSV_OPTION_COLUMNS) : null);
        if (level == null) throw new ApiException(ErrorCode.VALIDATION_FAILED, "Cột level phải là Dễ, Trung bình, Khó (hoặc 1, 2, 3)");
        return validate(row.get(0), row.get(1), options, correct.charAt(0) - 'A', level);
    }

    private static NewQuestion validate(String content, String topic, List<String> options, Integer correctIndex,
                                        Integer level) {
        String c = content == null ? "" : content.trim();
        if (c.isEmpty()) fail("Nội dung câu hỏi không được trống");
        if (c.length() > MAX_CONTENT) fail("Nội dung câu hỏi tối đa " + MAX_CONTENT + " ký tự");
        String t = topic == null || topic.isBlank() ? null : topic.trim();
        if (t != null && t.length() > 100) fail("Chủ đề tối đa 100 ký tự");
        if (options == null) fail("Thiếu phương án");
        List<String> opts = new ArrayList<>();
        for (String o : options) {
            String v = o == null ? "" : o.trim();
            if (v.isEmpty()) fail("Phương án không được trống");
            opts.add(v);
        }
        if (opts.size() < MIN_OPTIONS || opts.size() > MAX_OPTIONS) {
            fail("Cần từ " + MIN_OPTIONS + " đến " + MAX_OPTIONS + " phương án");
        }
        if (opts.stream().distinct().count() != opts.size()) fail("Các phương án bị trùng nhau");
        if (correctIndex == null || correctIndex < 0 || correctIndex >= opts.size()) fail("Đáp án đúng không hợp lệ");
        int lv = level == null ? Levels.MEDIUM : level;
        if (lv < Levels.EASY || lv > Levels.HARD) fail("Mức độ không hợp lệ");
        return new NewQuestion(c, t, opts, correctIndex, lv);
    }

    private static void fail(String msg) {
        throw new ApiException(ErrorCode.VALIDATION_FAILED, msg);
    }
}
