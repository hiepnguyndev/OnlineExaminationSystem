package vn.ltm.exam.server.handler;

import vn.ltm.exam.common.dto.Dtos.AccountLockRequest;
import vn.ltm.exam.common.dto.Dtos.AccountSaved;
import vn.ltm.exam.common.dto.Dtos.CsvImportRequest;
import vn.ltm.exam.common.dto.Dtos.ExamIdRequest;
import vn.ltm.exam.common.dto.Dtos.PasswordResetRequest;
import vn.ltm.exam.common.dto.Dtos.ProctorCreateRequest;
import vn.ltm.exam.common.dto.Dtos.ProctorDeleteRequest;
import vn.ltm.exam.common.dto.Dtos.ProctorListResult;
import vn.ltm.exam.common.dto.Dtos.RoomAssignRequest;
import vn.ltm.exam.common.dto.Dtos.SeriesCreateRequest;
import vn.ltm.exam.common.dto.Dtos.SeriesListResult;
import vn.ltm.exam.common.dto.Dtos.SeriesSaved;
import vn.ltm.exam.common.dto.Dtos.StudentCreateRequest;
import vn.ltm.exam.common.dto.Dtos.StudentDeleteRequest;
import vn.ltm.exam.common.dto.Dtos.StudentListRequest;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.common.protocol.Message;
import vn.ltm.exam.common.protocol.MessageType;
import vn.ltm.exam.server.dao.SeriesDao;
import vn.ltm.exam.server.handler.MessageRouter.Access;
import vn.ltm.exam.server.log.EventLogger;
import vn.ltm.exam.server.log.EventLogger.Actor;
import vn.ltm.exam.server.net.ClientHandler;
import vn.ltm.exam.server.service.AccountService;
import vn.ltm.exam.server.session.Session;

/**
 * Chỉ dành cho QUẢN TRỊ (cổng 2203): kỳ thi, tài khoản giám thị / thí sinh, phân công phòng thi.
 */
public class AccountAdminHandler {
    private final AccountService accounts;
    private final SeriesDao series;
    private final EventLogger logger;

    public AccountAdminHandler(AccountService accounts, SeriesDao series, EventLogger logger) {
        this.accounts = accounts;
        this.series = series;
        this.logger = logger;
    }

    public void register(MessageRouter router) {
        router.register(MessageType.SERIES_CREATE, Access.ADMIN, this::seriesCreate);
        router.register(MessageType.SERIES_LIST, Access.ADMIN, this::seriesList);
        router.register(MessageType.PROCTOR_CREATE, Access.ADMIN, this::proctorCreate);
        router.register(MessageType.PROCTOR_LIST, Access.ADMIN, this::proctorList);
        router.register(MessageType.STUDENT_CREATE, Access.ADMIN, this::studentCreate);
        router.register(MessageType.STUDENT_LIST, Access.ADMIN, this::studentList);
        router.register(MessageType.STUDENT_IMPORT_CSV, Access.ADMIN, this::studentImport);
        router.register(MessageType.PROCTOR_DELETE, Access.ADMIN, (client, msg) ->
                client.send(MessageType.ACCOUNT_DELETED, msg.getReqId(), accounts.deleteProctors(
                        msg.dataAs(ProctorDeleteRequest.class).proctorIds(), client.session().username())));
        router.register(MessageType.STUDENT_DELETE, Access.ADMIN, (client, msg) ->
                client.send(MessageType.ACCOUNT_DELETED, msg.getReqId(), accounts.deleteStudents(
                        msg.dataAs(StudentDeleteRequest.class).studentCodes(), client.session().username())));
        router.register(MessageType.PASSWORD_RESET, Access.ADMIN, (client, msg) -> {
            PasswordResetRequest req = msg.dataAs(PasswordResetRequest.class);
            client.send(MessageType.PASSWORDS_ISSUED, msg.getReqId(),
                    accounts.resetPasswords(req.kind(), req.usernames(), client.session().username()));
        });
        router.register(MessageType.ACCOUNT_LOCK, Access.ADMIN, (client, msg) -> {
            AccountLockRequest req = msg.dataAs(AccountLockRequest.class);
            if (req.locked() == null) throw new ApiException(ErrorCode.BAD_REQUEST, "Thiếu locked");
            client.send(MessageType.ACCOUNTS_LOCKED, msg.getReqId(),
                    accounts.setLocked(req.kind(), req.usernames(), req.locked(), client.session().username()));
        });
        router.register(MessageType.ROOM_ASSIGN_SET, Access.ADMIN, this::assignSet);
        router.register(MessageType.ROOM_ASSIGN_GET, Access.ADMIN, this::assignGet);
    }

    private void seriesCreate(ClientHandler client, Message msg) {
        String name = msg.dataAs(SeriesCreateRequest.class).name();
        name = name == null ? "" : name.trim();
        if (name.isEmpty() || name.length() > 200) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Tên kỳ thi không được trống (tối đa 200 ký tự)");
        }
        Session s = client.session();
        long id = series.create(name, s.userId(), System.currentTimeMillis());
        logger.log(null, Actor.ADMIN, s.username(), "SERIES_CREATE", name, client.remoteIp());
        client.send(MessageType.SERIES_SAVED, msg.getReqId(), new SeriesSaved(id, name));
    }

    private void seriesList(ClientHandler client, Message msg) {
        client.send(MessageType.SERIES_LIST_RESULT, msg.getReqId(), new SeriesListResult(series.list()));
    }

    private void proctorCreate(ClientHandler client, Message msg) {
        ProctorCreateRequest req = msg.dataAs(ProctorCreateRequest.class);
        String issued = accounts.createProctor(req, client.session().username());
        client.send(MessageType.ACCOUNT_SAVED, msg.getReqId(),
                new AccountSaved("PROCTOR", req.username().trim(), "CREATED", issued));
    }

    private void proctorList(ClientHandler client, Message msg) {
        client.send(MessageType.PROCTOR_LIST_RESULT, msg.getReqId(), new ProctorListResult(accounts.listProctors()));
    }

    private void studentCreate(ClientHandler client, Message msg) {
        StudentCreateRequest req = msg.dataAs(StudentCreateRequest.class);
        AccountService.StudentSaved r = accounts.createStudent(req, client.session().username());
        client.send(MessageType.ACCOUNT_SAVED, msg.getReqId(),
                new AccountSaved("STUDENT", req.studentCode().trim().toUpperCase(), r.action(), r.issued()));
    }

    private void studentList(ClientHandler client, Message msg) {
        StudentListRequest req = msg.dataAs(StudentListRequest.class);
        client.send(MessageType.STUDENT_LIST_RESULT, msg.getReqId(), accounts.listStudents(req.keyword(), req.className()));
    }

    private void studentImport(ClientHandler client, Message msg) {
        client.send(MessageType.STUDENT_IMPORT_RESULT, msg.getReqId(),
                accounts.importStudents(msg.dataAs(CsvImportRequest.class).csv(), client.session().username()));
    }

    private void assignSet(ClientHandler client, Message msg) {
        client.send(MessageType.ROOM_ASSIGN_RESULT, msg.getReqId(),
                accounts.assign(msg.dataAs(RoomAssignRequest.class), client.session().username()));
    }

    private void assignGet(ClientHandler client, Message msg) {
        Long examId = msg.dataAs(ExamIdRequest.class).examId();
        if (examId == null) throw new ApiException(ErrorCode.BAD_REQUEST, "Thiếu examId");
        client.send(MessageType.ROOM_ASSIGN_RESULT, msg.getReqId(), accounts.current(examId));
    }
}
