#!/usr/bin/env bash
# Sao lưu CSDL ra backups/, kiểm tra bản sao rồi giữ 14 bản mới nhất. Chạy được cả khi đang thi.
# Đặt lịch hằng ngày (cron): 0 2 * * * /duong/dan/scripts/backup.sh
set -euo pipefail
cd "$(dirname "$0")/.."
KEEP=14
name="ExamDB_$(date +%Y%m%d_%H%M%S).bak"
remote="/var/opt/mssql/data/$name"
sql() { docker exec exam_sqlserver sh -c '/opt/mssql-tools18/bin/sqlcmd -S localhost -U sa -P "$MSSQL_SA_PASSWORD" -C -b -Q "$1"' _ "$1"; }

mkdir -p backups && chmod 700 backups
trap 'docker exec exam_sqlserver rm -f "$remote" || true' EXIT
sql "BACKUP DATABASE [ExamDB] TO DISK = N'$remote' WITH CHECKSUM, INIT"
sql "RESTORE VERIFYONLY FROM DISK = N'$remote' WITH CHECKSUM"
docker cp "exam_sqlserver:$remote" "backups/$name.tmp"
mv "backups/$name.tmp" "backups/$name"          # chỉ mang tên .bak khi đã chép xong
ls -1t backups/ExamDB_*.bak | tail -n +$((KEEP + 1)) | while IFS= read -r f; do rm -f -- "$f"; done
echo "Đã sao lưu: backups/$name. Hãy chép thêm một bản sang máy hoặc ổ khác."
