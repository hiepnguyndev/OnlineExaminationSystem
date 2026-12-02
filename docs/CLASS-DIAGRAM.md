# Sơ đồ lớp & kiến trúc

Sơ đồ viết bằng Mermaid — xem trực tiếp trên GitHub/GitLab, hoặc dán vào https://mermaid.live.
Lớp đánh dấu `(GĐ n)` là giai đoạn sẽ được cài đặt.

## 1. Kiến trúc tổng thể

```mermaid
flowchart LR
    subgraph Client["exam-client (Thí sinh)"]
        CUI[ui: JavaFX GĐ5 / CLI GĐ2-4] --> CS[ExamClientService]
        CS --> CC[LineConnection]
    end
    subgraph Admin["exam-admin (Giám thị)"]
        AUI[ui: JavaFX GĐ5 / CLI GĐ2-4] --> AS[AdminService]
        AS --> AC[LineConnection]
    end
    CC -- "TCP / TLS, JSON 1 dòng" --> ES
    AC -- "TCP / TLS, JSON 1 dòng" --> ES
    subgraph Server["exam-server"]
        ES[ExamServer<br/>ServerSocket + ExecutorService] --> CH[ClientHandler x N]
        CH --> MR[MessageRouter]
        MR --> SVC[Services]
        SVC --> RM[ExamRoomManager<br/>ConcurrentHashMap]
        SVC --> DAO[DAO / JDBC]
        DAO --> POOL[ConnectionPool]
        POOL --> DB[(SQL Server)]
    end
```

## 2. exam-common

```mermaid
classDiagram
    direction LR
    class Message {
        -MessageType type
        -String reqId
        -long ts
        -JsonObject data
    }
    class MessageType {
        <<enumeration>>
        LOGIN
        JOIN_ROOM
        ANSWER
        SUBMIT
        ...
    }
    class ErrorCode {
        <<enumeration>>
    }
    class JsonCodec {
        <<utility>>
        +encode(Message) String
        +decode(String) Message
    }
    class LineConnection {
        -Socket socket
        -BufferedReader in
        -BufferedWriter out
        +send(Message)
        +read() Message
        +close()
    }
    class Enums {
        Role
        ExamStatus
        AttemptStatus
    }
    class PasswordHasher {
        +newSalt() String
        +hash(password, salt) String
        +verify(password, salt, hash) boolean
    }
    Message --> MessageType
    JsonCodec ..> Message
    LineConnection ..> JsonCodec
```
`LineConnection` (GĐ 2): `send()` là `synchronized`. `PasswordHasher` (GĐ 2) đặt ở server vì chỉ server băm mật khẩu.

DTO payload (GĐ 2+): `LoginRequest`, `PaperDto`, `QuestionDto`, `OptionDto`, `AnswerRequest`, `SubmitResult`, `StudentProgressDto`, `ExamDto`, `ResultRow`… — POJO thuần để Gson chuyển `data` ⇄ đối tượng.

## 3. exam-server

