@echo off
REM Tao chung chi TLS tu ky. Dung: gen_cert.bat [IP_server] [mat_khau]
set IP=%1
if "%IP%"=="" set IP=127.0.0.1
set PASS=%2
if "%PASS%"=="" set PASS=changeit
del /q server.p12 server.cer client_truststore.p12 2>nul
keytool -genkeypair -alias exam-server -keyalg RSA -keysize 2048 -validity 365 -storetype PKCS12 -keystore server.p12 -storepass %PASS% -keypass %PASS% -dname "CN=exam-server, OU=Lap trinh mang, O=Exam, C=VN" -ext "SAN=ip:%IP%,ip:127.0.0.1,dns:localhost,dns:admin.ngdhiep-fithau.id.vn,dns:proctor.ngdhiep-fithau.id.vn,dns:student.ngdhiep-fithau.id.vn"
keytool -exportcert -alias exam-server -keystore server.p12 -storepass %PASS% -file server.cer
keytool -importcert -noprompt -alias exam-server -file server.cer -storetype PKCS12 -keystore client_truststore.p12 -storepass %PASS%
del /q server.cer
echo Da tao server.p12 (giu tren server) va client_truststore.p12 (chep cho client).
