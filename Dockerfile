# ---------------------------------------------------------------------------
# Image cho exam-server (chỉ phía server; ứng dụng JavaFX chạy trên từng máy).
# Build 2 giai đoạn: Maven build jar -> image chạy chỉ có JRE (nhỏ gọn).
#   docker build -t exam-server .
# Thường dùng qua docker compose (kèm SQL Server): xem docker-compose.yml
# ---------------------------------------------------------------------------
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
# Chép pom trước để tận dụng cache tải thư viện khi chỉ sửa mã nguồn
COPY pom.xml .
COPY exam-common/pom.xml exam-common/
COPY exam-server/pom.xml exam-server/
COPY exam-client/pom.xml exam-client/
COPY exam-admin/pom.xml exam-admin/
RUN mvn -q -B -pl exam-server -am dependency:go-offline || true
COPY exam-common exam-common
COPY exam-server exam-server
# Chỉ build server + common (không tải JavaFX)
RUN mvn -q -B -pl exam-server -am package -DskipTests

FROM eclipse-temurin:17-jre
ENV TZ=Asia/Ho_Chi_Minh \
    JAVA_TOOL_OPTIONS="-Dfile.encoding=UTF-8"
WORKDIR /app
COPY --from=build /src/exam-server/target/exam-server.jar /app/exam-server.jar
EXPOSE 5555
# Tham số (cổng, --db-url, --db-user, --db-pass, --tls) truyền qua "command" trong docker-compose.yml
ENTRYPOINT ["java", "-jar", "/app/exam-server.jar"]
CMD ["5555"]
