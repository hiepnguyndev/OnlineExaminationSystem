package vn.ltm.exam.server.handler;

import vn.ltm.exam.common.dto.Dtos.AnswerAck;
import vn.ltm.exam.common.dto.Dtos.AnswerRequest;
import vn.ltm.exam.common.dto.Dtos.CameraAlert;
import vn.ltm.exam.common.dto.Dtos.CameraFrame;
import vn.ltm.exam.common.dto.Dtos.CameraStatus;
import vn.ltm.exam.common.dto.Dtos.FlagRequest;
import vn.ltm.exam.common.dto.Dtos.FullscreenEvent;
import vn.ltm.exam.common.dto.Dtos.FocusEvent;
import vn.ltm.exam.common.dto.Dtos.JoinRoomRequest;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.common.protocol.Message;
import vn.ltm.exam.common.protocol.MessageType;
import vn.ltm.exam.server.ServerContext;
import vn.ltm.exam.server.handler.MessageRouter.Access;
import vn.ltm.exam.server.log.EventLogger.Actor;
import vn.ltm.exam.server.net.ClientHandler;
import vn.ltm.exam.server.room.ExamRoom;
import vn.ltm.exam.server.session.Session;

/** JOIN_ROOM, ANSWER, FLAG, SUBMIT, FOCUS_EVENT, FULLSCREEN_EVENT, CAMERA_* (thí sinh) */
public class StudentExamHandler {
    private final ServerContext ctx;

    public StudentExamHandler(ServerContext ctx) {
        this.ctx = ctx;
    }

    public void register(MessageRouter router) {
        router.register(MessageType.JOIN_ROOM, Access.STUDENT, this::joinRoom);
        router.register(MessageType.ANSWER, Access.STUDENT, this::answer);
        router.register(MessageType.SUBMIT, Access.STUDENT, this::submit);
        router.register(MessageType.FLAG, Access.STUDENT, this::flag);
        router.register(MessageType.FOCUS_EVENT, Access.STUDENT, this::focus);
        router.register(MessageType.FULLSCREEN_EVENT, Access.STUDENT, (client, msg) -> {
            Boolean active = msg.dataAs(FullscreenEvent.class).active();
            if (active == null) throw new ApiException(ErrorCode.BAD_REQUEST, "Thiếu active");
            Session s = client.session();
            currentRoom(s).fullscreen(s.username(), active, client.remoteIp());
        });
        router.register(MessageType.CAMERA_STATUS, Access.STUDENT, (client, msg) -> {
            Session s = client.session();
            currentRoom(s).cameraStatus(s.username(), Boolean.TRUE.equals(msg.dataAs(CameraStatus.class).on()), client.remoteIp());
        });
        router.register(MessageType.CAMERA_FRAME, Access.STUDENT, (client, msg) -> {
            Session s = client.session();
            currentRoom(s).cameraFrame(s.username(), msg.dataAs(CameraFrame.class).image());
        });
        router.register(MessageType.CAMERA_ALERT, Access.STUDENT, (client, msg) -> {
            Session s = client.session();
            currentRoom(s).cameraAlert(s.username(), msg.dataAs(CameraAlert.class).kind(), client.remoteIp());
        });
        router.register(MessageType.REVIEW_GET, Access.STUDENT, this::review);
    }

    private void flag(ClientHandler client, Message msg) {
        FlagRequest req = msg.dataAs(FlagRequest.class);
        if (req.questionId() == null || req.flagged() == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "Cần questionId và flagged");
        }
        Session s = client.session();
        client.send(MessageType.FLAG_ACK, msg.getReqId(),
                currentRoom(s).flag(s.username(), req.questionId(), req.flagged()));
    }

    /** Không phản hồi (theo protocol.md) – chỉ ghi log và báo giám thị. */
    private void focus(ClientHandler client, Message msg) {
        FocusEvent ev = msg.dataAs(FocusEvent.class);
        if (ev.focused() == null) throw new ApiException(ErrorCode.BAD_REQUEST, "Thiếu focused");
        Session s = client.session();
        currentRoom(s).focus(s.username(), ev.focused(), client.remoteIp());
    }

    /** Kết quả chi tiết (đúng/sai/bỏ trống) – chỉ sau khi đã nộp bài. */
    private void review(ClientHandler client, Message msg) {
        Session s = client.session();
        client.send(MessageType.REVIEW_RESULT, msg.getReqId(), currentRoom(s).review(s.username()));
    }

    private void submit(ClientHandler client, Message msg) {
        Session s = client.session();
        client.send(MessageType.SUBMIT_OK, msg.getReqId(), currentRoom(s).submit(s.username()));
    }

    private ExamRoom currentRoom(Session s) {
        ExamRoom room = s.examId() == null ? null : ctx.rooms().getIfLoaded(s.examId());
        if (room == null) throw new ApiException(ErrorCode.INVALID_STATE, "Bạn chưa vào phòng thi");
        return room;
    }

    private void joinRoom(ClientHandler client, Message msg) {
        JoinRoomRequest req = msg.dataAs(JoinRoomRequest.class);
        Session s = client.session();
        String code = req.roomCode() == null ? "" : req.roomCode().trim().toUpperCase();
        if (code.isEmpty()) {
            // Không gửi mã phòng (trang web): tự vào phòng thí sinh được phân công đang mở/đang thi
            // không còn phòng nào phải thi thì về phòng vừa nộp bài để xem lại kết quả
            code = ctx.assignments().activeRoomCodeOf(s.userId())
                    .or(() -> ctx.assignments().lastSubmittedRoomCodeOf(s.userId()))
                    .orElseThrow(() -> new ApiException(ErrorCode.ROOM_NOT_FOUND,
                            "Chưa có phòng thi nào của bạn được mở. Vui lòng chờ giám thị mở phòng."));
        }
        String roomCode = code;
        ExamRoom room = ctx.rooms().findByRoomCode(roomCode)
                .orElseThrow(() -> new ApiException(ErrorCode.ROOM_NOT_FOUND, "Không tìm thấy phòng " + roomCode));
        ExamRoom old = s.examId() == null || s.examId() == room.examId() ? null : ctx.rooms().getIfLoaded(s.examId());
        if (old != null && !old.isDone(s.username())) {
            throw new ApiException(ErrorCode.INVALID_STATE, "Bạn đang ở một phòng thi khác");
        }
        // Thí sinh chỉ vào được phòng thi đã được phân vào
        if (!ctx.assignments().isStudentAssigned(room.examId(), s.userId())) {
            ctx.logger().log(room.examId(), Actor.STUDENT, s.username(), "JOIN_DENIED",
                    "Không thuộc danh sách phòng " + roomCode, client.remoteIp());
            throw new ApiException(ErrorCode.NOT_ASSIGNED, "Bạn không được phân vào phòng thi này");
        }
        room.join(s, client, msg.getReqId()); // room tự gửi JOIN_OK (+ EXAM_STARTED nếu đang thi)
    }

    private void answer(ClientHandler client, Message msg) {
        AnswerRequest req = msg.dataAs(AnswerRequest.class);
        if (req.questionId() == null) throw new ApiException(ErrorCode.BAD_REQUEST, "Thiếu questionId");
        Session s = client.session();
        AnswerAck ack = currentRoom(s).answer(s.username(), req.questionId(), req.optionId());
        client.send(MessageType.ANSWER_ACK, msg.getReqId(), ack);
    }
}
