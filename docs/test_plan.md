# Kịch bản kiểm thử thủ công

Chuẩn bị chung: `mvn clean install -DskipTests` một lần. Trên Windows, mở cmd và chạy `chcp 65001` để hiện tiếng Việt.
CSDL: SQL Server (xem README mục 4.1) hoặc `docker compose up -d` (mục 4.4).
Muốn làm lại từ đầu: tắt server rồi `DROP DATABASE ExamDB` trong SSMS (hoặc `docker compose down -v`); lần chạy sau server tự tạo lại.

## Giai đoạn 1 — Cấu trúc & thiết kế

| # | Bước | Kết quả mong đợi |
|---|---|---|
| 1.1 | `mvn clean package` tại thư mục gốc | `BUILD SUCCESS` cho 5 project (cha + 4 module); test `JsonCodecTest` pass |
| 1.2 | Tạo database trống, mở `exam_server/src/main/resources/db/schema.sql` trong SSMS và chạy (F5) **2 lần** | Tạo đủ 9 bảng; lần chạy thứ 2 không lỗi (idempotent nhờ `IF OBJECT_ID ... IS NULL`) |
| 1.3 | Trong DB Browser: chèn 2 dòng `attempts` cùng `(exam_id, student_id)` | Lỗi `UNIQUE constraint failed` |
| 1.4 | Chèn `exams.status = 'ABC'` | Lỗi `CHECK constraint failed` |
| 1.5 | Dán các khối Mermaid trong `docs/class_diagram.md` vào mermaid.live | Sơ đồ hiển thị không lỗi cú pháp |

## Giai đoạn 2 — Đăng nhập, vào phòng, nhận đề, gửi đáp án

Mở 4 cửa sổ: **S** (server), **G** (giám thị), **A** và **B** (thí sinh).
```
S: java -jar exam_server/target/exam_server.jar
G: mvn -q -pl exam_admin exec:java
A, B: mvn -q -pl exam_client exec:java
```
Server lần đầu chạy sẽ in `Đã tạo dữ liệu mẫu: admin, SV001..SV060/123456, phòng P101`.

| # | Cửa sổ: lệnh | Kết quả mong đợi |
|---|---|---|
| 2.1 | G: `login admin sai` | `✗ [INVALID_CREDENTIALS]`; S ghi `LOGIN_FAILED` |
| 2.2 | G: `login admin <ADMIN_PASSWORD>` rồi `exams` | Bảng có kỳ thi id 1, phòng P101, `DRAFT` |
| 2.3 | G: `start 1` | `✗ [INVALID_STATE] ... (hiện tại: DRAFT)` – phải mở phòng trước |
| 2.4 | A: `login SV001 123456`, `join P101` | `✗ [ROOM_NOT_FOUND] Phòng thi chưa mở...` (kỳ thi còn DRAFT) |
| 2.5 | G: `open 1`; A: `join P101` | A: `Trạng thái: OPEN – Đang chờ giám thị bắt đầu...` |
| 2.6 | A: `list` | `Chưa có đề` – **server chưa gửi câu hỏi nào trước giờ thi** |
| 2.7 | B: `login SV001 123456` (trong khi A còn mở) | B: `✗ [ALREADY_LOGGED_IN]`; S ghi `LOGIN_REJECTED` |
| 2.8 | B: `quit`, rồi mở lại B: `login SV002 123456` (chưa join) | Đăng nhập thành công |
| 2.9 | G: `start 1` | G: `RUNNING, kết thúc lúc hh:mm:ss`; A: `BẮT ĐẦU LÀM BÀI – đã nhận 10 câu`, `Còn lại 29:59` |
| 2.10 | A: `q 2`, `a 2 C`, `q 2` | `✓ Đã lưu`; lần xem sau có `=>` ở phương án C |
| 2.11 | A: `a 1 B`, `a 3 D`, `c 3`, `list` | `[x]` ở câu 1, 2; câu 3 trống sau khi bỏ chọn; `Đã trả lời 2/10` |
| 2.12 | A: `a 99 A`, `a 1 Z` | Báo lỗi tại client, không gửi lên server |
| 2.13 | B: `join P101` (vào muộn) | B nhận đề ngay sau `JOIN_OK` (kỳ thi mẫu cho phép vào muộn) |
| 2.14 | **Đóng hẳn cửa sổ A** (bấm X hoặc Ctrl+C) | S ghi `DISCONNECT ... SV001` |
| 2.15 | Mở lại A: `login SV001 123456`, `join P101`, `list` | Đăng nhập được ngay (phiên cũ đã chết); `khôi phục 2 đáp án đã lưu`; `[x]` đúng câu 1, 2; đồng hồ tiếp tục đếm, **không** reset về 30:00 |
| 2.16 | Mở database `ExamDB` bằng SSMS, bảng `answers` | Có dòng câu 3 với `selected_option_id = NULL` (đã bỏ chọn); `event_logs` có đủ các sự kiện trên |

