# Online Examination System – Hệ thống thi trắc nghiệm trực tuyến qua mạng LAN

Đồ án môn Lập trình mạng – mô hình client-server, TCP Socket + JSON (mỗi thông điệp một dòng), Java 17,
server đa luồng (`ExecutorService`), **SQL Server** (JDBC), giao diện JavaFX, mã hóa TLS. Có sẵn Docker cho server + SQL Server.

## 1. Cấu trúc

```
exam-system/
├── pom.xml                       # POM cha, quản lý phiên bản thư viện
├── exam-common/                  # dùng chung: giao thức, DTO, LineConnection/NetClient, TLS, CSV
├── exam-server/                  # ServerSocket + ExecutorService, phòng thi, chấm điểm, SQL Server
│   └── src/main/resources/db/schema.sql
├── exam-client/                  # thí sinh: JavaFX (ui/ClientApp) + CLI kiểm thử (ClientMain)
├── exam-admin/                   # giám thị: JavaFX (ui/AdminApp) + CLI (AdminMain), xuất CSV
├── scripts/gen-cert.sh|.bat      # tạo chứng chỉ TLS tự ký
├── Dockerfile, docker-compose.yml # chạy server + SQL Server bằng Docker
├── server.properties.example     # cấu hình kết nối SQL Server, cổng, TLS cho server
├── client.properties.example     # cấu hình địa chỉ server + TLS cho máy client
├── questions-sample.csv          # file mẫu nhập câu hỏi (có cả 3 dòng lỗi để thử)
└── docs/
    ├── PROTOCOL.md               # danh sách thông điệp JSON + ví dụ, mục TLS
    ├── CLASS-DIAGRAM.md          # kiến trúc, sơ đồ lớp, mô hình luồng, ERD (Mermaid)
    └── TEST-PLAN.md              # kịch bản kiểm thử thủ công GĐ 1–5
```

Gói: `common` (model, protocol, dto, net, util) · `server` (net, handler, service, room, dao, db, security, session, log) ·
`client` (service, ui) · `admin` (service, ui, csv). Giao diện chỉ gọi lớp `*Service`; không chứa logic nghiệp vụ.

## 2. Yêu cầu
- JDK 17+ và Maven 3.8+ (JavaFX 21 được Maven tự tải theo hệ điều hành đang build).
- **SQL Server** 2017 trở lên (bản Express/Developer miễn phí), bật TCP/IP cổng 1433 và đăng nhập SQL Server (vd. `sa`).
  Hoặc dùng Docker (mục 4.4) – không cần cài SQL Server.
- Tùy chọn: SSMS hoặc Azure Data Studio để xem dữ liệu.

## 3. Build
```bash
mvn clean package          # build + chạy unit test
```
Kết quả: `exam-server/target/exam-server.jar`, `exam-client/target/exam-client.jar`, `exam-admin/target/exam-admin.jar`
(jar client/giám thị kèm JavaFX của hệ điều hành đang build – build trên Windows để chạy ở phòng máy Windows).

## 4. Chạy

### 4.1. Cấu hình CSDL
Chép `server.properties.example` thành `server.properties` (cạnh nơi chạy server) và sửa `db.url`, `db.user`, `db.password`.
Lần chạy đầu, server tự tạo database `ExamDB` (collation `Vietnamese_CI_AS`), các bảng và dữ liệu mẫu.
Tài khoản không có quyền tạo database thì tạo `ExamDB` trước bằng SSMS. Cũng có thể truyền tham số:
`java -jar exam-server.jar 5555 --db-url "jdbc:sqlserver://localhost:1433;databaseName=ExamDB;encrypt=true;trustServerCertificate=true" --db-user sa --db-pass <mật khẩu>`

### 4.2. Chạy trên một máy (không mã hóa)
```bash
java -jar exam-server/target/exam-server.jar                 # đọc server.properties, cổng 5555
java -jar exam-admin/target/exam-admin.jar                   # giao diện giám thị
java -jar exam-client/target/exam-client.jar                 # giao diện thí sinh (mở nhiều cửa sổ để thử)
```
Khi phát triển có thể dùng `mvn -pl exam-client javafx:run` / `mvn -pl exam-admin javafx:run`, hoặc chạy trực tiếp
`ClientLauncher` / `AdminLauncher` trong IntelliJ.

