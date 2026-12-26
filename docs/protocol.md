# Giao thức truyền thông (TCP + JSON, mỗi thông điệp một dòng)

## 1. Quy ước chung

| Mục | Quy ước |
|---|---|
| Kết nối | TCP, **ba cổng theo vai trò**: quản trị `2203`, giám thị `1702`, thí sinh `2009` (xem mục 9). Tùy chọn bọc TLS 1.2/1.3 (`SSLServerSocket`/`SSLSocket`, xem mục 8); định dạng thông điệp không đổi. |
| Mã hóa ký tự | UTF-8 |
| Framing | Mỗi thông điệp là **một dòng JSON** kết thúc bằng `\n` (ký tự xuống dòng trong nội dung được JSON escape thành `\\n`). Đọc bằng `LineConnection.readLine()` có giới hạn 4 triệu ký tự/dòng (chống client gửi rác, vẫn đủ cho file CSV vài nghìn câu). |
| Phong bì | `{"type": "...", "reqId": "...", "ts": 1764636000000, "data": {...}}` |
| `reqId` | Client tự sinh (`c-1`, `c-2`…). Server chép lại vào phản hồi. Thông điệp server tự đẩy (push) có `reqId = null`. |
| Thời gian | Epoch milliseconds. **Chỉ thời gian server có giá trị**; `ts` của client chỉ để log. |
| ID | `questionId`, `optionId` là ID trong CSDL. Client không bao giờ thấy đáp án đúng. |
| Lỗi | `ERROR` với `data = {"code": "<ErrorCode>", "message": "<mô tả tiếng Việt>"}` |
| Ghi socket | Mỗi kết nối có **một luồng ghi duy nhất** (hoặc `send()` được `synchronized`) để các thông điệp push không chen lẫn nhau. |

Trong các ví dụ dưới đây, phần `ts` được lược bớt cho gọn.

**WebSocket (trình duyệt):** cùng phong bì JSON, nhưng **mỗi frame văn bản = một thông điệp** (không cần `
`). Kết nối tới `ws://<máy chủ>:<cổng web>/ws/student`, `/ws/proctor` hoặc `/ws/admin`
(cổng web mặc định 80 ngoài Docker host / 8080 trong container). Mỗi đường dẫn chỉ nhận đúng vai trò `STUDENT`, `PROCTOR`, `ADMIN` tương ứng; mọi quy tắc khác (heartbeat 5 s/15 s, phiên duy nhất,
phân quyền) giữ nguyên. Frame tối đa 64 KB. Ở phía server, `WebSocketChannel` bọc kết nối thành `MessageChannel` – cùng giao diện với `LineConnection` (TCP).

## 2. Thông điệp chung

### LOGIN (C→S) → LOGIN_OK | ERROR
```json
{"type":"LOGIN","reqId":"c-1","data":{"role":"STUDENT","username":"SV001","password":"123456"}}
```
```json
{"type":"LOGIN_OK","reqId":"c-1","data":{"role":"STUDENT","username":"SV001","fullName":"Nguyễn Văn A","serverTime":1764636000000}}
```
Lỗi có thể gặp: `INVALID_CREDENTIALS`, `ALREADY_LOGGED_IN`, `TOO_MANY_ATTEMPTS` (sai nhiều lần, phải chờ), `ACCOUNT_LOCKED` (chỉ báo khi đúng mật khẩu).
```json
{"type":"ERROR","reqId":"c-1","data":{"code":"ALREADY_LOGGED_IN","message":"Tài khoản đang đăng nhập ở máy khác"}}
```
Quản trị dùng `"role":"ADMIN"` (cổng 2203), giám thị dùng `"role":"PROCTOR"` (cổng 1702). `role` phải khớp cổng đang kết nối, sai → `FORBIDDEN`.

