package vn.ltm.exam.server.handler;

import vn.ltm.exam.common.dto.Dtos.ExamCreateRequest;
import vn.ltm.exam.common.dto.Dtos.ExamDto;
import vn.ltm.exam.common.dto.Dtos.ExamExtendRequest;
import vn.ltm.exam.common.dto.Dtos.ExamIdRequest;
import vn.ltm.exam.common.dto.Dtos.ExamListResult;
import vn.ltm.exam.common.dto.Dtos.ExamUpdated;
import vn.ltm.exam.common.dto.Dtos.Results;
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
import vn.ltm.exam.server.session.Session;

import java.util.List;

/**
 * Phòng thi. EXAM_CREATE chỉ dành cho quản trị. EXAM_LIST, EXAM_OPEN/START/END/EXTEND, RESULTS_GET, MONITOR_SUBSCRIBE
 * dành cho quản trị (mọi phòng) và giám thị (chỉ phòng được phân công – xem RoomGuard).
 */
public class ExamAdminHandler {
    private final ServerContext ctx;
    private final ExamService examService;
    private final RoomGuard guard;

    public ExamAdminHandler(ServerContext ctx, ExamService examService) {
        this.ctx = ctx;
        this.examService = examService;
        this.guard = new RoomGuard(ctx.assignments());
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
        Long examId = msg.dataAs(ExamIdRequest.class).examId();
        if (examId == null) throw new ApiException(ErrorCode.BAD_REQUEST, "Thiếu examId");
        guard.requireStaffAccess(client.session(), examId);
        ExamRow exam = ctx.exams().findById(examId)
                .orElseThrow(() -> new ApiException(ErrorCode.ROOM_NOT_FOUND, "Không có phòng thi id=" + examId));
        client.send(MessageType.RESULTS, msg.getReqId(),
                new Results(examId, exam.name(), ctx.attempts().results(examId)));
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
                r.questionCount(), r.startedAt(), r.endsAt(), r.seriesId(), r.seriesName());
    }
}
