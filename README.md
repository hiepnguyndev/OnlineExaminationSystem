# Online Examination System – Hệ thống thi trắc nghiệm trực tuyến qua mạng LAN

Đồ án môn Lập trình mạng – mô hình client-server, TCP Socket + JSON (mỗi thông điệp một dòng), Java 17,
server đa luồng (`ExecutorService`), **SQL Server** (JDBC), giao diện JavaFX, mã hóa TLS (tùy chọn), đóng gói Docker.

## 0. Ba loại client – ba cổng – ba tên miền

| Vai trò | Cổng | Tên miền (trỏ về IP LAN của máy chạy server) | Làm được gì |
|---|---|---|---|
| **Quản trị** | 2203 | `admin.ngdhiep-fithau.id.vn` | Tạo kỳ thi và phòng thi; tạo tài khoản giám thị và thí sinh (từng người hoặc nhập CSV); phân giám thị + thí sinh vào từng phòng; quản lý ngân hàng câu hỏi (nhập tay, CSV, Word, PDF, TXT); xem toàn bộ phòng |
| **Giám thị** | 1702 | `proctor.ngdhiep-fithau.id.vn` | Chỉ thấy và điều khiển **phòng được phân công**: mở phòng, bắt đầu (độc lập từng phòng), gia hạn, kết thúc sớm, theo dõi thí sinh (thông tin, tiến độ, số lần vi phạm, điểm), cột thông báo vi phạm, bảng điểm. **Không** xem được ngân hàng câu hỏi |
| **Thí sinh** | 2009 | `student.ngdhiep-fithau.id.vn` | Chỉ vào được **phòng đã được phân**; làm bài; rời cửa sổ thi sẽ hiện màn hình cảnh báo và giám thị nhận thông báo; nộp xong xem điểm, số câu đúng/sai và từng câu (đáp án đúng hiện khi phòng thi kết thúc) |

Một tài khoản chỉ đăng nhập được ở đúng cổng của vai trò đó. Không có "siêu quản trị": quản trị là một vai trò ngang hàng, tách khỏi giám thị.
Một **kỳ thi** gồm nhiều **phòng thi**; mỗi phòng có giám thị riêng, danh sách thí sinh riêng, giờ bắt đầu riêng và đề xáo riêng.

## 1. Cấu trúc

```
exam_system/
├── pom.xml                       # POM cha, quản lý phiên bản thư viện
├── exam_common/                  # dùng chung: giao thức, DTO, LineConnection/NetClient, TLS, CSV, đọc Word/văn bản câu hỏi
├── exam_server/                  # 3 ServerSocket (mỗi vai trò một cổng), phòng thi, phân quyền, chấm điểm, SQL Server
│   └── src/main/resources/db/schema.sql
├── exam_client/                  # thí sinh: JavaFX (ui/ClientApp) + CLI kiểm thử (ClientMain)
├── exam_admin/                   # quản trị + giám thị: JavaFX (ui/AdminApp, hiện tab theo vai trò) + CLI (AdminMain)
├── docker/entrypoint.sh          # nạp chứng chỉ (nếu có) rồi chạy server
├── certs/                        # (tùy chọn) fullchain.pem + privkey.pem để bật TLS trong Docker
├── Dockerfile, compose.yml, start.bat, start.sh, stop.bat, .env.example
├── scripts/backup.sh|.bat        # sao lưu CSDL (giữ 14 bản), scripts/restore.sh khôi phục
├── scripts/gen_cert.sh|.bat      # tạo chứng chỉ TLS tự ký (có sẵn 3 tên miền)
├── server.properties.example     # cấu hình khi chạy server KHÔNG dùng Docker
├── client.properties.example     # cấu hình địa chỉ server + TLS cho máy client
├── questions_sample.csv          # file mẫu nhập câu hỏi
├── students_sample.csv           # file mẫu nhập danh sách thí sinh
├── questions_sample.txt          # file mẫu câu hỏi dạng văn bản (cũng là mẫu cho Word/PDF)
└── docs/                         # protocol.md, class_diagram.md, test_plan.md
```