### PING (C→S) / PONG (S→C) — heartbeat
Client gửi `PING` mỗi **5 giây**. Server cập nhật `lastSeen` khi nhận **bất kỳ** thông điệp nào.
```json
{"type":"PING","reqId":"c-17","data":{}}
{"type":"PONG","reqId":"c-17","data":{"serverTime":1764636005000}}
```
- Server: quá **15 giây** không nhận gì → coi là mất kết nối, đóng socket, đánh dấu offline, ghi log `DISCONNECT`.
- Client: quá 15 giây không nhận `PONG` → tự đóng và kết nối lại (GĐ 4).

### LOGOUT (C→S)
```json
{"type":"LOGOUT","reqId":"c-30","data":{}}
```
Server đóng phiên. Lượt thi (nếu có) **không** bị nộp; thí sinh có thể vào lại.

### PASSWORD_CHANGE (C→S) → PASSWORD_CHANGED | ERROR
`{"oldPassword":"...","newPassword":"..."}` (mật khẩu mới từ 8 ký tự). Trả `{"resumeToken":"..."}`; mọi mã phiên cũ hết hiệu lực.

### KICKED (S→C push)
```json
{"type":"KICKED","reqId":null,"data":{"reason":"HEARTBEAT_TIMEOUT","message":"Mất kết nối quá 15 giây"}}
```

## 3. Thí sinh

### JOIN_ROOM (C→S) → JOIN_OK | ERROR
```json
{"type":"JOIN_ROOM","reqId":"c-2","data":{"roomCode":"P101"}}
```
```json
{"type":"JOIN_OK","reqId":"c-2","data":{
  "examId":3,"examName":"Giữa kỳ Lập trình mạng","status":"OPEN",
  "durationMinutes":30,"questionCount":20,"attemptStatus":"WAITING"}}
```
- `status = OPEN` → thí sinh chờ; server sẽ đẩy `EXAM_STARTED` khi giám thị bấm Bắt đầu.
- `status = RUNNING` (vào muộn hoặc vào lại) → server gửi `JOIN_OK` rồi **ngay sau đó** `EXAM_STARTED`.
- Lỗi: `ROOM_NOT_FOUND`, `LATE_JOIN_DENIED` (thí sinh chưa từng vào, và phòng không cho vào muộn hoặc đã bắt đầu quá 15 phút), `ALREADY_SUBMITTED`.

> JOIN_OK **không chứa câu hỏi** → đáp ứng yêu cầu "không gửi đề trước giờ thi".

### EXAM_STARTED (S→C push) — đề thi riêng của thí sinh
Gửi khi bắt đầu, khi vào muộn, và khi **vào lại sau rớt mạng** (kèm đáp án + đánh dấu đã lưu).
```json
{"type":"EXAM_STARTED","reqId":null,"data":{
  "examId":3,"serverTime":1764636060000,"endsAt":1764637860000,
  "questions":[
    {"questionId":12,"content":"Lớp nào dùng để lắng nghe kết nối TCP phía server?",
     "options":[{"optionId":47,"content":"DatagramSocket"},
                {"optionId":45,"content":"ServerSocket"},
                {"optionId":48,"content":"URLConnection"},
                {"optionId":46,"content":"Socket"}]},
    {"questionId":5,"content":"Cổng mặc định của HTTP là?",
     "options":[{"optionId":18,"content":"80"},{"optionId":19,"content":"21"},
                {"optionId":17,"content":"443"},{"optionId":20,"content":"25"}]}
  ],
  "answers":{"12":45},
  "flagged":[5]}}
```
- Thứ tự `questions` và `options` đã được xáo **riêng cho thí sinh** và lưu trong `attempts.question_order/option_order`, nên vào lại sẽ thấy đúng thứ tự cũ.
- Client hiển thị nhãn A/B/C/D theo **vị trí trong mảng**, nhưng gửi lên `optionId`.
- Đồng hồ: `còn lại = endsAt - serverTime`; client đếm lùi cục bộ và hiệu chỉnh khi nhận `TIME_SYNC`.