```mermaid
classDiagram
    direction TB
    class ServerMain
    class ServerConfig {
        int port
        String dbPath
        long heartbeatTimeoutMs
        boolean tls
    }
    class ExamServer {
        -ServerSocket serverSocket
        -ExecutorService clientPool
        -ScheduledExecutorService scheduler
        +start()
        +shutdown()
    }
    class ClientHandler {
        <<Runnable>>
        -LineConnection conn
        -Session session
        -long lastSeen
        +run()
        +send(Message)
        +close(reason)
    }
    class Session {
        String username
        Role role
        long userId
        ClientHandler handler
        long loginAt
    }
    class SessionManager {
        -ConcurrentHashMap~String,Session~ sessions
        +tryLogin(Session) boolean
        +remove(Session)
    }
    class MessageRouter {
        -Map~MessageType,RequestHandler~ handlers
        +dispatch(ClientHandler, Message)
    }
    class RequestHandler {
        <<interface>>
        +handle(ctx, msg)
    }
    class AuthHandler
    class StudentExamHandler
    class QuestionAdminHandler
    class ExamAdminHandler
    class MonitorHandler

    class AuthService
    class QuestionService {
        +importCsv(String)
    }
    class ExamService {
        +create(request, adminId)
    }
    class ExamRoomManager {
        -ConcurrentHashMap~Long,ExamRoom~ rooms
        +get(examId) ExamRoom
        +byRoomCode(code) ExamRoom
    }
    class ExamRoom {
        -ReentrantLock lock
        -long endsAt
        -ConcurrentHashMap~String,AttemptState~ attempts
        -Set~ClientHandler~ monitors
        -ScheduledFuture endTask
        +open()
        +start()
        +join(session)
        +answer(code, qid, oid)
        +submit(code)
        +extend(minutes)
        +endEarly()
        -finish(reason)
        -autoSubmitAll()
    }
    class AttemptState {
        long attemptId
        String studentCode
        AttemptStatus status
        List~Long~ questionOrder
        Map~Long,List~ optionOrder
        ConcurrentHashMap~Long,Long~ answers
        Set~Long~ flagged
        ClientHandler handler
        int focusLost
    }
    class PaperGenerator {
        +generate(questions, shuffleQ, shuffleOpt, rnd)
    }
    class GradingService {
        +grade(attempt) SubmitResult
    }
    class HeartbeatMonitor {
        -Set~ClientHandler~ connections
        +register()
        +check() mỗi 5s, timeout 15s
    }
    class RecoveryService {
        +recoverRunningExams()
    }
    class EventLogger {
        +log(examId, actorType, actorId, type, detail, ip)
    }

    class Database {
        +getConnection() Connection
        +initSchema()
    }
    class UserDao {
        +findAdmin(username)
        +findStudent(code)
    }
    class QuestionDao
    class ExamDao
    class AttemptDao {
        +create()
        +markInProgress()
        +upsertAnswer()
        +markSubmittedIfInProgress()
    }
    class EventLogDao

    ServerMain --> ExamServer
    ExamServer --> ClientHandler : tạo / submit vào pool
    ClientHandler --> MessageRouter
    ClientHandler --> Session
    MessageRouter --> RequestHandler
    RequestHandler <|.. AuthHandler
    RequestHandler <|.. StudentExamHandler
    RequestHandler <|.. QuestionAdminHandler
    RequestHandler <|.. ExamAdminHandler
    RequestHandler <|.. MonitorHandler
    AuthHandler --> AuthService
    AuthHandler --> SessionManager
    StudentExamHandler --> ExamRoomManager
    ExamAdminHandler --> ExamService
    QuestionAdminHandler --> QuestionService
    MonitorHandler --> ExamRoomManager
    ExamRoomManager --> ExamRoom
    ExamRoom --> AttemptState
    ExamRoom --> PaperGenerator
    ExamRoom --> GradingService
    ExamRoom --> EventLogger
    HeartbeatMonitor --> ClientHandler
    RecoveryService --> ExamRoomManager
    AuthService --> UserDao
    QuestionService --> QuestionDao
    ExamService --> ExamDao
    GradingService --> AttemptDao
    ExamRoom --> AttemptDao
    EventLogger --> EventLogDao
    UserDao --> Database
    AttemptDao --> Database
```

### Mô hình luồng (threading) phía server
| Luồng | Số lượng | Việc |
|---|---|---|
| `accept` | 1 | `serverSocket.accept()` → tạo `ClientHandler`, đưa vào `clientPool` |
| `clientPool` (`ExecutorService` cached, giới hạn ~200) | 1 / kết nối | Đọc dòng → `MessageRouter.dispatch` |
| `scheduler` (`ScheduledExecutorService`, 4 luồng) | dùng chung | Hẹn giờ kết thúc kỳ thi, `TIME_SYNC` 10s, `HeartbeatMonitor` 5s, gộp `MONITOR_UPDATE` |

Dữ liệu dùng chung & cách bảo vệ:
- `SessionManager.sessions`: `ConcurrentHashMap.putIfAbsent` → đảm bảo một phiên/tài khoản mà không cần khóa.
- `ExamRoom`: `ReentrantLock` cho các thao tác đổi trạng thái (start/extend/finish/join), `endsAt` là `volatile`.
- `AttemptState.answers`: `ConcurrentHashMap`; nộp bài dùng `UPDATE ... WHERE status='IN_PROGRESS'` nên chỉ một luồng thắng (tự nộp vs nộp tay cùng lúc).
- `ClientHandler.send()`: `synchronized` để luồng scheduler và luồng xử lý không ghi xen nhau.
- SQL Server: `ConnectionPool` (tối đa 20 kết nối, `BlockingQueue` + `AtomicInteger`), mỗi thao tác mượn rồi trả kết nối; database bật `READ_COMMITTED_SNAPSHOT` (đọc không bị chặn bởi ghi); transaction gặp deadlock (lỗi 1205) được chạy lại tối đa 3 lần.