## 2. Yêu cầu
- Máy server: **Docker Desktop** (khuyến nghị) – không cần cài SQL Server, JDK hay Maven. Hoặc JDK 17 + Maven + SQL Server tự cài.
- Máy quản trị / giám thị / thí sinh: JDK 17+ để chạy file jar JavaFX (hoặc build sẵn bằng Maven trên chính hệ điều hành đó).
- Tất cả máy cùng mạng LAN với máy server.

## 3. Chạy server bằng Docker (không cần gõ lệnh)
1. Cài và mở Docker Desktop.
2. **Windows: nhấp đúp `start.bat`** (Linux/macOS: `./start.sh`). Lần đầu script tự tạo file `.env` với mật khẩu ngẫu nhiên và in ra mật khẩu `admin`.
3. Script dừng lại nếu chưa có chứng chỉ TLS. Chọn một trong ba cách rồi chạy lại:
   - **Thi thật:** đặt chứng chỉ vào `certs/` (mục 3.2). Cần HTTPS thì mới dùng được camera.
   - **Chỉ trong LAN tin cậy:** đặt `ALLOW_PLAINTEXT=true` và `WEB_HOST_PORT=80` trong `.env`.
   - **Chạy thử:** đặt `SEED_DEMO=true` và `WEB_HOST_PORT=80` để có sẵn dữ liệu mẫu.
4. Chờ vài phút ở lần đầu (tải SQL Server ~1,5 GB và build server). Mở tường lửa cho cổng web và 3 cổng TCP **2203, 1702, 2009** (mạng riêng). Tắt: `stop.bat`.

Server **từ chối khởi động** khi còn dùng mật khẩu mặc định của bản cũ, mật khẩu admin ngắn hơn 8 ký tự, hoặc không có TLS mà chưa đặt `ALLOW_PLAINTEXT=true`. Lý do được in trong log.

Dữ liệu nằm trong volume `mssql-data` (giữ lại khi tắt); xóa sạch để làm lại: `docker compose down -v`. Xem log: `docker compose logs -f exam_server`.

### 3.0. Sao lưu, khôi phục, nâng cấp
- **Sao lưu:** `scripts/backup.sh` (Windows: `scripts\backup.bat`) ghi vào `backups/`, kiểm tra bản sao rồi giữ 14 bản mới nhất. Nên đặt lịch hằng ngày, chạy thêm một lần ngay trước và sau buổi thi, và chép một bản sang máy khác.
- **Khôi phục:** `scripts/restore.sh backups/<file>.bak` (Windows: chạy bằng Git Bash). Lệnh này ghi đè dữ liệu hiện tại.
- **Kiểm tra server còn sống:** `/health` trả 200 khi cả server và CSDL đều phản hồi; `docker compose ps` hiện trạng thái `healthy`.

**Nâng cấp từ bản cũ** (đã có dữ liệu, mật khẩu `sa` là `Exam@12345`):
1. Khi container cũ còn chạy, đổi mật khẩu `sa` (tự nghĩ mật khẩu mới, đủ chữ hoa, chữ thường, số):
   ```
   docker exec -it exam_sqlserver /opt/mssql-tools18/bin/sqlcmd -S localhost -U sa -P "Exam@12345" -C -Q "ALTER LOGIN sa WITH PASSWORD = N'<mật khẩu mới>'"
   ```
2. Chép `.env.example` thành `.env` (hoặc sửa `.env` đang có): điền `MSSQL_SA_PASSWORD` là mật khẩu vừa đổi và `ADMIN_PASSWORD` mới.
3. Chạy `start.bat` / `start.sh`. Các cột mới được thêm tự động, dữ liệu cũ giữ nguyên; mật khẩu của `admin` luôn được đặt theo `ADMIN_PASSWORD` mỗi lần khởi động.
4. Chạy sao lưu một lần.
5. Trang quản trị, tab *Tài khoản*: chọn các thí sinh từng dùng mật khẩu mặc định `HAU@123` (và tài khoản mẫu `giamthi1`, `SV001`… nếu có) rồi bấm **Cấp lại mật khẩu** hoặc **Khóa**.

### 3.1. Tên miền cho từng loại client
Máy server nằm trong LAN nên **bản ghi DNS trỏ về IP LAN** của máy server (vd. `192.168.1.10`):

