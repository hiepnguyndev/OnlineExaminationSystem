package vn.ltm.exam.server.handler;

import vn.ltm.exam.common.dto.Dtos.CsvImportRequest;
import vn.ltm.exam.common.dto.Dtos.QuestionIdRequest;
import vn.ltm.exam.common.dto.Dtos.QuestionListRequest;
import vn.ltm.exam.common.dto.Dtos.QuestionListResult;
import vn.ltm.exam.common.dto.Dtos.QuestionSaveRequest;
import vn.ltm.exam.common.dto.Dtos.QuestionSaved;
import vn.ltm.exam.common.dto.Dtos.TopicListResult;
import vn.ltm.exam.common.protocol.Message;
import vn.ltm.exam.common.protocol.MessageType;
import vn.ltm.exam.server.dao.QuestionDao;
import vn.ltm.exam.server.handler.MessageRouter.Access;
import vn.ltm.exam.server.net.ClientHandler;
import vn.ltm.exam.server.service.QuestionService;
import vn.ltm.exam.server.session.Session;

/** Giám thị: QUESTION_LIST, QUESTION_CREATE, QUESTION_UPDATE, QUESTION_DELETE, QUESTION_IMPORT_CSV */
public class QuestionAdminHandler {
    private static final int MAX_PAGE_SIZE = 500;

    private final QuestionDao dao;
    private final QuestionService service;

    public QuestionAdminHandler(QuestionDao dao, QuestionService service) {
        this.dao = dao;
        this.service = service;
    }

    public void register(MessageRouter router) {
        router.register(MessageType.QUESTION_LIST, Access.ADMIN, this::list);
        router.register(MessageType.TOPIC_LIST, Access.ADMIN, (client, msg) ->
                client.send(MessageType.TOPIC_LIST_RESULT, msg.getReqId(), new TopicListResult(dao.topicStats())));
        router.register(MessageType.QUESTION_CREATE, Access.ADMIN, this::create);
        router.register(MessageType.QUESTION_UPDATE, Access.ADMIN, this::update);
        router.register(MessageType.QUESTION_DELETE, Access.ADMIN, this::delete);
        router.register(MessageType.QUESTION_DELETE_MANY, Access.ADMIN, (client, msg) ->
                client.send(MessageType.QUESTIONS_DELETED, msg.getReqId(), service.deleteMany(
                        msg.dataAs(vn.ltm.exam.common.dto.Dtos.QuestionDeleteManyRequest.class).questionIds(),
                        client.session().username())));
        router.register(MessageType.QUESTION_DEDUP, Access.ADMIN, (client, msg) ->
                client.send(MessageType.QUESTIONS_DELETED, msg.getReqId(),
                        service.removeDuplicates(client.session().username())));
        router.register(MessageType.QUESTION_IMPORT_CSV, Access.ADMIN, this::importCsv);
    }

    private void list(ClientHandler client, Message msg) {
        QuestionListRequest req = msg.dataAs(QuestionListRequest.class);
        int size = req.pageSize() == null ? 100 : Math.max(1, Math.min(MAX_PAGE_SIZE, req.pageSize()));
        int page = req.page() == null ? 1 : Math.max(1, req.page());
        String kw = req.keyword() == null || req.keyword().isBlank() ? null : req.keyword().trim();
        String topic = req.topic() == null || req.topic().isBlank() ? null : req.topic().trim();
        QuestionDao.Page p = dao.list(kw, topic, (page - 1) * size, size);
        client.send(MessageType.QUESTION_LIST_RESULT, msg.getReqId(), new QuestionListResult(p.total(), p.items()));
    }

    private void create(ClientHandler client, Message msg) {
        Session s = client.session();
        long id = service.create(msg.dataAs(QuestionSaveRequest.class), s.userId(), s.username());
        client.send(MessageType.QUESTION_SAVED, msg.getReqId(), new QuestionSaved(id, "CREATED"));
    }

    private void update(ClientHandler client, Message msg) {
        QuestionSaveRequest req = msg.dataAs(QuestionSaveRequest.class);
        long id = service.update(req, client.session().userId(), client.session().username());
        client.send(MessageType.QUESTION_SAVED, msg.getReqId(), new QuestionSaved(id, "UPDATED"));
    }

    private void delete(ClientHandler client, Message msg) {
        Long id = msg.dataAs(QuestionIdRequest.class).questionId();
        service.delete(id, client.session().username());
        client.send(MessageType.QUESTION_SAVED, msg.getReqId(), new QuestionSaved(id, "DELETED"));
    }

    private void importCsv(ClientHandler client, Message msg) {
        Session s = client.session();
        client.send(MessageType.QUESTION_IMPORT_RESULT, msg.getReqId(),
                service.importCsv(msg.dataAs(CsvImportRequest.class).csv(), s.userId(), s.username()));
    }
}
