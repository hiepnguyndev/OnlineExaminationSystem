#!/usr/bin/env bash
# Khởi động server thi. Lần đầu tự tạo .env với mật khẩu ngẫu nhiên.
set -euo pipefail
cd "$(dirname "$0")"

if [ ! -f .env ]; then
  if [ -n "$(docker volume ls -q --filter name=mssql-data)" ]; then
    echo "Đã có cơ sở dữ liệu từ bản cũ nhưng chưa có file .env."
    echo "Hãy làm theo README, mục \"Nâng cấp từ bản cũ\", rồi chạy lại."
    exit 1
  fi
  rand() { od -An -N16 -tx1 /dev/urandom | tr -d ' \n' | cut -c1-"$1"; }
  admin="$(rand 14)"
  umask 077
  sed -e "s/^MSSQL_SA_PASSWORD=.*/MSSQL_SA_PASSWORD=Ex1-$(rand 24)/" -e "s/^ADMIN_PASSWORD=.*/ADMIN_PASSWORD=$admin/" .env.example > .env
  echo "Đã tạo .env. Tài khoản quản trị: admin / $admin  (đăng nhập xong hãy đổi)"
fi

if [ ! -f certs/fullchain.pem ] && [ ! -f certs/server.p12 ] \
    && ! grep -Eq '^(ALLOW_PLAINTEXT|SEED_DEMO)=true' .env; then
  echo "Chưa có chứng chỉ TLS trong certs/. Chọn một cách rồi chạy lại:"
  echo "  1. Đặt fullchain.pem + privkey.pem (hoặc server.p12) vào certs/ (README mục 3.2)"
  echo "  2. Đặt ALLOW_PLAINTEXT=true và WEB_HOST_PORT=80 trong .env nếu chỉ thi trong LAN tin cậy (không dùng được camera)"
  exit 1
fi

docker compose up -d --build
echo "Server đang khởi động: admin 2203, giám thị 1702, thí sinh 2009, web $(grep -E '^WEB_HOST_PORT=' .env | cut -d= -f2)."
echo "Xem log: docker compose logs -f exam_server"