Kết quả chạy thử tự động (máy phát triển): 50 thí sinh đăng nhập + vào phòng + trả lời 10 câu đồng thời → 50/50 nhận đề, 500/500 ACK, 0 lỗi, ~2,2 giây.

## Giai đoạn 3 — Đếm giờ, xáo đề, chấm điểm, nộp bài

Chạy unit test: `mvn -pl exam_server -am test` → `GradingAndShuffleTest` (4 test) pass.

Dùng lại 4 cửa sổ S, G, A, B như GĐ 2 (xóa database `ExamDB` để làm lại từ đầu).

| # | Cửa sổ: lệnh | Kết quả mong đợi |
|---|---|---|
| 3.1 | G: `login admin <ADMIN_PASSWORD>`, `create P102 2 5 1 0 Kiểm tra nhanh` | `✓ Kỳ thi 2: DRAFT` (2 phút, 5 câu, xáo đề, **không** cho vào muộn) |
| 3.2 | G: `create P102 5 5 1 1 Trùng` | `✗ [VALIDATION_FAILED] Mã phòng P102 đã được dùng` |
| 3.3 | G: `create P103 5 99 1 1 Quá nhiều` | `✗ [VALIDATION_FAILED] Ngân hàng chỉ có 10 câu` |
| 3.4 | G: `open 2`; A: `login SV001 123456`, `join P102`; B: `login SV002 123456`, `join P102` | A, B đang chờ |
| 3.5 | G: `start 2`; A và B: `q 1` | **Câu 1 của A và B khác nhau**, hoặc cùng câu nhưng thứ tự A/B/C/D khác nhau |
| 3.6 | C (cửa sổ thứ 5): `login SV003 123456`, `join P102` | `✗ [LATE_JOIN_DENIED]` |
| 3.7 | A: trả lời vài câu, `submit` → `n` | `Đã hủy nộp bài.` |
| 3.8 | A: `submit` → `y` | `✓ Đã nộp bài: đúng x/5 câu – điểm y` |
| 3.9 | A: `a 1 A` | `✗ [ALREADY_SUBMITTED]` |
| 3.10 | G: `extend 2 1` | G: giờ kết thúc lùi 1 phút; B lập tức thấy `⏰ Giám thị đã gia hạn thời gian. Còn lại ...` |
| 3.11 | B: trả lời vài câu rồi **chờ hết giờ**, không nộp | B: `⏰ HẾT GIỜ LÀM BÀI` rồi `✓ Hệ thống đã tự nộp bài: ...` |
| 3.12 | G: `results 2` | A: `SUBMITTED`, B: `AUTO_SUBMITTED`, có điểm |
| 3.13 | Tạo kỳ thi khác, cho 2 thí sinh làm, G: `end <id>` trước khi hết giờ | Thí sinh: `GIÁM THỊ ĐÃ KẾT THÚC KỲ THI` + tự nộp; G gõ `end <id>` lần 2 → `INVALID_STATE` |
| 3.14 | Kiểm tra chấm đúng khi xáo: trong DB Browser, với 1 attempt, đếm số dòng `answers` có `selected_option_id` trỏ tới `question_options.is_correct = 1` | Bằng `attempts.correct_count`; `score = đúng × 10 / tổng` |