### ANSWER (C→S) → ANSWER_ACK | ERROR — auto-save
Gửi ngay khi chọn/đổi đáp án. `optionId = null` nghĩa là bỏ chọn.
```json
{"type":"ANSWER","reqId":"c-5","data":{"questionId":12,"optionId":45}}
{"type":"ANSWER_ACK","reqId":"c-5","data":{"questionId":12,"optionId":45,"savedAt":1764636123000}}
```
Lỗi: `EXAM_NOT_RUNNING` (sau `endsAt`), `ALREADY_SUBMITTED`, `INVALID_ANSWER` (câu/phương án không thuộc đề của thí sinh).
Client chỉ coi câu là "đã lưu" khi nhận ACK; chưa ACK thì gửi lại sau khi kết nối lại.

### FLAG (C→S) → FLAG_ACK
```json
{"type":"FLAG","reqId":"c-6","data":{"questionId":5,"flagged":true}}
{"type":"FLAG_ACK","reqId":"c-6","data":{"questionId":5,"flagged":true}}
```

### SUBMIT (C→S) → SUBMIT_OK
```json
{"type":"SUBMIT","reqId":"c-40","data":{}}
{"type":"SUBMIT_OK","reqId":"c-40","data":{
  "auto":false,"submittedAt":1764637500000,"correctCount":17,"totalQuestions":20,"score":8.5}}
```
Khi hết giờ, server **tự nộp** và đẩy `SUBMIT_OK` với `"auto":true`, `reqId:null`.
Nộp hai lần → lần sau nhận `ERROR ALREADY_SUBMITTED` (server dùng `UPDATE ... WHERE status='IN_PROGRESS'` nên chỉ chấm đúng một lần).

### TIME_SYNC (S→C push)
Gửi mỗi 10 giây và **ngay lập tức** khi giám thị gia hạn.
```json
{"type":"TIME_SYNC","reqId":null,"data":{"serverTime":1764636500000,"endsAt":1764638160000,"reason":"EXTENDED"}}
```
`reason`: `PERIODIC` | `EXTENDED`.

### EXAM_ENDED (S→C push)
```json
{"type":"EXAM_ENDED","reqId":null,"data":{"reason":"TIME_UP"}}
```
`reason`: `TIME_UP` | `ENDED_BY_PROCTOR`. Nếu thí sinh chưa nộp, server tự nộp và gửi tiếp `SUBMIT_OK` (`auto:true`).

### FOCUS_EVENT (C→S) — không cần phản hồi
```json
{"type":"FOCUS_EVENT","reqId":"c-22","data":{"focused":false}}
```
Server ghi log `FOCUS_LOST`/`FOCUS_GAINED` và tăng bộ đếm hiển thị cho giám thị.

## 4. Giám thị — ngân hàng câu hỏi

### QUESTION_LIST → QUESTION_LIST_RESULT
```json
{"type":"QUESTION_LIST","reqId":"a-3","data":{"keyword":"socket","topic":null,"page":1,"pageSize":50}}
```
```json
{"type":"QUESTION_LIST_RESULT","reqId":"a-3","data":{"total":1,"items":[
  {"questionId":12,"content":"Lớp nào dùng để lắng nghe kết nối TCP phía server?","topic":"TCP",
   "options":[{"optionId":45,"content":"ServerSocket","correct":true},
              {"optionId":46,"content":"Socket","correct":false},
              {"optionId":47,"content":"DatagramSocket","correct":false},
              {"optionId":48,"content":"URLConnection","correct":false}]}]}}
```
Chỉ phiên `ADMIN` mới thấy trường `correct`.

