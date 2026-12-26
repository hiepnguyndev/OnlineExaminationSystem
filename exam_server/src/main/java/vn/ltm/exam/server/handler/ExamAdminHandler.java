package vn.ltm.exam.server.handler;

import vn.ltm.exam.common.dto.Dtos.ExamCreateRequest;
import vn.ltm.exam.common.dto.Dtos.ExamDto;
import vn.ltm.exam.common.dto.Dtos.ExamExtendRequest;
import vn.ltm.exam.common.dto.Dtos.ExamIdRequest;
import vn.ltm.exam.common.dto.Dtos.ExamListResult;
import vn.ltm.exam.common.dto.Dtos.ExamUpdated;
import vn.ltm.exam.common.dto.Dtos.CameraWatchRequest;
import vn.ltm.exam.common.dto.Dtos.Regraded;
import vn.ltm.exam.common.dto.Dtos.Results;
import vn.ltm.exam.common.dto.Dtos.StudentControlled;
import vn.ltm.exam.common.dto.Dtos.StudentExtendRequest;
import vn.ltm.exam.common.dto.Dtos.StudentSuspendRequest;
import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.common.protocol.Message;
import vn.ltm.exam.common.protocol.MessageType;
import vn.ltm.exam.server.ServerContext;
import vn.ltm.exam.server.dao.Rows.ExamRow;
import vn.ltm.exam.server.handler.MessageRouter.Access;
import vn.ltm.exam.server.log.EventLogger.Actor;
import vn.ltm.exam.server.net.ClientHandler;
import vn.ltm.exam.server.room.ExamRoom;
import vn.ltm.exam.server.service.ExamService;
import vn.ltm.exam.server.service.ReportService;
import vn.ltm.exam.server.session.Session;

import java.util.List;

/**
 * Phòng thi. EXAM_CREATE chỉ dành cho quản trị. EXAM_LIST, EXAM_OPEN/START/END/EXTEND, RESULTS_GET, MONITOR_SUBSCRIBE, STUDENT_EXTEND/SUSPEND...
 * dành cho quản trị (mọi phòng) và giám thị (chỉ phòng được phân công – xem RoomGuard).
 */
public class ExamAdminHandler {
    private final ServerContext ctx;
    private final ExamService examService;
    private final RoomGuard guard;
    private final ReportService reports;

    public ExamAdminHandler(ServerContext ctx, ExamService examService) {
        this.ctx = ctx;
        this.examService = examService;
        this.guard = new RoomGuard(ctx.assignments());
        this.reports = new ReportService(ctx.exams(), ctx.attempts());
    }

    public void register(MessageRouter router) {
        router.register(MessageType.EXAM_CREATE, Access.ADMIN, this::create);
        router.register(MessageType.EXAM_LIST, Access.STAFF, this::list);
        router.register(MessageType.EXAM_OPEN, Access.STAFF, this::open);
        router.register(MessageType.EXAM_START, Access.STAFF, this::start);
        router.register(MessageType.EXAM_END, Access.STAFF, this::end);
        router.register(MessageType.EXAM_EXTEND, Access.STAFF, this::extend);
        router.register(MessageType.RESULTS_GET, Access.STAFF, this::results);
        router.register(MessageType.MONITOR_SUBSCRIBE, Access.STAFF, this::monitor);
        router.register(MessageType.STUDENT_EXTEND, Access.STAFF, this::extendStudent);
        router.register(MessageType.STUDENT_SUSPEND, Access.STAFF, this::suspendStudent);
        router.register(MessageType.EXAM_REGRADE, Access.STAFF, this::regrade);
        router.register(MessageType.RESULTS_EXPORT, Access.STAFF, this::exportResults);
        router.register(MessageType.CAMERA_WATCH, Access.STAFF, this::watchCamera);
        // Thống kê có nội dung câu hỏi, mà giám thị không được xem ngân hàng câu hỏi
        router.register(MessageType.STATS_GET, Access.ADMIN, (client, msg) ->
                client.send(MessageType.STATS_RESULT, msg.getReqId(), reports.stats(exam(client, msg))));
    }

