#!/bin/sh
# Khởi động exam_server trong container.
# Nếu có /certs/fullchain.pem và /certs/privkey.pem (vd. chứng chỉ Let's Encrypt cho
# admin./proctor./student.<tên miền>) thì tự đổi sang PKCS12 và bật TLS; ngược lại chạy không mã hóa.
set -e
CERT_DIR="${CERT_DIR:-/certs}"
if [ -f "$CERT_DIR/fullchain.pem" ] && [ -f "$CERT_DIR/privkey.pem" ]; then
  P12=/tmp/server.p12
  PASS="${TLS_PASSWORD:-changeit}"
  openssl pkcs12 -export -in "$CERT_DIR/fullchain.pem" -inkey "$CERT_DIR/privkey.pem" \
    -out "$P12" -name exam-server -passout "pass:$PASS"
  export TLS_KEYSTORE="$P12" TLS_PASSWORD="$PASS"
  echo "[entrypoint] Đã nạp chứng chỉ từ $CERT_DIR -> bật TLS"
elif [ -f "$CERT_DIR/server.p12" ]; then
  export TLS_KEYSTORE="$CERT_DIR/server.p12"
  echo "[entrypoint] Dùng $CERT_DIR/server.p12 -> bật TLS"
else
  echo "[entrypoint] Không có chứng chỉ trong $CERT_DIR -> chạy KHÔNG mã hóa (nên dùng trong mạng LAN tin cậy)"
fi
exec java -jar /app/exam_server.jar "$@"