### QUESTION_CREATE / QUESTION_UPDATE / QUESTION_DELETE → QUESTION_SAVED
```json
{"type":"QUESTION_CREATE","reqId":"a-4","data":{"content":"Cổng mặc định của HTTP là?","topic":"HTTP",
  "options":["80","21","443","25"],"correctIndex":0}}
{"type":"QUESTION_UPDATE","reqId":"a-5","data":{"questionId":5,"content":"Cổng mặc định của HTTP là?","topic":"HTTP",
  "options":["80","21","443","25"],"correctIndex":0}}
{"type":"QUESTION_DELETE","reqId":"a-6","data":{"questionId":5}}
{"type":"QUESTION_SAVED","reqId":"a-4","data":{"questionId":5,"action":"CREATED"}}
```
Ràng buộc: 2–6 phương án, đúng một đáp án đúng. Xóa = xóa mềm. Sửa câu hỏi đang thuộc kỳ thi `RUNNING` → `INVALID_STATE`.

### QUESTION_IMPORT_CSV → QUESTION_IMPORT_RESULT
Admin đọc file, gửi **nội dung** lên; server phân tích và lưu trong một transaction.
```json
{"type":"QUESTION_IMPORT_CSV","reqId":"a-7","data":{"csv":"content,topic,A,B,C,D,correct\n\"1+1=?\",Toán,1,2,3,4,B\n"}}
{"type":"QUESTION_IMPORT_RESULT","reqId":"a-7","data":{"imported":1,"errors":[]}}
```
Định dạng CSV: `content,topic,A,B,C,D,correct,level` (UTF-8, có dòng tiêu đề, `correct` là A–D, `level` không bắt buộc: Dễ/Trung bình/Khó hoặc 1/2/3). Dòng lỗi được báo `{"line":5,"message":"Thiếu đáp án đúng"}` và bỏ qua.

## 5. Giám thị — kỳ thi

### EXAM_CREATE → EXAM_UPDATED
```json
{"type":"EXAM_CREATE","reqId":"a-10","data":{"name":"Giữa kỳ Lập trình mạng","roomCode":"P101",
  "durationMinutes":30,"questionCount":20,"shuffleQuestions":true,"shuffleOptions":true,
  "allowLateJoin":true,"topic":null}}
```
Server rút ngẫu nhiên `questionCount` câu từ ngân hàng (lọc theo `topic` nếu có) vào `exam_questions`. Nếu có `easyCount` / `mediumCount` / `hardCount` thì rút đúng số câu từng mức (tổng ba số thay cho `questionCount`); thiếu câu ở mức nào thì trả `VALIDATION_FAILED`.

### Tải file từ trang web: UPLOAD_TOKEN + POST /api/import
Quản trị gửi `UPLOAD_TOKEN`, nhận `{"token":"..."}` (dùng một lần, hạn 10 phút), rồi
`POST /api/import?kind=questions|students&preview=true|false&name=<tên file>` với header `X-Upload-Token`, thân yêu cầu là nội dung file (tối đa 100 MB).
Trả về `{"preview":..,"kind":"Word","count":..,"errorCount":..,"errors":[...]}`; `preview=true` chỉ áp dụng cho Word/PDF/TXT và chưa ghi gì.

### TOPIC_LIST → TOPIC_LIST_RESULT
```json
{"type":"TOPIC_LIST","reqId":"a-9"}
{"type":"TOPIC_LIST_RESULT","reqId":"a-9","data":{"items":[{"topic":"TCP","easy":5,"medium":8,"hard":3}]}}
```
Câu hỏi (`QUESTION_CREATE/UPDATE`, `QUESTION_LIST_RESULT`) có thêm trường `level`: 1 = Dễ, 2 = Trung bình, 3 = Khó.
Lỗi: `VALIDATION_FAILED` (trùng mã phòng, không đủ câu hỏi…).

### EXAM_LIST → EXAM_LIST_RESULT
```json
{"type":"EXAM_LIST","reqId":"a-11","data":{}}
{"type":"EXAM_LIST_RESULT","reqId":"a-11","data":{"items":[
  {"examId":3,"name":"Giữa kỳ Lập trình mạng","roomCode":"P101","status":"OPEN",
   "durationMinutes":30,"questionCount":20,"startedAt":null,"endsAt":null}]}}
```