## 4. exam-client / exam-admin

```mermaid
classDiagram
    direction LR
    class ClientMain
    class ExamClientService {
        -LineConnection conn
        -ExamSessionState state
        +login()
        +joinRoom()
        +answer()
        +flag()
        +submit()
        +toggleFlag()
        +focusChanged()
        +addListener(listener)
        -heartbeat() PING 5s
        -tryReconnect()
        -resendPending()
    }
    class ExamSessionState {
        PaperDto paper
        Map answers
        Set flagged
        Map pendingAcks
        long endsAt
        long serverOffsetMs
    }
    class ClientApp
    ClientMain --> ExamClientService
    ClientApp --> ExamClientService
    ExamClientService --> ExamSessionState

    class AdminMain
    class AdminService {
        +listQuestions()
        +createExam()
        +monitor(examId)
        +results(examId)
    }
    class CsvFiles {
        +readText(file) String
        +exportResults(results, file)
    }
    class AdminApp
    AdminMain --> AdminService
    AdminApp --> AdminService
    AdminApp --> CsvFiles
```
GĐ 4: heartbeat và kết nối lại phía client gộp trong `ExamClientService` (luồng `client-timer`); phía server có `HeartbeatMonitor`, `RecoveryService`. GĐ 5: `ClientApp`, `AdminApp` (JavaFX, mục 6); theo dõi tiêu điểm bằng `Stage.focusedProperty` trong `ClientApp`; xuất CSV bằng `CsvFiles`.
Giao diện chỉ gọi `*Service` và lắng nghe sự kiện; mọi xử lý mạng/nghiệp vụ nằm ngoài lớp UI (cập nhật UI qua `Platform.runLater`).

## 5. Sơ đồ quan hệ CSDL

```mermaid
erDiagram
    admins ||--o{ questions : "tạo"
    admins ||--o{ exams : "tạo"
    questions ||--|{ question_options : "có"
    exams ||--|{ exam_questions : "gồm"
    questions ||--o{ exam_questions : "được dùng"
    exams ||--o{ attempts : "có"
    students ||--o{ attempts : "làm"
    attempts ||--o{ answers : "lưu"
    question_options ||--o{ answers : "được chọn"
    exams ||--o{ event_logs : "ghi"
```


## 6. Giao diện JavaFX (GĐ 5)

```mermaid
classDiagram
    direction LR
    class ClientLauncher
    class ClientApp {
        <<Application>>
        +start(stage)
        -showLogin() / showWaiting() / showExam() / showResult()
    }
    class LoginView
    class ExamView {
        -Timeline clock
        +refreshAll()
        +refreshStatus()
        +onExamEnded()
    }
    class ClientListener {
        <<interface>>
    }
    ClientLauncher ..> ClientApp : Application.launch
    ClientApp ..|> ClientListener
    ClientApp --> LoginView
    ClientApp --> ExamView
    ClientApp --> ExamClientService
    ExamView --> ExamClientService

    class AdminLauncher
    class AdminApp {
        <<Application>>
    }
    class AdminListener {
        <<interface>>
    }
    class QuestionsTab
    class ExamsTab
    class MonitorTab
    class ResultsTab
    class Dialogs
    class CsvFiles {
        +readText(path)
        +exportResults(results, path)
    }
    AdminLauncher ..> AdminApp : Application.launch
    AdminApp ..|> AdminListener
    AdminApp --> QuestionsTab
    AdminApp --> ExamsTab
    AdminApp --> MonitorTab
    AdminApp --> ResultsTab
    QuestionsTab --> Dialogs
    ExamsTab --> Dialogs
    QuestionsTab --> CsvFiles
    ResultsTab --> CsvFiles
    AdminApp --> AdminService
```

Quy tắc luồng: sự kiện từ `ExamClientService`/`AdminService` đến trên luồng mạng → các `*App` chuyển sang luồng FX bằng
`Platform.runLater`; thao tác có thể chặn (kết nối, bắt tay TLS) chạy trên luồng nền để giao diện không bị đơ.

Thành phần mới phía server ở GĐ 5: `QuestionDao`, `QuestionService` (kiểm tra dữ liệu, nhập CSV), `QuestionAdminHandler`.
Dùng chung: `TlsSupport` (SSLContext từ keystore/truststore PKCS12), `ConnectionConfig` (tham số / `client.properties`), `Csv` (RFC 4180).
