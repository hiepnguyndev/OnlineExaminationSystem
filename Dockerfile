# ---------------------------------------------------------------------------
# Image cho exam_server (3 cổng: quản trị 2203, giám thị 1702, thí sinh 2009).
# Ứng dụng JavaFX của quản trị/giám thị/thí sinh chạy trên máy người dùng, KHÔNG nằm trong image này.
# Build 2 giai đoạn: Maven build jar -> image chạy chỉ có JRE (nhỏ gọn).
# Thường dùng qua docker compose (kèm SQL Server): xem compose.yml
# ---------------------------------------------------------------------------
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
# Chép pom trước để tận dụng cache tải thư viện khi chỉ sửa mã nguồn
COPY pom.xml .
COPY exam_common/pom.xml exam_common/
COPY exam_server/pom.xml exam_server/
COPY exam_client/pom.xml exam_client/
COPY exam_admin/pom.xml exam_admin/
RUN mvn -q -B -pl exam_server -am dependency:go-offline || true
COPY exam_common exam_common
COPY exam_server exam_server
# Chỉ build server + common (không tải JavaFX)
RUN mvn -q -B -pl exam_server -am package -DskipTests

FROM eclipse-temurin:17-jre
ENV TZ=Asia/Ho_Chi_Minh \
    JAVA_TOOL_OPTIONS="-Dfile.encoding=UTF-8"
# openssl: đổi chứng chỉ PEM (Let's Encrypt) sang PKCS12 khi khởi động; curl: kiểm tra /health
RUN apt-get update && apt-get install -y --no-install-recommends openssl curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /src/exam_server/target/exam_server.jar /app/exam_server.jar
COPY docker/entrypoint.sh /app/entrypoint.sh
RUN sed -i 's/\r$//' /app/entrypoint.sh && chmod +x /app/entrypoint.sh
EXPOSE 2203 1702 2009 8080
ENTRYPOINT ["/app/entrypoint.sh"]