### EXAM_OPEN / EXAM_START / EXAM_END / EXAM_EXTEND → EXAM_UPDATED
```json
{"type":"EXAM_OPEN","reqId":"a-12","data":{"examId":3}}
{"type":"EXAM_START","reqId":"a-13","data":{"examId":3}}
{"type":"EXAM_EXTEND","reqId":"a-14","data":{"examId":3,"extraMinutes":5}}
{"type":"EXAM_END","reqId":"a-15","data":{"examId":3}}
```
```json
{"type":"EXAM_UPDATED","reqId":"a-14","data":{"examId":3,"status":"RUNNING",
  "startedAt":1764636060000,"endsAt":1764638160000,"serverTime":1764636500000}}
```
Chuyển trạng thái hợp lệ: `DRAFT→OPEN→RUNNING→ENDED`. Sai thứ tự → `INVALID_STATE`.

## 6. Giám thị — theo dõi & kết quả

### MONITOR_SUBSCRIBE → MONITOR_SNAPSHOT, sau đó MONITOR_UPDATE (push)
```json
{"type":"MONITOR_SUBSCRIBE","reqId":"a-20","data":{"examId":3}}
```
```json
{"type":"MONITOR_SNAPSHOT","reqId":"a-20","data":{"examId":3,"examName":"Giữa kỳ Lập trình mạng","status":"RUNNING",
  "endsAt":1764638160000,"serverTime":1764636500000,
  "students":[
    {"studentCode":"SV001","fullName":"Nguyễn Văn A","online":true,"attemptStatus":"IN_PROGRESS",
     "answered":12,"total":20,"flagged":2,"focusLost":1,"score":null},
    {"studentCode":"SV002","fullName":"Trần Thị B","online":false,"attemptStatus":"IN_PROGRESS",
     "answered":5,"total":20,"flagged":0,"focusLost":0,"score":null}]}}
```
```json
{"type":"MONITOR_UPDATE","reqId":null,"data":{"examId":3,"student":
  {"studentCode":"SV002","fullName":"Trần Thị B","online":true,"attemptStatus":"IN_PROGRESS",
   "answered":6,"total":20,"flagged":0,"focusLost":0,"score":null}}}
```
Để tránh quá tải khi 50 thí sinh cùng thao tác, server **gộp** cập nhật và đẩy tối đa 1 lần/giây cho mỗi thí sinh.

### RESULTS_GET → RESULTS
```json
{"type":"RESULTS_GET","reqId":"a-30","data":{"examId":3}}
{"type":"RESULTS","reqId":"a-30","data":{"examId":3,"examName":"Giữa kỳ Lập trình mạng","rows":[
  {"studentCode":"SV001","fullName":"Nguyễn Văn A","className":"D21CQCN01",
   "attemptStatus":"SUBMITTED","correctCount":17,"totalQuestions":20,"score":8.5,"submittedAt":1764637500000}]}}
```
Ứng dụng giám thị ghi `rows` ra file CSV (UTF-8 có BOM để Excel đọc đúng tiếng Việt).

## 7. Luồng tiêu biểu

**Thi bình thường**
```
Thí sinh                         Server                          Giám thị
LOGIN ─────────────────────────▶ LOGIN_OK
JOIN_ROOM "P101" ──────────────▶ JOIN_OK (status OPEN)
                                 ◀───────────────────────────── EXAM_START
◀───────────── EXAM_STARTED (đề riêng, endsAt)  ──────────────▶ EXAM_UPDATED
ANSWER q12=45 ─────────────────▶ ANSWER_ACK                  ─▶ MONITOR_UPDATE
PING (mỗi 5s) ─────────────────▶ PONG
◀───────────── TIME_SYNC (mỗi 10s)
SUBMIT ────────────────────────▶ SUBMIT_OK                   ─▶ MONITOR_UPDATE
```

