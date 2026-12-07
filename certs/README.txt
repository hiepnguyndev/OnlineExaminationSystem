Thư mục này được gắn vào container tại /certs.
- Để TRỐNG  -> server chạy không mã hóa (dùng trong mạng LAN tin cậy).
- Đặt fullchain.pem + privkey.pem (chứng chỉ Let's Encrypt cho admin./proctor./student.ngdhiep-fithau.id.vn,
  hoặc một chứng chỉ wildcard *.ngdhiep-fithau.id.vn) -> server tự bật TLS cho cả 3 cổng.
- Hoặc đặt server.p12 (xem scripts/gen_cert.sh) rồi đặt TLS_PASSWORD trong .env.
Không commit khóa riêng (privkey.pem, *.p12) lên GitHub – đã có trong .gitignore.
