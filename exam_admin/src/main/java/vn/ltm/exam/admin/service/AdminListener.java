package vn.ltm.exam.admin.service;

import vn.ltm.exam.common.dto.Dtos.AccountSaved;
import vn.ltm.exam.common.dto.Dtos.CsvImportResult;
import vn.ltm.exam.common.dto.Dtos.ProctorListResult;
import vn.ltm.exam.common.dto.Dtos.RoomAssignResult;
import vn.ltm.exam.common.dto.Dtos.SeriesListResult;
import vn.ltm.exam.common.dto.Dtos.SeriesSaved;
import vn.ltm.exam.common.dto.Dtos.StudentListResult;
import vn.ltm.exam.common.dto.Dtos.ViolationEvent;
import vn.ltm.exam.common.dto.Dtos.ErrorData;
import vn.ltm.exam.common.dto.Dtos.ExamDto;
import vn.ltm.exam.common.dto.Dtos.ExamUpdated;
import vn.ltm.exam.common.dto.Dtos.LoginOk;
import vn.ltm.exam.common.dto.Dtos.MonitorSnapshot;
import vn.ltm.exam.common.dto.Dtos.MonitorUpdate;
import vn.ltm.exam.common.dto.Dtos.QuestionListResult;
import vn.ltm.exam.common.dto.Dtos.QuestionSaved;
import vn.ltm.exam.common.dto.Dtos.TopicListResult;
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
    default void onTopics(TopicListResult result) { }
    default void onQuestionSaved(QuestionSaved saved) { }
    default void onImportResult(CsvImportResult result) { }
    default void onMonitorSnapshot(MonitorSnapshot snapshot) { }
    default void onMonitorUpdate(MonitorUpdate update) { }
    default void onResults(Results results) { }
    default void onSeries(SeriesListResult result) { }
    default void onSeriesSaved(SeriesSaved saved) { }
    default void onProctors(ProctorListResult result) { }
    default void onStudents(StudentListResult result) { }
    default void onStudentImport(CsvImportResult result) { }
    default void onAccountSaved(AccountSaved saved) { }
    default void onAssignment(RoomAssignResult result) { }
    default void onViolation(ViolationEvent event) { }
    default void onError(ErrorData error) { }
    default void onDisconnected(String reason) { }
}