| Loại | Tên | Giá trị |
|---|---|---|
| A | `admin.ngdhiep-fithau.id.vn` | `192.168.1.10` |
| A | `proctor.ngdhiep-fithau.id.vn` | `192.168.1.10` |
| A | `student.ngdhiep-fithau.id.vn` | `192.168.1.10` |

(Đặt IP LAN tĩnh / giữ chỗ DHCP cho laptop server. Một số router chặn phân giải tên miền công khai ra IP riêng – "DNS rebind protection";
nếu máy client không phân giải được, thêm 3 dòng vào file `hosts` của máy client hoặc tắt tính năng đó.)
Chưa muốn dùng DNS: đặt `server.host=<IP LAN>` trong `client.properties` (xem `client.properties.example`).

### 3.2. Bật TLS (tùy chọn)
- **Chứng chỉ thật (Let's Encrypt):** vì server không mở ra Internet, dùng thử thách **DNS-01** để xin một chứng chỉ cho cả ba tên miền
  (hoặc wildcard `*.ngdhiep-fithau.id.vn`), ví dụ `certbot certonly --manual --preferred-challenges dns -d "*.ngdhiep-fithau.id.vn"`.
  Chép `fullchain.pem` và `privkey.pem` vào thư mục `certs/`, chạy lại `start.bat` – server tự bật TLS cho cả 3 cổng.
  Trên client đặt `tls.enabled=true` và **dùng tên miền** (không dùng IP) trong `client.properties`. Chứng chỉ hết hạn sau 90 ngày, cần xin lại.
- **Chứng chỉ tự ký:** `scripts/gen_cert.sh 192.168.1.10` → `server.p12` (chép vào `certs/`) và `client_truststore.p12` (chép cho mọi client, đặt `tls.truststore=` trong `client.properties`).
- Không có file trong `certs/` thì phải đặt `ALLOW_PLAINTEXT=true` server mới chạy (chấp nhận được trong mạng LAN phòng thi riêng, không có camera).

## 4. Chạy ứng dụng client
Build một lần: `mvn clean package` (cần JDK 17 + Maven). Kết quả: `exam_admin/target/exam_admin.jar`, `exam_client/target/exam_client.jar`
(jar kèm JavaFX của hệ điều hành đang build – build trên Windows để chạy ở máy Windows).
```bash
java -jar exam_admin/target/exam_admin.jar     # quản trị / giám thị: chọn vai trò ở màn hình đăng nhập
java -jar exam_client/target/exam_client.jar   # thí sinh
```
Mặc định mỗi vai trò kết nối tới tên miền + cổng ở bảng mục 0; đổi trong `client.properties` hoặc ngay trên màn hình đăng nhập.
Khi phát triển: `mvn -pl exam_admin javafx:run`, `mvn -pl exam_client javafx:run`.

### 4.1. Thi và quản lý bằng trình duyệt (không cần cài gì)
Ngoài ứng dụng JavaFX, cả ba vai trò đều dùng được **trình duyệt**: vào địa chỉ web của server rồi đăng nhập như bình thường.
| Vai trò | Địa chỉ | WebSocket |
|---|---|---|
| Thí sinh | `http://student.ngdhiep-fithau.id.vn[:cổng]` (hoặc `http://<IP server>[:cổng]/`) | `/ws/student` |
| Giám thị | `http://proctor.ngdhiep-fithau.id.vn[:cổng]` (hoặc `http://<IP server>[:cổng]/proctor`) | `/ws/proctor` |
| Quản trị | `http://admin.ngdhiep-fithau.id.vn[:cổng]` (hoặc `http://<IP server>[:cổng]/admin`) | `/ws/admin` |

Địa chỉ gốc `/` tự chọn trang theo tên miền (`admin.`/`proctor.` → trang quản lý, còn lại → trang thí sinh); đường dẫn `/admin`, `/proctor` luôn mở đúng trang quản lý.
Trang quản trị có đủ chức năng như ứng dụng JavaFX: kỳ thi/phòng thi, tài khoản (giám thị, thí sinh, nhập CSV), phân công, ngân hàng câu hỏi (thêm/sửa/xóa, nhập CSV), theo dõi thời gian thực, bảng điểm (tải Excel). Trang giám thị chỉ có phòng được phân công, theo dõi và bảng điểm.

**Chỉ có trên trang web** (ứng dụng JavaFX chưa có):
- **Toàn màn hình:** trình duyệt không cho trang web tự bật F11, nên thí sinh bấm *Sẵn sàng* ở phòng chờ. Chưa vào hoặc vừa thoát toàn màn hình thì đề bị che, giám thị thấy ngay. iPhone không hỗ trợ toàn màn hình nên chỉ ghi nhận việc rời trang.
- **Mức vi phạm:** *Nhẹ / Vừa / Nặng*, tính từ số lần và tổng thời gian rời màn hình thi, cộng cảnh báo camera (camera tối đa mức *Vừa* vì AI có thể đoán sai).
- **Camera** (bật khi tạo phòng, cần HTTPS): giám thị xem hình trực tiếp, bấm vào để phóng to. AI chạy trên máy thí sinh, báo khi không có mặt, có nhiều người hoặc quay mặt đi quá lâu. Hình không được ghi hay lưu.
- **Cộng giờ riêng, đình chỉ** từng thí sinh; **chấm bù** bài bị kẹt; **tải Excel**; **thống kê** phổ điểm, tỉ lệ đúng và độ phân biệt từng câu (chỉ quản trị).
- **Mỗi thí sinh một đề** (bật khi tạo phòng): cùng số câu và tỉ lệ mức độ, khác câu hỏi. Ngân hàng cần nhiều câu hơn đề, tốt nhất gấp 4 lần.
- **Tài khoản:** đổi mật khẩu, cấp lại mật khẩu hàng loạt (in phiếu hoặc tải CSV), khóa và mở khóa.

Phòng bắt buộc toàn màn hình hoặc camera thì nên yêu cầu thí sinh thi bằng trình duyệt: ứng dụng JavaFX vẫn vào được phòng nhưng không có hai tính năng này (camera hiện *Camera tắt* ở màn hình giám thị).

- Trang web và các WebSocket (`/ws/student`, `/ws/proctor`, `/ws/admin`) dùng chung **một cổng web**: mặc định ngoài máy là **80** (`WEB_HOST_PORT` trong `.env`), trong container là 8080 (`WEB_PORT`).
  Nếu cổng 80 đã bị chương trình khác chiếm, đặt `WEB_HOST_PORT=8080` trong `.env` rồi vào `http://<IP server>:8080`.
- Cần mở thêm cổng web này trên tường lửa của máy server (cùng cách với 2203/1702/2009).
- Mỗi WebSocket gắn với một vai trò: đăng nhập sai vai trò bị từ chối `FORBIDDEN`, giống cổng TCP. Ứng dụng JavaFX vẫn dùng được song song qua cổng 2203/1702/2009.
- Cổng web nên chỉ mở cho mạng tin cậy (Radmin/LAN) vì trang quản trị cũng nằm trên cổng này.
- Trình duyệt dùng đúng giao thức JSON của mục protocol (mỗi frame WebSocket = một thông điệp), nên đăng nhập, phân quyền, đồng hồ, tự lưu đáp án,
  tự nộp khi hết giờ, cảnh báo rời tab và kết nối lại sau khi rớt mạng hoạt động như ứng dụng JavaFX.
- **HTTPS:** khi có chứng chỉ trong `certs/` (xem dưới), cổng web tự chuyển sang **HTTPS/WSS** (TLS 1.2/1.3), dùng chung khóa với 3 cổng TCP. Không có chứng chỉ thì chạy HTTP như cũ.
  Lưu ý: bật TLS là bật cho **cả 4 cổng**, nên ứng dụng JavaFX phải cấu hình `tls.enabled=true` và kết nối bằng tên miền.
  Muốn gõ `https://student.ngdhiep-fithau.id.vn` không có `:cổng` thì đặt `WEB_HOST_PORT=443` (cổng 443 trên máy phải trống).

**Xin chứng chỉ Let's Encrypt (DNS-01, hợp với IP Radmin riêng vì không cần mở cổng ra internet):**
1. Cloudflare → My Profile → API Tokens → tạo token quyền `Zone.DNS:Edit` cho zone `ngdhiep-fithau.id.vn`. Chỉ lưu token trên máy bạn, không đưa vào git.
2. Chạy certbot (hoặc acme.sh) với plugin Cloudflare, ví dụ:
   ```
   docker run --rm -v "%cd%\certs:/out" -v "%cd%\cloudflare.ini:/cf.ini:ro" certbot/dns-cloudflare certonly ^
     --dns-cloudflare --dns-cloudflare-credentials /cf.ini ^
     -d student.ngdhiep-fithau.id.vn -d admin.ngdhiep-fithau.id.vn -d proctor.ngdhiep-fithau.id.vn ^
     --config-dir /out/le --work-dir /tmp --logs-dir /tmp --agree-tos -m <email của bạn>
   ```
   (`cloudflare.ini` chứa một dòng `dns_cloudflare_api_token = <token>`; đã nằm ngoài thư mục được gắn vào container.)
3. Chép `certs\le\live\student.ngdhiep-fithau.id.vn\fullchain.pem` và `privkey.pem` ra thẳng `certs\`, rồi `docker compose up -d --build`. Chứng chỉ hết hạn sau 90 ngày: lặp lại bước 2–3 (có thể đặt lịch).

### 4.2. Thí sinh và giám thị truy cập từ Internet (Cloudflare Tunnel)
`student.` và `proctor.ngdhiep-fithau.id.vn` trỏ vào tunnel `online-exam`, nên máy nào có Internet chỉ cần mở trình duyệt vào `https://<tên miền>`.
- Cấu hình: [cloudflared/config.yml](cloudflared/config.yml) (chỉ cho đường dẫn của thí sinh và giám thị; trang quản trị không ra Internet).
- Bật: `.env` có `COMPOSE_PROFILES=tunnel` và `TUNNEL_ID=...`, `cloudflared/credentials.json` có trên máy server; chạy `start.bat` như bình thường.
- Ứng dụng JavaFX của thí sinh/giám thị **không** đi qua tunnel được (tunnel chỉ chuyển trang web), nên các mục 3.1 và 4 về hai tên miền này không còn áp dụng khi đang dùng tunnel.
- Trang đăng nhập mở công khai. Sai mật khẩu 5 lần (cùng tài khoản, cùng IP) thì phải chờ 1 phút, tái phạm chờ lâu gấp đôi, tối đa 15 phút.

- Chạy không Docker: `--web-port N` / `port.web=N` trong `server.properties` (0 = tắt).

### Chạy server không dùng Docker
Chép `server.properties.example` thành `server.properties`, sửa `db.url/db.user/db.password`, rồi `java -jar exam_server/target/exam_server.jar`.
Tham số: `--admin-port --proctor-port --student-port --db-url --db-user --db-pass --tls <p12> <mật khẩu>`.
Server tự tạo database `ExamDB` (tài khoản cần quyền `CREATE DATABASE`, hoặc tạo sẵn bằng SSMS), các bảng và nâng cấp lược đồ cũ.

### Tài khoản mẫu (chỉ khi `SEED_DEMO=true` và CSDL còn trống)
| Vai trò | Cổng | Tài khoản | Mật khẩu |
|---|---|---|---|
| Quản trị | 2203 | `admin` | `ADMIN_PASSWORD` trong `.env` |
| Giám thị | 1702 | `giamthi1` | `123456` |
| Thí sinh | 2009 | `SV001` … `SV060` | `123456` |

Kèm kỳ thi mẫu, phòng `P101` (giám thị `giamthi1` + 60 thí sinh đã được phân) và 10 câu hỏi. Với `SEED_DEMO=false` chỉ có tài khoản `admin`.

## 5. Quy trình một buổi thi
### Trên trang web (cách dùng chính)
**Quản trị (`/admin`):**
1. Tab *Tài khoản*: *+ Thêm giám thị*, *+ Thêm thí sinh* hoặc *Nhập từ CSV* (`students_sample.csv`). In phiếu hoặc tải CSV mật khẩu ngay vì chỉ hiện một lần.
2. Tab *Câu hỏi*: *+ Thêm câu hỏi* hoặc *Nhập từ file* (CSV, Word, PDF, TXT).
3. Tab *Phòng thi*: *+ Tạo kỳ thi*, rồi *+ Tạo phòng thi* (số câu, thời gian, toàn màn hình, camera).
4. Tab *Phân công*: chọn phòng ở góc phải, đánh dấu giám thị rồi *Lưu giám thị*, sau đó *Chọn file danh sách* để thêm thí sinh.

**Giám thị (`/proctor`):** tab *Phòng thi* → *Mở phòng* → đợi thí sinh vào → *Bắt đầu thi* → *Theo dõi*.
Trang theo dõi chuyển giữa *Danh sách* và *Camera*, lọc theo *Đang làm / Có vi phạm / Mất kết nối / Đã nộp*; cột cảnh báo luôn ở bên phải.
*Gia hạn* và *Kết thúc* cả phòng nằm ở tab *Phòng thi*; *Cộng giờ* và *Đình chỉ* từng em nằm ở trang theo dõi.

### Trên ứng dụng JavaFX
**Quản trị (cổng 2203):**
1. Tab *Tài khoản*: *+ Tạo giám thị*; *+ Tạo thí sinh* hoặc *Nhập danh sách CSV...* (`students_sample.csv`).
2. Tab *Ngân hàng câu hỏi*: thêm tay hoặc *Nhập từ file...* (CSV / Word / PDF / TXT, có bước xem trước với Word/PDF/TXT).
3. Tab *Kỳ thi & phòng thi*: *+ Kỳ thi*, rồi *+ Phòng thi* cho kỳ thi đó (số câu, thời lượng...; đề rút ngẫu nhiên từ ngân hàng).
4. Tab *Phân công phòng thi*: chọn phòng → *Chọn giám thị...* và *+ Thêm thí sinh...* (theo mã SV hoặc theo lớp).

**Giám thị (cổng 1702)** – chỉ thấy phòng của mình: *Mở phòng* → (thí sinh đăng nhập, vào phòng, chờ) → *▶ Bắt đầu* → *Theo dõi*
(online/offline, tiến độ, số lần mất tiêu điểm, điểm; cột thông báo vi phạm; *Gia hạn*, *Kết thúc sớm*) → *Bảng điểm* → *Xuất CSV...*.
Các phòng của cùng một kỳ thi bắt đầu độc lập, mỗi giám thị bắt đầu phòng của mình.

**Thí sinh (cổng 2009):** đăng nhập (mã SV, mật khẩu, mã phòng) → chờ → làm bài (chọn, đổi đáp án, ⚑ đánh dấu, phím ← → và A–F) →
*Nộp bài* hoặc tự nộp khi hết giờ → màn hình điểm với số câu đúng / sai / chưa làm và bảng từng câu.
Nếu rời khỏi cửa sổ thi (Alt+Tab, mở ứng dụng khác) khi đang làm bài: màn hình cảnh báo đỏ hiện ra và giám thị thấy thông báo ngay.
Đáp án đúng của từng câu chỉ hiện khi cả phòng thi đã kết thúc (để thí sinh nộp sớm không lộ đáp án cho người còn đang làm); bấm *Cập nhật* để tải lại.

### Thêm thí sinh trực tiếp vào CSDL (SQL)
Mật khẩu có thể ghi dạng `plain:<mật khẩu>`; server tự băm lại ở lần đăng nhập đầu tiên.
```sql
INSERT INTO students(student_code, full_name, class_name, password_hash, salt, created_at)
VALUES ('SV100', N'Nguyễn Văn A', N'DHTI15A1', 'plain:123456', '', DATEDIFF_BIG(MILLISECOND, '1970-01-01', SYSUTCDATETIME()));
-- Phân vào phòng (exam_id lấy ở bảng exams):
INSERT INTO room_students(exam_id, student_id) SELECT 1, id FROM students WHERE student_code = 'SV100';
```

### Định dạng file câu hỏi
Cả trang web và ứng dụng quản trị đều nhập được CSV, Word (.docx), PDF và TXT. Trên web: tối đa 100 MB mỗi file, 50.000 câu (20.000 thí sinh) mỗi lần.

`topic` là tên môn / chủ đề. Mức độ (`Dễ`, `Trung bình`, `Khó`) không bắt buộc, bỏ trống = Trung bình. Khi tạo phòng thi, chọn môn trong danh sách và nhập số câu từng mức (hoặc *Chia đều*); bỏ trống = rút ngẫu nhiên không phân mức.

**CSV (UTF-8)**
```
content,topic,A,B,C,D,correct,level
"Cổng mặc định của HTTP là?",HTTP,21,25,80,443,C,Dễ
```
**Word / PDF / TXT** – mỗi câu theo mẫu (xem `questions_sample.txt`); đáp án bằng dòng `Đáp án: B`, hoặc dấu `*` đầu phương án, hoặc `(*)` cuối phương án; tối đa 4 phương án; dòng `Chủ đề: ...` đặt chủ đề, dòng `Mức độ: ...` đặt mức độ (đặt trước Câu 1 = cả file; đặt trong một câu = riêng câu đó):
```
Chủ đề: Mạng máy tính
Câu 1: TCP hoạt động ở tầng nào?
A. Tầng vật lý
B. Tầng giao vận
C. Tầng ứng dụng
D. Tầng liên kết
Đáp án: B
Mức độ: Dễ
```
PDF phải là PDF có lớp chữ (không phải ảnh quét). Dòng/câu không nhận dạng được được bỏ qua và báo lại.

### Định dạng CSV thí sinh
```
student_code,full_name,class_name,password
SV101,Nguyễn Văn A,DHTI15A1,
```
Nên để trống cột `password`: server sinh mật khẩu ngẫu nhiên cho từng thí sinh mới và hiện **một lần** để in phiếu hoặc tải CSV (thí sinh đã có thì giữ mật khẩu cũ). Tự đặt thì cần ít nhất 8 ký tự. Mã SV đã tồn tại sẽ được cập nhật họ tên/lớp.

## 5. Đáp ứng yêu cầu đề bài

| Yêu cầu | Cách làm |
|---|---|
| CSDL | SQL Server qua JDBC (`mssql-jdbc`); pool kết nối tự viết (`ConnectionPool`), `READ_COMMITTED_SNAPSHOT`, tự chạy lại transaction khi deadlock |
| TCP, không framework web | `ServerSocket`/`Socket` (+ `SSLSocket`), JSON một dòng (Gson) – `LineConnection` |
| Đa luồng, an toàn luồng | `ThreadPoolExecutor` mỗi cổng (thí sinh tối đa 300 kết nối), `ScheduledExecutorService` (giờ thi, heartbeat); `ConcurrentHashMap`, `ReentrantLock` cho phòng thi, `synchronized` theo từng bài làm, `UPDATE ... WHERE status='IN_PROGRESS'` |
| ≥ 50 client / phòng | Kiểm thử 50 thí sinh đồng thời (có và không có TLS), 500/500 đáp án được lưu |
| Thời gian do server quản lý | `endsAt` duy nhất trên server; client chỉ hiển thị, bù lệch giờ bằng `serverTime`; `TIME_SYNC` 10 s |
| Không gửi đề trước giờ | Câu hỏi chỉ nạp vào bộ nhớ và gửi khi giám thị bấm Bắt đầu |
| Xáo đề nhưng chấm đúng | Thứ tự riêng từng thí sinh lưu trong `attempts`; chấm theo `optionId` |
| Tự lưu đáp án | Mỗi lần chọn gửi `ANSWER`, so với bản trong bộ nhớ, **chỉ ghi CSDL khi khác**; client giữ đáp án chưa ACK để gửi lại |
| Heartbeat 5 s / timeout 15 s | Client PING 5 s; `HeartbeatMonitor` quét 5 s, ngắt kết nối im lặng > 15 s |
| Vào lại sau rớt mạng | Client tự kết nối lại → đăng nhập → vào phòng → nhận đúng đề, đáp án, câu đánh dấu, giờ còn lại |
| Một tài khoản – một phiên | `SessionManager` dùng `ConcurrentHashMap.putIfAbsent` |
| Mật khẩu băm | PBKDF2-HMAC-SHA256 + salt 16 byte (120.000 vòng; 20.000 với mật khẩu server sinh ngẫu nhiên), so sánh thời gian hằng; mật khẩu băm kiểu cũ tự nâng cấp khi đăng nhập |
| Server khởi động lại | `RecoveryService` dựng lại phòng từ CSDL; kỳ thi đã quá giờ được tự nộp ngay |
| Nhiều người nộp cùng lúc khi hết giờ | Chấm cả phòng, ghi trong 1 transaction; mỗi bài chỉ chấm đúng 1 lần |
| Vào muộn | Cấu hình theo kỳ thi: cho vào trong tối đa 15 phút từ khi bắt đầu (nhận thời gian còn lại); quá hạn hoặc không cho phép thì `LATE_JOIN_DENIED` |
| Ghi log | `event_logs`: đăng nhập, mất kết nối, vào lại, nộp bài, mất tiêu điểm cửa sổ, TLS bị từ chối... |
| Mã hóa | TLS 1.2/1.3 (tùy chọn): chứng chỉ thật Let's Encrypt hoặc chứng chỉ tự ký ghim trong truststore |
| Phân quyền theo cổng | Mỗi cổng chỉ nhận đúng một vai trò (2203 quản trị, 1702 giám thị, 2009 thí sinh); đăng nhập sai cổng bị từ chối; `LoginGuard` bắt chờ khi sai mật khẩu nhiều lần |
| Giám thị chỉ vào phòng được phân | `RoomGuard` kiểm tra bảng `room_proctors` ở mọi thao tác theo dõi/bắt đầu/kết thúc/bảng điểm; giám thị không có API ngân hàng câu hỏi |
| Thí sinh chỉ vào phòng được phân | `JOIN_ROOM` kiểm tra bảng `room_students` (`NOT_ASSIGNED`) |
| Mỗi phòng bắt đầu độc lập | Mỗi phòng là một `ExamRoom` riêng với giờ bắt đầu, đề xáo riêng; giám thị phụ trách phòng nào thì bấm ▶ Bắt đầu phòng đó |
| Cảnh báo rời cửa sổ thi | Server gửi `WARNING` cho thí sinh (màn hình đỏ phủ lên bài thi) và `VIOLATION` vào cột "Thông báo vi phạm" của giám thị |

## 6. Kiểm thử
- Test tự động: `mvn test`. Ngoài unit test còn có `EndToEndTest` chạy cả server và nói chuyện qua WebSocket (tài khoản, phân quyền, một ca thi đầy đủ, khởi động lại giữa giờ, CSDL hỏng lúc nộp bài).
- Mặc định test dùng CSDL H2 trong bộ nhớ. Nên chạy lại trên SQL Server thật trước buổi thi đầu tiên: đặt `TEST_DB_URL`, `TEST_DB_USER`, `TEST_DB_PASSWORD` rồi `mvn test` (mỗi test tạo rồi xóa một database `ExamTest_...`).
- Kịch bản thủ công: `docs/test_plan.md`.

## 7. Hạn chế đã biết
- Thời gian server tắt vẫn bị tính vào giờ thi (giữ `endsAt` cũ); giám thị dùng *Gia hạn* để bù.
- Ứng dụng quản trị/giám thị chưa tự kết nối lại; khi mất kết nối sẽ quay về màn hình đăng nhập.
- Máy thí sinh tắt đột ngột có thể phải chờ tối đa 15 giây mới đăng nhập lại được.
- Mã phòng là duy nhất trên toàn hệ thống (không dùng lại mã của phòng đã kết thúc).
- Phát hiện rời màn hình, toàn màn hình và camera đều chạy trên máy thí sinh nên người rành kỹ thuật có thể qua mặt; không chặn được chụp màn hình hay điện thoại thứ hai. Đây là công cụ hỗ trợ, không thay giám thị.
- Server chạy một tiến trình và kết nối CSDL bằng tài khoản `sa`; chưa có tài khoản CSDL quyền hạn chế và chưa có máy dự phòng.
- Tối đa 300 kết nối thí sinh mỗi loại (TCP, web).
- Nhập PDF chỉ đọc được PDF có lớp chữ; bố cục nhiều cột hoặc bảng có thể làm sai thứ tự câu – nên xem trước khi nhập.