Kết quả chạy thử tự động (máy phát triển), 50 thí sinh trong 1 kỳ thi 1 phút:
- 50/50 thí sinh có thứ tự câu khác nhau, cùng một bộ câu hỏi.
- 24 thí sinh bấm nộp trong khoảng ±40 ms quanh giờ kết thúc, 25 thí sinh để tự nộp → **mỗi thí sinh nhận đúng một SUBMIT_OK** (7 nộp tay thành công, 43 tự nộp), không bài nào bị chấm 2 lần.
- Tính lại điểm của 52 bài bằng một script độc lập từ CSDL → khớp 100%.

## Giai đoạn 4 — Heartbeat, kết nối lại, khôi phục, ngoại lệ

Chuẩn bị: server + giám thị (G) + 2 thí sinh (A, B). G: `create R4 10 10 1 1 Thi GĐ4`, `open <id>`, `monitor <id>`; A, B: login + `join R4`; G: `start <id>`.
Giám thị để cửa sổ `monitor` mở suốt bài kiểm thử để quan sát cột **Mạng**, **Đã làm**, **Mất T.Đ**.

| # | Thao tác | Kết quả mong đợi |
|---|---|---|
| 4.1 | Để yên G và A khoảng 1 phút | Không ai bị ngắt (client tự gửi PING mỗi 5 giây) |
| 4.2 | A: `a 1 B`, `a 2 C`, `f 2`, `focus off`, `focus on` | G thấy dòng `↻ SV001 ... 2/10  1  1` trong vòng 1 giây |
| 4.3 | **Rút dây mạng / tắt Wi-Fi máy A** (chạy 2 máy trong LAN), rồi A: `a 3 D`, `a 4 A` | A: `~ Đang mất kết nối: đã ghi nhận tạm...`; `list` hiện `[~]` ở câu 3, 4 |
| 4.4 | Chờ ~15-20 giây | A: `… Mất kết nối ... Đang tự kết nối lại`; S ghi `KICKED ... HEARTBEAT_TIMEOUT`; G thấy SV001 `OFFLINE` |
| 4.5 | Cắm lại mạng | A: `KHÔI PHỤC BÀI LÀM ...`, `✓ Đã kết nối lại, gửi lại 2 đáp án chưa lưu`; `list`: câu 1-4 `[x]`, câu 2 có `F`; đồng hồ tiếp tục đếm, không reset; G thấy SV001 `online`, `4/10` |
| 4.6 | **Tắt hẳn cửa sổ A** (bấm X), mở lại A: `login SV001 123456` | Nếu bị `ALREADY_LOGGED_IN`: chờ ≤ 15 giây rồi thử lại (server chưa phát hiện phiên cũ chết). Sau đó `join R4` → khôi phục đúng bài |
| 4.7 | Máy khác đăng nhập SV001 trong khi A đang online | `ALREADY_LOGGED_IN` (một tài khoản – một phiên) |
| 4.8 | **Tắt server đột ngột** (Ctrl+C hoặc tắt cửa sổ S) khi A, B đang làm bài | A, B: `Đang tự kết nối lại...`, vẫn chọn đáp án được (`[~]`) |
| 4.9 | Chạy lại server sau ~30 giây | S in `SERVER_RECOVERY ... đang thi, còn N giây`; A, B tự vào lại, đáp án và câu đánh dấu đầy đủ, đáp án chọn lúc server tắt được gửi lại; **mốc kết thúc không đổi** (thời gian server tắt vẫn bị tính) |
| 4.10 | Tạo kỳ thi 1 phút, cho C vào làm, tắt server, chờ > 1 phút, bật lại | S: `SERVER_RECOVERY ... đã quá giờ khi server tắt -> kết thúc và tự nộp`; C vào lại nhận `ALREADY_SUBMITTED ... (điểm x)`; `results <id>` có `AUTO_SUBMITTED` |
| 4.11 | Sau khi server khởi động lại, G: `monitor <id>` | Thấy đủ thí sinh kể cả người chưa vào lại (`OFFLINE`); cột Mất T.Đ giữ nguyên số cũ |
| 4.12 | A: `quit` (đăng xuất) | Không tự kết nối lại; S ghi `LOGOUT` |

