#!/usr/bin/env bash
# Tạo chứng chỉ TLS tự ký cho server phòng thi và truststore cho máy thí sinh/giám thị.
# Dùng: ./gen-cert.sh [IP_server=127.0.0.1] [mật_khẩu=changeit]
# Kết quả:
#   server.p12             -> CHỈ để trên máy server (chứa khóa riêng, giữ bí mật)
#   client-truststore.p12  -> chép sang mọi máy thí sinh/giám thị
set -euo pipefail
IP="${1:-127.0.0.1}"
PASS="${2:-changeit}"
rm -f server.p12 server.cer client-truststore.p12
keytool -genkeypair -alias exam-server -keyalg RSA -keysize 2048 -validity 365 \
  -storetype PKCS12 -keystore server.p12 -storepass "$PASS" -keypass "$PASS" \
  -dname "CN=exam-server, OU=Lap trinh mang, O=Exam, C=VN" \
  -ext "SAN=ip:${IP},ip:127.0.0.1,dns:localhost"
keytool -exportcert -alias exam-server -keystore server.p12 -storepass "$PASS" -file server.cer
keytool -importcert -noprompt -alias exam-server -file server.cer \
  -storetype PKCS12 -keystore client-truststore.p12 -storepass "$PASS"
rm -f server.cer
echo "Đã tạo server.p12 (giữ trên server) và client-truststore.p12 (chép cho client)."