### 4.3. Triển khai phòng thi LAN có TLS
1. Trên máy server: `scripts/gen-cert.sh 192.168.1.10` (IP máy server) → `server.p12`, `client-truststore.p12`.
2. Chạy server: `java -jar exam-server.jar 5555 --tls server.p12 changeit` (hoặc khai báo `tls.keystore` trong `server.properties`; mở cổng 5555 trên tường lửa).
3. Chép `exam-client.jar`, `client-truststore.p12` và `client.properties` (sửa từ `client.properties.example`)
   sang mọi máy thí sinh; tương tự cho máy giám thị với `exam-admin.jar`.
4. Màn hình đăng nhập hiện "🔒 Kết nối được mã hóa TLS" khi cấu hình đúng.

Tham số dòng lệnh thay cho `client.properties`: `java -jar exam-client.jar 192.168.1.10 5555 --tls client-truststore.p12 changeit`.

### 4.4. Chạy server + SQL Server bằng Docker
Chỉ cần cài Docker (Docker Desktop trên Windows), không cần cài SQL Server:
```bash
cp .env.example .env              # đổi MSSQL_SA_PASSWORD nếu muốn (đủ mạnh: hoa, thường, số, ký tự đặc biệt)
docker compose up -d --build      # lần đầu tải image SQL Server (~1,5 GB) và build server
docker compose logs -f exam-server
```
Máy thí sinh/giám thị kết nối tới `<IP máy chạy Docker>:5555`. Dữ liệu nằm trong volume `mssql-data` (giữ lại khi tắt);
xóa sạch để làm lại: `docker compose down -v`. Muốn bật TLS: xem chú thích trong `docker-compose.yml`.
Ứng dụng JavaFX (thí sinh, giám thị) là ứng dụng cửa sổ nên **không** đóng gói Docker – chạy file jar trên từng máy.

### Tài khoản mẫu (tạo tự động khi CSDL trống)
| Vai trò | Tài khoản | Mật khẩu |
|---|---|---|
| Giám thị | `admin` | `admin123` |
| Thí sinh | `SV001` … `SV060` | `123456` |

Có sẵn 10 câu hỏi và kỳ thi mẫu "Thi thử Lập trình mạng" (phòng `P101`).

### Quy trình một buổi thi
Giám thị: **Ngân hàng câu hỏi** (thêm/sửa/xóa, *Nhập CSV...*) → **Kỳ thi** → *+ Tạo kỳ thi* → *Mở phòng* →
(thí sinh đăng nhập, nhập mã phòng, chờ) → *▶ Bắt đầu* → **Theo dõi** (online/offline, tiến độ, mất tiêu điểm; *Gia hạn*,
*Kết thúc sớm*) → **Bảng điểm** → *Xuất CSV...*

Thí sinh: đăng nhập (mã SV, mật khẩu, mã phòng) → chờ → làm bài (bấm chọn, đổi đáp án, ⚑ đánh dấu, chuyển câu bằng
nút / phím ← →, chọn nhanh bằng phím A–F) → *Nộp bài* (hoặc hệ thống tự nộp khi hết giờ) → xem điểm.

### Định dạng CSV câu hỏi (UTF-8)
```
content,topic,A,B,C,D,correct
"Cổng mặc định của HTTP là?",HTTP,21,25,80,443,C
"Đúng hay sai: UDP có bắt tay?",Mạng,Đúng,Sai,,,B
```
Ô có dấu phẩy / ngoặc kép / xuống dòng đặt trong `"..."`. C, D có thể bỏ trống (câu 2–3 phương án).
Dòng lỗi được bỏ qua và báo lại kèm số dòng; các dòng hợp lệ vẫn được nhập. Bảng điểm xuất ra CSV UTF-8 có BOM (mở thẳng bằng Excel).

## 5. Đáp ứng yêu cầu đề bài

