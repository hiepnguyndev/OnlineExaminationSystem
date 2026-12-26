#!/usr/bin/env bash
# Khôi phục CSDL từ một bản sao: scripts/restore.sh backups/ExamDB_....bak   (GHI ĐÈ dữ liệu hiện tại)
set -euo pipefail
[ $# -eq 1 ] && [ -f "$1" ] || { echo "Cách dùng: $0 <file .bak>"; exit 1; }
file="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
cd "$(dirname "$0")/.."
remote="/var/opt/mssql/data/restore_tmp.bak"
sql() { docker exec exam_sqlserver sh -c '/opt/mssql-tools18/bin/sqlcmd -S localhost -U sa -P "$MSSQL_SA_PASSWORD" -C -b -Q "$1"' _ "$1"; }

echo "Dữ liệu hiện tại sẽ bị thay bằng: $file"
read -r -p "Gõ KHOI PHUC để tiếp tục: " ok
[ "$ok" = "KHOI PHUC" ] || { echo "Đã hủy."; exit 1; }
docker cp "$file" "exam_sqlserver:$remote"
docker exec -u 0 exam_sqlserver chmod 644 "$remote"
trap 'docker exec -u 0 exam_sqlserver rm -f "$remote" || true; docker compose start exam_server' EXIT
sql "RESTORE VERIFYONLY FROM DISK = N'$remote' WITH CHECKSUM"      # bản sao hỏng thì dừng khi chưa đụng gì
docker compose stop exam_server
sql "IF DB_ID(N'ExamDB') IS NOT NULL ALTER DATABASE [ExamDB] SET SINGLE_USER WITH ROLLBACK IMMEDIATE;
RESTORE DATABASE [ExamDB] FROM DISK = N'$remote' WITH REPLACE, CHECKSUM;
ALTER DATABASE [ExamDB] SET MULTI_USER;"
echo "Đã khôi phục xong."