    private void extendStudent(ClientHandler client, Message msg) {
        StudentExtendRequest req = msg.dataAs(StudentExtendRequest.class);
        if (req.studentCode() == null || req.extraMinutes() == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "Cần studentCode và extraMinutes");
        }
        ExamRoom room = room(client, req.examId());
        room.extendStudent(Actor.of(client.session().role()), client.session().username(), req.studentCode(), req.extraMinutes());
        client.send(MessageType.STUDENT_CONTROLLED, msg.getReqId(),
                new StudentControlled(room.examId(), req.studentCode(), "EXTENDED"));
    }

    private void suspendStudent(ClientHandler client, Message msg) {
        StudentSuspendRequest req = msg.dataAs(StudentSuspendRequest.class);
        String reason = req.reason() == null ? "" : req.reason().trim();
        if (req.studentCode() == null) throw new ApiException(ErrorCode.BAD_REQUEST, "Thiếu studentCode");
        if (reason.isEmpty() || reason.length() > 300) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Hãy ghi lý do đình chỉ (tối đa 300 ký tự)");
        }
        ExamRoom room = room(client, req.examId());
        room.suspend(Actor.of(client.session().role()), client.session().username(), req.studentCode(), reason);
        client.send(MessageType.STUDENT_CONTROLLED, msg.getReqId(),
                new StudentControlled(room.examId(), req.studentCode(), "SUSPENDED"));
    }

    private void regrade(ClientHandler client, Message msg) {
        ExamRoom room = room(client, msg.dataAs(ExamIdRequest.class).examId());
        int n = room.regradeStuck(Actor.of(client.session().role()), client.session().username());
        client.send(MessageType.EXAM_REGRADED, msg.getReqId(), new Regraded(room.examId(), n));
    }

    private void exportResults(ClientHandler client, Message msg) {
        client.send(MessageType.RESULTS_FILE, msg.getReqId(), reports.excel(exam(client, msg)));
    }

    private void watchCamera(ClientHandler client, Message msg) {
        CameraWatchRequest req = msg.dataAs(CameraWatchRequest.class);
        ExamRoom room = room(client, req.examId());
        room.watchCamera(client, Boolean.TRUE.equals(req.on()), req.focus());
    }

    private void monitor(ClientHandler client, Message msg) {
        ExamRoom room = room(client, msg.dataAs(ExamIdRequest.class).examId());
        room.subscribe(client, msg.getReqId()); // phòng tự gửi MONITOR_SNAPSHOT rồi các MONITOR_UPDATE sau đó
    }

    private void create(ClientHandler client, Message msg) {
        Session s = client.session();
        long id = examService.create(msg.dataAs(ExamCreateRequest.class), s.userId(), s.username());
        ExamRow row = ctx.exams().findById(id).orElseThrow();
        client.send(MessageType.EXAM_UPDATED, msg.getReqId(), new ExamUpdated(id, row.status(),
                null, null, System.currentTimeMillis()));
    }

    private void list(ClientHandler client, Message msg) {
        Session s = client.session();
        List<ExamRow> rows = s.role() == Role.ADMIN ? ctx.exams().findAll() : ctx.exams().findForProctor(s.userId());
        List<ExamDto> items = rows.stream().map(ExamAdminHandler::toDto).toList();
        client.send(MessageType.EXAM_LIST_RESULT, msg.getReqId(), new ExamListResult(items));
    }

    private void open(ClientHandler client, Message msg) {
        ExamRoom room = room(client, msg.dataAs(ExamIdRequest.class).examId());
        room.open(Actor.of(client.session().role()), client.session().username());
        reply(client, msg, room);
    }

    private void start(ClientHandler client, Message msg) {
        ExamRoom room = room(client, msg.dataAs(ExamIdRequest.class).examId());
        room.start(Actor.of(client.session().role()), client.session().username());
        reply(client, msg, room);
    }

    private void end(ClientHandler client, Message msg) {
        ExamRoom room = room(client, msg.dataAs(ExamIdRequest.class).examId());
        room.endEarly(Actor.of(client.session().role()), client.session().username());
        reply(client, msg, room);
    }

    private void extend(ClientHandler client, Message msg) {
        ExamExtendRequest req = msg.dataAs(ExamExtendRequest.class);
        if (req.extraMinutes() == null) throw new ApiException(ErrorCode.BAD_REQUEST, "Thiếu extraMinutes");
        ExamRoom room = room(client, req.examId());
        room.extend(Actor.of(client.session().role()), client.session().username(), req.extraMinutes());
        reply(client, msg, room);
    }

    private void results(ClientHandler client, Message msg) {
        ExamRow exam = exam(client, msg);
        client.send(MessageType.RESULTS, msg.getReqId(),
                new Results(exam.id(), exam.name(), ctx.attempts().results(exam.id())));
    }

    /** Dòng CSDL của phòng, sau khi kiểm tra quyền. */
    private ExamRow exam(ClientHandler client, Message msg) {
        Long examId = msg.dataAs(ExamIdRequest.class).examId();
        if (examId == null) throw new ApiException(ErrorCode.BAD_REQUEST, "Thiếu examId");
        guard.requireStaffAccess(client.session(), examId);
        return ctx.exams().findById(examId)
                .orElseThrow(() -> new ApiException(ErrorCode.ROOM_NOT_FOUND, "Không có phòng thi id=" + examId));
    }

    /** Nạp phòng thi sau khi kiểm tra người gọi có quyền với phòng này. */
    private ExamRoom room(ClientHandler client, Long examId) {
        if (examId == null) throw new ApiException(ErrorCode.BAD_REQUEST, "Thiếu examId");
        guard.requireStaffAccess(client.session(), examId);
        return ctx.rooms().getOrLoad(examId)
                .orElseThrow(() -> new ApiException(ErrorCode.ROOM_NOT_FOUND, "Không có phòng thi id=" + examId));
    }

    private static void reply(ClientHandler client, Message msg, ExamRoom room) {
        client.send(MessageType.EXAM_UPDATED, msg.getReqId(), new ExamUpdated(room.examId(), room.status(),
                room.startedAt(), room.endsAt(), System.currentTimeMillis()));
    }

    private static ExamDto toDto(ExamRow r) {
        return new ExamDto(r.id(), r.name(), r.roomCode(), r.status(), r.durationMinutes(),
                r.questionCount(), r.startedAt(), r.endsAt(), r.seriesId(), r.seriesName(), r.requireCamera());
    }
}
