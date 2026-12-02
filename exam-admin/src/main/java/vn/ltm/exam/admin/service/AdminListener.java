package vn.ltm.exam.admin.service;

import vn.ltm.exam.common.dto.Dtos.CsvImportResult;
import vn.ltm.exam.common.dto.Dtos.ErrorData;
import vn.ltm.exam.common.dto.Dtos.ExamDto;
import vn.ltm.exam.common.dto.Dtos.ExamUpdated;
import vn.ltm.exam.common.dto.Dtos.LoginOk;
import vn.ltm.exam.common.dto.Dtos.MonitorSnapshot;
import vn.ltm.exam.common.dto.Dtos.MonitorUpdate;
import vn.ltm.exam.common.dto.Dtos.QuestionListResult;
import vn.ltm.exam.common.dto.Dtos.QuestionSaved;
import vn.ltm.exam.common.dto.Dtos.Results;

import java.util.List;

/**
 * Sự kiện phía giám thị. Gọi trên LUỒNG MẠNG – giao diện JavaFX phải dùng Platform.runLater.
 */
public interface AdminListener {
    default void onLoggedIn(LoginOk info) { }
    default void onExams(List<ExamDto> exams) { }
    default void onExamUpdated(ExamUpdated update) { }
    default void onQuestions(QuestionListResult result) { }
    default void onQuestionSaved(QuestionSaved saved) { }
    default void onImportResult(CsvImportResult result) { }
    default void onMonitorSnapshot(MonitorSnapshot snapshot) { }
    default void onMonitorUpdate(MonitorUpdate update) { }
    default void onResults(Results results) { }
    default void onError(ErrorData error) { }
    default void onDisconnected(String reason) { }
}