| Yêu cầu | Cách làm |
|---|---|
| CSDL | SQL Server qua JDBC (`mssql-jdbc`); pool kết nối tự viết (`ConnectionPool`), `READ_COMMITTED_SNAPSHOT`, tự chạy lại transaction khi deadlock |
| TCP, không framework web | `ServerSocket`/`Socket` (+ `SSLSocket`), JSON một dòng (Gson) – `LineConnection` |
| Đa luồng, an toàn luồng | `ThreadPoolExecutor` (tối đa 200 kết nối), `ScheduledExecutorService` (giờ thi, heartbeat); `ConcurrentHashMap`, `ReentrantLock` cho phòng thi, `synchronized` theo từng bài làm, `UPDATE ... WHERE status='IN_PROGRESS'` |
| ≥ 50 client / phòng | Kiểm thử 50 thí sinh đồng thời (có và không có TLS), 500/500 đáp án được lưu |
| Thời gian do server quản lý | `endsAt` duy nhất trên server; client chỉ hiển thị, bù lệch giờ bằng `serverTime`; `TIME_SYNC` 10 s |
| Không gửi đề trước giờ | Câu hỏi chỉ nạp vào bộ nhớ và gửi khi giám thị bấm Bắt đầu |
| Xáo đề nhưng chấm đúng | Thứ tự riêng từng thí sinh lưu trong `attempts`; chấm theo `optionId` |
| Tự lưu đáp án | Mỗi lần chọn gửi `ANSWER` → UPSERT ngay; client giữ đáp án chưa ACK để gửi lại |
| Heartbeat 5 s / timeout 15 s | Client PING 5 s; `HeartbeatMonitor` quét 5 s, ngắt kết nối im lặng > 15 s |
| Vào lại sau rớt mạng | Client tự kết nối lại → đăng nhập → vào phòng → nhận đúng đề, đáp án, câu đánh dấu, giờ còn lại |
| Một tài khoản – một phiên | `SessionManager` dùng `ConcurrentHashMap.putIfAbsent` |
| Mật khẩu băm | SHA-256 + salt 16 byte, lặp 10.000 vòng, so sánh thời gian hằng |
| Server khởi động lại | `RecoveryService` dựng lại phòng từ CSDL; kỳ thi đã quá giờ được tự nộp ngay |
| Nhiều người nộp cùng lúc khi hết giờ | Chấm cả phòng, ghi trong 1 transaction; mỗi bài chỉ chấm đúng 1 lần |
| Vào muộn | Cấu hình theo kỳ thi: cho vào (nhận thời gian còn lại) hoặc `LATE_JOIN_DENIED` |
| Ghi log | `event_logs`: đăng nhập, mất kết nối, vào lại, nộp bài, mất tiêu điểm cửa sổ, TLS bị từ chối... |
| Mã hóa | TLS 1.2/1.3, chứng chỉ ghim trong truststore |

## 6. Kiểm thử
- Unit test: `mvn test` (JSON một dòng, CSV, xáo đề + chấm điểm).
- Kịch bản thủ công từng giai đoạn: `docs/TEST-PLAN.md`.

## 7. Hạn chế đã biết
- Thời gian server tắt vẫn bị tính vào giờ thi (giữ `endsAt` cũ); giám thị dùng *Gia hạn* để bù.
- Ứng dụng giám thị chưa tự kết nối lại; khi mất kết nối sẽ quay về màn hình đăng nhập.
- Máy thí sinh tắt đột ngột có thể phải chờ tối đa 15 giây mới đăng nhập lại được (server chưa phát hiện phiên cũ chết).
- Lần đầu chạy, tài khoản SQL Server cần quyền `CREATE DATABASE` để tự tạo `ExamDB` (hoặc tạo sẵn bằng tay).
- Mã phòng là duy nhất trên toàn hệ thống (không dùng lại mã của kỳ thi đã kết thúc).
- Sửa nội dung câu hỏi đã dùng trong kỳ thi đã kết thúc sẽ thay đổi nội dung khi xem lại (điểm đã lưu không đổi).
- Phát hiện "mất tiêu điểm" chỉ dựa trên sự kiện cửa sổ JavaFX; không chặn được chụp màn hình hay máy thứ hai.