Kết quả chạy thử tự động (proxy TCP giả lập rút dây: nuốt dữ liệu, không báo lỗi TCP; server bị `kill -9`):
- Client phát hiện mất kết nối sau ~15,7 giây; server đá phiên cũ (HEARTBEAT_TIMEOUT), giám thị thấy OFFLINE.
- Cắm lại: vào lại sau 2 giây, gửi lại 2 đáp án chọn lúc mất mạng, thứ tự đề / câu đánh dấu / thời gian giữ nguyên.
- `kill -9` server ~70 giây: 2 thí sinh tự vào lại khi server bật, khôi phục đủ đáp án; kỳ thi 1 phút hết giờ trong lúc tắt được tự nộp ngay khi khởi động.
- Chạy lại bài thử GĐ 3 (50 thí sinh) sau khi thêm heartbeat: vẫn đạt toàn bộ.

## Giai đoạn 5 — Giao diện JavaFX, ngân hàng câu hỏi, CSV, TLS

Unit test: `mvn test` → `JsonCodecTest`, `CsvTest` (2), `GradingAndShuffleTest` (4) pass.
Chuẩn bị TLS: `cd scripts && ./gen_cert.sh 127.0.0.1` rồi chép `client_truststore.p12` và `client.properties` (từ `client.properties.example`, đặt `server.host=localhost`) vào thư mục chạy client/giám thị.

| # | Thao tác | Kết quả mong đợi |
|---|---|---|
| 5.1 | Chạy server có `--tls server.p12 changeit` | Dòng khởi động có `MÃ HÓA TLS` |
| 5.2 | Mở giám thị (`exam_admin.jar`) | Màn hình đăng nhập hiện "🔒 Kết nối được mã hóa TLS"; đăng nhập `admin/<ADMIN_PASSWORD>` vào được 4 tab |
| 5.3 | Chạy client **không** có truststore vào server TLS | Báo lỗi "server có bật TLS mà client chưa cấu hình?"; server ghi `TLS_REJECTED` |
| 5.4 | Tạo chứng chỉ khác (`gen_cert.sh` ở thư mục khác), dùng truststore đó | Client báo lỗi chứng chỉ (`PKIX path validation failed`), không kết nối được |
| 5.5 | Tab **Ngân hàng câu hỏi** → *Nhập CSV...* → `questions_sample.csv` | Hộp thoại: "Đã nhập 5 câu hỏi"; bảng có câu nhiều dòng, câu 2 phương án |
| 5.6 | *+ Thêm*: để trống nội dung / chỉ 1 phương án / không chọn đáp án đúng | Hộp thoại báo lỗi tại chỗ, không đóng |
| 5.7 | Chọn 1 câu → *Sửa* (hoặc nhấp đúp) → đổi nội dung → OK; *Xóa* một câu | Thanh trạng thái "Đã sửa/Đã xóa câu hỏi #..."; bảng cập nhật |
| 5.8 | Tab **Kỳ thi** → *+ Tạo kỳ thi* (phòng P501, 10 phút, 8 câu) → *Mở phòng* | Nút bật/tắt đúng theo trạng thái (Nháp → Đang mở phòng) |
| 5.9 | Mở 2–3 cửa sổ thí sinh, đăng nhập SV001, SV002... phòng P501 | Màn hình chờ "Đang chờ giám thị bắt đầu"; *Theo dõi* hiện các thí sinh Online, Đang chờ |
| 5.10 | Giám thị *▶ Bắt đầu* | Thí sinh vào màn hình làm bài; đồng hồ đếm theo server |
| 5.11 | Thí sinh: chọn đáp án, đổi đáp án, ⚑ đánh dấu, ← → chuyển câu, phím A–D | Ô số câu: xanh = đã lưu, vàng = đang lưu, viền cam = đánh dấu; tab Theo dõi cập nhật trong ~1 giây |
| 5.12 | Thí sinh chuyển sang cửa sổ khác (Alt+Tab) rồi quay lại | Tab Theo dõi: cột "Mất tiêu điểm" tăng, dòng tô cam; server log `FOCUS_LOST` |
| 5.13 | Rút dây mạng máy thí sinh, tiếp tục chọn vài câu | Thanh trên: "● Mất kết nối – đang kết nối lại..."; ô câu vàng; cắm lại → "✓ Đã kết nối lại, đã gửi N đáp án chưa lưu" |
| 5.14 | Đóng hẳn 1 cửa sổ thí sinh | Hỏi xác nhận; sau khi đóng, tab Theo dõi: dòng đỏ "○ Offline" (≤ 15 giây) |
| 5.15 | Giám thị *Gia hạn...* 5 phút | Thí sinh thấy thông báo gia hạn, đồng hồ tăng 5 phút |
| 5.16 | Thí sinh *Nộp bài* | Hộp xác nhận nêu số câu chưa làm / đang đánh dấu; sau khi nộp hiện điểm |
| 5.17 | Giám thị *Kết thúc sớm* | Thí sinh còn lại: "Giám thị đã kết thúc kỳ thi" → màn hình điểm "Hệ thống đã tự động nộp bài" |
| 5.18 | Tab **Bảng điểm** → *Xuất CSV...* | File mở bằng Excel hiển thị đúng tiếng Việt; có STT, Mã SV, Họ tên, Lớp, Trạng thái, Số câu đúng, Tổng, Điểm, Thời gian nộp |
| 5.19 | (Tùy chọn) Bắt gói bằng Wireshark trên cổng 5555 khi đăng nhập | Không TLS: thấy nguyên văn mật khẩu trong JSON; có TLS: chỉ thấy "TLSv1.3 Application Data" |