**Rớt mạng rồi vào lại**
```
(socket đứt / 15s không PING) ─▶ server: offline, log DISCONNECT, lượt thi vẫn IN_PROGRESS
LOGIN ─────────────────────────▶ LOGIN_OK          (phiên cũ đã chết nên không bị ALREADY_LOGGED_IN)
JOIN_ROOM "P101" ──────────────▶ JOIN_OK (RUNNING, attemptStatus IN_PROGRESS)
◀───────────── EXAM_STARTED (đúng thứ tự cũ + answers + flagged + endsAt cũ), log RECONNECT
```

**Hết giờ**
```
Server: timer tới endsAt → EXAM_ENDED (TIME_UP) cho cả phòng
        → chấm + cập nhật mọi lượt IN_PROGRESS trong 1 transaction (AUTO_SUBMITTED)
        → SUBMIT_OK (auto:true) cho từng thí sinh đang online
```

## 8. Mã hóa đường truyền (TLS)

| Mục | Cách làm |
|---|---|
| Bật trên server | `java -jar exam_server.jar --tls server.p12 changeit` (hoặc thư mục `certs/` trong Docker) → `SSLServerSocket`, chỉ cho phép TLSv1.3/TLSv1.2 |
| Bật trên client | `--tls client_truststore.p12 changeit` hoặc file `client.properties` (`tls.truststore`, `tls.password`) |
| Chứng chỉ thật | Let's Encrypt (DNS-01) cho `admin.`/`proctor.`/`student.ngdhiep-fithau.id.vn`: đặt `fullchain.pem` + `privkey.pem` vào `certs/`; client đặt `tls.enabled=true` và kết nối bằng tên miền |
| Tạo chứng chỉ | `scripts/gen_cert.sh <IP server>` (hoặc `.bat`) → `server.p12` (khóa riêng, chỉ để trên server) và `client_truststore.p12` (chép cho mọi client) |
| Mô hình tin cậy | Chứng chỉ tự ký được **ghim** trong truststore của client: client chỉ chấp nhận đúng server phòng thi; máy giả mạo không có khóa riêng bị từ chối ở bước bắt tay |
| Bắt tay | Client: bắt tay ngay khi kết nối (timeout 5 s), lỗi chứng chỉ báo ngay cho người dùng. Server: bắt tay ở lần đọc đầu trên luồng của `ClientHandler`, không chặn vòng `accept()`; thất bại được ghi log `TLS_REJECTED` |
| Lẫn kiểu | Client thường nối vào server TLS (hoặc ngược lại) → kết nối bị đóng ngay, client báo "server có bật TLS mà client chưa cấu hình?" |

Kiểm chứng (proxy nghe lén giữa client và server, đăng nhập `admin/admin123` và `SV042/123456`):
không TLS thấy nguyên văn `admin123`, `123456`, `SV042`, `LOGIN`; có TLS không tìm thấy chuỗi nào trong 7.871 byte bắt được.

## 9. Phân quyền theo cổng, kỳ thi – phòng thi, tài khoản (bản mở rộng)

### 9.1. Cổng và vai trò
| Cổng | Vai trò đăng nhập | Thông điệp được phép |
|---|---|---|
| 2203 | `ADMIN` | Tất cả thông điệp quản trị: ngân hàng câu hỏi, `EXAM_CREATE`, `SERIES_*`, `PROCTOR_*`, `STUDENT_*`, `ROOM_ASSIGN_*`, và mọi thao tác phòng thi |
| 1702 | `PROCTOR` | Chỉ `EXAM_LIST` (phòng được phân), `EXAM_OPEN/START/END/EXTEND`, `MONITOR_SUBSCRIBE`, `RESULTS_GET` trên **phòng được phân công**; không có `QUESTION_*` |
| 2009 | `STUDENT` | `JOIN_ROOM` (chỉ phòng được phân), làm bài, `REVIEW_GET` |

