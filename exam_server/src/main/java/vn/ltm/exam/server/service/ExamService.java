package vn.ltm.exam.server.service;

import vn.ltm.exam.common.dto.Dtos.ExamCreateRequest;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.common.util.Levels;
import vn.ltm.exam.server.dao.ExamDao;
import vn.ltm.exam.server.dao.SeriesDao;
import vn.ltm.exam.server.handler.ApiException;
import vn.ltm.exam.server.log.EventLogger;
import vn.ltm.exam.server.log.EventLogger.Actor;

import java.util.regex.Pattern;

/** Nghiệp vụ tạo kỳ thi: kiểm tra dữ liệu rồi ghi CSDL. */
public class ExamService {
    private static final Pattern ROOM_CODE = Pattern.compile("[A-Z0-9_-]{2,20}");

    private final ExamDao examDao;
    private final SeriesDao seriesDao;
    private final EventLogger logger;

    public ExamService(ExamDao examDao, SeriesDao seriesDao, EventLogger logger) {
        this.examDao = examDao;
        this.seriesDao = seriesDao;
        this.logger = logger;
    }

    /** @return id kỳ thi mới (trạng thái DRAFT) */
    public long create(ExamCreateRequest req, long adminId, String adminName) {
        String name = req.name() == null ? "" : req.name().trim();
        String room = req.roomCode() == null ? "" : req.roomCode().trim().toUpperCase();
        String topic = req.topic() == null || req.topic().isBlank() ? null : req.topic().trim();

        if (name.isEmpty() || name.length() > 200) fail("Tên phòng thi không được trống (tối đa 200 ký tự)");
        if (req.seriesId() == null) fail("Hãy chọn kỳ thi mà phòng này thuộc về");
        if (!seriesDao.exists(req.seriesId())) fail("Kỳ thi id=" + req.seriesId() + " không tồn tại");
        if (!ROOM_CODE.matcher(room).matches()) fail("Mã phòng gồm 2-20 ký tự chữ, số, '_' hoặc '-'");
        if (req.durationMinutes() == null || req.durationMinutes() < 1 || req.durationMinutes() > 600) {
            fail("Thời lượng phải từ 1 đến 600 phút");
        }
        int[] perLevel = perLevel(req);   // null = không phân mức
        Integer count = perLevel == null ? req.questionCount() : Integer.valueOf(perLevel[0] + perLevel[1] + perLevel[2]);
        if (count == null || count < 1) fail("Số câu phải lớn hơn 0");
        if (examDao.findByRoomCode(room).isPresent()) fail("Mã phòng " + room + " đã được dùng");
        String of = topic != null ? " thuộc chủ đề " + topic : "";
        if (perLevel == null) {
            int available = examDao.countAvailableQuestions(topic, null);
            if (available < count) fail("Ngân hàng chỉ có " + available + " câu" + of);
        } else {
            for (int level = Levels.EASY; level <= Levels.HARD; level++) {
                int need = perLevel[level - 1];
                int available = examDao.countAvailableQuestions(topic, level);
                if (available < need) {
                    fail("Mức " + Levels.label(level) + " cần " + need + " câu nhưng ngân hàng chỉ có " + available + " câu" + of);
                }
            }
        }

        long id = examDao.create(name, room, req.durationMinutes(), count,
                !Boolean.FALSE.equals(req.shuffleQuestions()),   // mặc định: bật
                !Boolean.FALSE.equals(req.shuffleOptions()),
                !Boolean.FALSE.equals(req.allowLateJoin()),
                topic, perLevel, req.seriesId(), adminId, System.currentTimeMillis(),
                Boolean.TRUE.equals(req.uniquePapers()), !Boolean.FALSE.equals(req.requireFullscreen()),
                Boolean.TRUE.equals(req.requireCamera()));
        logger.log(id, Actor.ADMIN, adminName, "ROOM_CREATE", "room=" + room + ", series=" + req.seriesId()
                + ", " + count + " câu" + (Boolean.TRUE.equals(req.uniquePapers()) ? ", mỗi thí sinh một đề" : "")
                + (perLevel == null ? "" : " (dễ/tb/khó " + perLevel[0] + "/" + perLevel[1] + "/" + perLevel[2] + ")"), null);
        return id;
    }

    private static int[] perLevel(ExamCreateRequest req) {
        Integer[] in = {req.easyCount(), req.mediumCount(), req.hardCount()};
        if (in[0] == null && in[1] == null && in[2] == null) return null;
        int[] out = new int[3];
        for (int i = 0; i < 3; i++) {
            out[i] = in[i] == null ? 0 : in[i];
            if (out[i] < 0 || out[i] > 500) fail("Số câu mỗi mức phải từ 0 đến 500");
        }
        return out;
    }

    private static void fail(String message) {
        throw new ApiException(ErrorCode.VALIDATION_FAILED, message);
    }
}