Kết quả chạy thử tự động (màn hình ảo Xvfb, server bật TLS, 1 giao diện thí sinh + 6 thí sinh tự động + giao diện giám thị):
toàn bộ luồng 5.2–5.18 chạy đúng, ảnh chụp từng màn hình khớp mong đợi; bảng điểm xuất 7 dòng.
50 thí sinh đồng thời qua TLS: kết nối + đăng nhập + vào phòng 2,3 giây, 500/500 đáp án được xác nhận trong ~1 giây, 50/50 nộp bài.
Bắt gói qua proxy: không TLS lộ `admin123`, `123456`; có TLS không tìm thấy chuỗi nào. Chạy lại bài thử GĐ 3 và GĐ 4: đạt toàn bộ.

## Chuyển sang SQL Server (sau GĐ 5)

| # | Thao tác | Kết quả mong đợi |
|---|---|---|
| S.1 | Cấu hình `server.properties` đúng tài khoản SQL Server, chạy server lần đầu | In `Đã tạo database ExamDB`, `Đã tạo các bảng từ schema.sql`, `Đã tạo dữ liệu mẫu`; SSMS thấy 9 bảng |
| S.2 | Chạy lại server | Không tạo lại bảng, dữ liệu cũ còn nguyên |
| S.3 | Sai mật khẩu SQL Server / tắt dịch vụ SQL Server rồi chạy server | Server báo `Không kết nối được CSDL ...` kèm gợi ý kiểm tra và thoát |
| S.4 | Trong SSMS: `SELECT full_name FROM students WHERE student_code = 'sv001'` | Tìm thấy (collation `Vietnamese_CI_AS` không phân biệt hoa thường); tên tiếng Việt hiển thị đúng |
| S.5 | Làm lại các kịch bản GĐ 2–5 trên SQL Server | Kết quả như cũ |
| S.6 | `docker compose up -d --build`, đợi `docker compose ps` báo `db` healthy | Server thi chạy, máy khác kết nối được cổng 5555 |

Kết quả kiểm tra của người phát triển (không có SQL Server thật trong môi trường build):
cú pháp T-SQL của `schema.sql` (11 câu lệnh) và 51 câu SQL trong mã nguồn được phân tích đạt bằng sqlglot (dialect T-SQL);
chạy toàn bộ bài thử GĐ 3 (50 thí sinh) và GĐ 4 (rút mạng, kill server, khôi phục) trên H2 chế độ `MODE=MSSQLServer`: đạt hết,
điểm 52 bài khớp 100% khi tính lại độc lập. **Cần chạy S.1–S.6 trên SQL Server thật.**

## Giai đoạn 6 – Phân quyền theo cổng, kỳ thi/phòng thi, Docker