Lỗi mới: `FORBIDDEN` (sai cổng / sai vai trò, đăng nhập sai quá 5 lần bị ngắt), `NOT_ASSIGNED` (giám thị hoặc thí sinh không được phân vào phòng đó).
Một **kỳ thi** (`exam_series`) gồm nhiều **phòng thi** (bảng `exams`); `EXAM_CREATE` nhận thêm `seriesId`, `ExamDto` trả thêm `seriesId`, `seriesName`.
Mỗi phòng có `ExamRoom` riêng nên `EXAM_START` của một phòng không ảnh hưởng phòng khác.

### 9.2. Kỳ thi, tài khoản, phân công (chỉ ADMIN)
| Yêu cầu | Dữ liệu gửi | Phản hồi |
|---|---|---|
| `SERIES_CREATE` | `{name}` | `SERIES_SAVED {seriesId,name}` |
| `SERIES_LIST` | – | `SERIES_LIST_RESULT {items:[{seriesId,name,roomCount,createdAt}]}` |
| `PROCTOR_CREATE` | `{username,fullName,password}` | `ACCOUNT_SAVED {kind:"PROCTOR",username,action:"CREATED"}` |
| `PROCTOR_LIST` | – | `PROCTOR_LIST_RESULT {items:[{proctorId,username,fullName}]}` |
| `STUDENT_CREATE` | `{studentCode,fullName,className,password?}` | `ACCOUNT_SAVED {kind:"STUDENT",action:"CREATED" hoặc "UPDATED"}` |
| `STUDENT_LIST` | `{keyword?,className?}` | `STUDENT_LIST_RESULT {total,items:[{studentCode,fullName,className}]}` (tối đa 1000 dòng) |
| `STUDENT_IMPORT_CSV` | `{csv}` – `student_code,full_name,class_name[,password]` | `STUDENT_IMPORT_RESULT {imported,errors:[{line,message}]}` |
| `ROOM_ASSIGN_SET` | `{examId,proctorIds?,studentCodes?,className?,replaceStudents?}` | `ROOM_ASSIGN_RESULT {examId,proctors,students}` |
| `ROOM_ASSIGN_GET` | `{examId}` | `ROOM_ASSIGN_RESULT` |

`proctorIds` có mặt → thay thế toàn bộ giám thị của phòng. Thí sinh được **thêm** vào phòng (theo mã SV và/hoặc cả lớp); `replaceStudents=true`
chỉ khi phòng `DRAFT/OPEN` và không xóa thí sinh đã có bài làm. Mật khẩu luôn được băm (SHA-256 + salt) trước khi ghi CSDL;
tài khoản chèn thẳng bằng SQL dùng `password_hash='plain:<mật khẩu>'` và được băm lại ở lần đăng nhập đầu.

### 9.3. Cảnh báo vi phạm và kết quả chi tiết
- `WARNING` (S→C, thí sinh): `{kind:"FOCUS_LOST",count,message}` – gửi khi `FOCUS_EVENT focused=false` trong lúc làm bài; client hiện màn hình cảnh báo.
- `VIOLATION` (S→C, giám thị/quản trị đang theo dõi phòng): `{examId,studentCode,fullName,kind,count,at,detail}` với `kind` ∈ `FOCUS_LOST | FOCUS_GAINED | DISCONNECT | RECONNECT`.
  `MONITOR_SNAPSHOT` kèm `violations` (tối đa 300 sự kiện gần nhất) và liệt kê cả thí sinh đã được phân phòng nhưng chưa vào (offline, `WAITING`).
- `REVIEW_GET` (C→S, thí sinh sau khi nộp) → `REVIEW_RESULT {examId,examName,correct,wrong,unanswered,total,score,answersRevealed,items:[{no,questionId,content,options,selectedOptionId,correctOptionId,status}]}`.
  `status` ∈ `CORRECT | WRONG | UNANSWERED`. `correctOptionId` chỉ có khi `answersRevealed=true` (phòng đã `ENDED`) để không lộ đáp án cho thí sinh còn đang làm bài.