Chuẩn bị: `start.bat` (SEED_DEMO=true), có sẵn `admin`, `giamthi1`, `SV001..SV060`, phòng `P101`.

| # | Thao tác | Kết quả mong đợi |
|---|---|---|
| 6.1 | Đăng nhập `admin` ở cổng 1702 (chọn "Giám thị") | Từ chối `FORBIDDEN` |
| 6.2 | Đăng nhập `SV001` ở cổng 2203 / 1702 | Từ chối `FORBIDDEN`; sai mật khẩu 5 lần → `TOO_MANY_ATTEMPTS`, phải chờ 1 phút |
| 6.3 | Quản trị: *+ Kỳ thi* "Cuối kỳ", *+ Phòng thi* P201 và P202 | Hai phòng hiện trong tab, cột Kỳ thi = "Cuối kỳ" |
| 6.4 | Tab *Tài khoản*: tạo giám thị `gt2`; nhập `students_sample.csv` | Danh sách có SV101–SV103; hiện bảng mật khẩu server vừa sinh |
| 6.5 | Tab *Phân công*: P201 → `giamthi1`; P202 → `gt2`; thêm SV101, SV102 vào P201, SV103 vào P202 | Hiện đúng giám thị/thí sinh của từng phòng |
| 6.6 | Giám thị `giamthi1` (cổng 1702) | Chỉ thấy P101 và P201; **không có** tab Ngân hàng câu hỏi/Tài khoản/Phân công; gửi thủ công `MONITOR_SUBSCRIBE` phòng P202 → `NOT_ASSIGNED` |
| 6.7 | SV103 nhập mã phòng P201 | `NOT_ASSIGNED` (chỉ vào được P202) |
| 6.8 | Mở và bắt đầu P201 bằng `giamthi1`; chưa bắt đầu P202 | P201 đang thi, P202 vẫn chờ (độc lập) |
| 6.9 | SV101 đang thi, Alt+Tab sang ứng dụng khác rồi quay lại | Màn hình đỏ "CẢNH BÁO" phủ bài thi; giám thị thấy dòng "Rời khỏi màn hình làm bài (lần 1)" ở cột thông báo và cột "Mất tiêu điểm" tăng |
| 6.10 | SV101 nộp bài | Màn hình điểm: điểm, số câu đúng/sai/chưa làm, bảng từng câu; đáp án đúng ghi "Hiện khi phòng thi kết thúc" |
| 6.11 | Giám thị kết thúc phòng, SV101 bấm *Cập nhật* | Hiện cột đáp án đúng |
| 6.12 | Quản trị: *Nhập từ file...* chọn `questions_sample.txt` (rồi thử một file .docx/.pdf cùng mẫu) | Hộp xem trước "Nhận dạng được 3 câu"; sau khi đồng ý, 3 câu vào ngân hàng |
| 6.13 | `docker compose down` rồi `up` lại | Dữ liệu còn nguyên (volume), không tạo trùng dữ liệu mẫu |
| 6.14 | Đặt `fullchain.pem`/`privkey.pem` vào `certs/`, chạy lại; client `tls.enabled=true` dùng tên miền | Màn hình đăng nhập hiện "🔒 Kết nối được mã hóa TLS" |

## 7. Trước buổi thi thật đầu tiên
| # | Việc | Kết quả mong đợi |
|---|---|---|
| 7.1 | `mvn test` với `TEST_DB_URL` trỏ tới SQL Server thật | Đạt toàn bộ |
| 7.2 | `start.bat` trên máy server, mở `https://<tên miền>/` ở máy thí sinh | Trang mở được, `docker compose ps` hiện `healthy` |
| 7.3 | Chạy `scripts/backup`, rồi khôi phục thử trên **máy khác** | Dữ liệu đủ |
| 7.4 | Thi thử một phòng có camera và toàn màn hình với đúng loại máy sẽ dùng | Giám thị thấy hình; thoát toàn màn hình thì đề bị che |
| 7.5 | Đang thi thử: rút mạng một máy, rồi `docker compose restart exam_server` | Đáp án còn đủ, thí sinh tự vào lại |