## 10. Giám sát, điều khiển từng thí sinh, báo cáo

### 10.1. Thí sinh
| Thông điệp | Hướng | `data` | Ghi chú |
|---|---|---|---|
| `JOIN_OK` | S→C | thêm `requireFullscreen`, `requireCamera` | |
| `FULLSCREEN_EVENT` | C→S | `{"active":false}` | Thoát toàn màn hình kèm mất tiêu điểm chỉ tính **một** lần vi phạm |
| `CAMERA_STATUS` | C→S | `{"on":true}` | |
| `CAMERA_RATE` | S→C | `{"intervalMs":4000}` | 0 = chưa ai xem, không gửi ảnh; 4000 = xem cả phòng; 1000 = đang phóng to |
| `CAMERA_FRAME` | C→S | `{"image":"/9j/..."}` | JPEG Base64, tối đa 60.000 ký tự; server chỉ giữ ảnh mới nhất trong RAM |
| `CAMERA_ALERT` | C→S | `{"kind":"NO_FACE"}` | `NO_FACE`, `MULTI_FACE`, `LOOK_AWAY`; cùng loại cách nhau ít nhất 10 giây |
| `SUSPENDED` | S→C | `{"reason":"..."}` | Ngay sau đó là `SUBMIT_OK` |

`REVIEW_RESULT` trước khi phòng kết thúc chỉ có trạng thái `ANSWERED` / `UNANSWERED`: biết câu nào đúng cũng là lộ đáp án cho người còn đang làm.

### 10.2. Giám thị (phòng được phân công) và quản trị
| Yêu cầu | `data` | Trả lời |
|---|---|---|
| `STUDENT_EXTEND` | `examId, studentCode, extraMinutes` | `STUDENT_CONTROLLED` (`EXTENDED`); thí sinh nhận `TIME_SYNC` |
| `STUDENT_SUSPEND` | `examId, studentCode, reason` | `STUDENT_CONTROLLED` (`SUSPENDED`) |
| `CAMERA_WATCH` | `examId, on, focus` | Không trả lời; sau đó nhận `CAMERA_SHOTS` mỗi giây nếu có ảnh mới |
| `EXAM_REGRADE` | `examId` | `EXAM_REGRADED` (`graded`): chấm bù bài còn `IN_PROGRESS` của phòng đã kết thúc |
| `RESULTS_EXPORT` | `examId` | `RESULTS_FILE` (`fileName`, `base64` của file .xlsx) |
| `STATS_GET` (chỉ ADMIN) | `examId` | `STATS_RESULT` (phổ điểm, từng câu) |

`StudentProgress` có thêm `awaySeconds`, `level` (0 không, 1 nhẹ, 2 vừa, 3 nặng), `extraMinutes`, `suspended`, `cameraOn`, `cameraAlerts`.
`EXAM_CREATE` nhận thêm `uniquePapers`, `requireFullscreen` (mặc định `true`), `requireCamera`.

### 10.3. Tài khoản (chỉ ADMIN)
| Yêu cầu | `data` | Trả lời |
|---|---|---|
| `PASSWORD_RESET` | `kind` (`STUDENT`, `PROCTOR`), `usernames` | `PASSWORDS_ISSUED` (`items`: tài khoản kèm mật khẩu mới, chỉ gửi một lần) |
| `ACCOUNT_LOCK` | `kind, usernames, locked` | `ACCOUNTS_LOCKED`; khóa thì phiên đang mở bị `KICKED` |

`ACCOUNT_SAVED.issuedPassword` và `STUDENT_IMPORT_RESULT.issued` chứa mật khẩu server vừa sinh cho tài khoản mới để trống mật khẩu.
