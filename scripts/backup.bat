@echo off
rem Sao luu CSDL ra thu muc backups, giu 14 ban moi nhat. Dat lich bang Task Scheduler neu can.
cd /d "%~dp0.."
if not exist backups mkdir backups
for /f %%t in ('powershell -NoProfile -Command "Get-Date -Format yyyyMMdd_HHmmss"') do set NAME=ExamDB_%%t.bak
set REMOTE=/var/opt/mssql/data/%NAME%
docker exec exam_sqlserver sh -c "/opt/mssql-tools18/bin/sqlcmd -S localhost -U sa -P \"$MSSQL_SA_PASSWORD\" -C -b -Q \"BACKUP DATABASE [ExamDB] TO DISK = N'%REMOTE%' WITH CHECKSUM, INIT; RESTORE VERIFYONLY FROM DISK = N'%REMOTE%' WITH CHECKSUM\""
if errorlevel 1 goto fail
docker cp exam_sqlserver:%REMOTE% backups\%NAME%
if errorlevel 1 goto fail
docker exec exam_sqlserver rm -f %REMOTE%
for /f "skip=14 delims=" %%f in ('dir /b /o-d backups\ExamDB_*.bak') do del "backups\%%f"
echo Da sao luu: backups\%NAME%. Hay chep them mot ban sang may hoac o khac.
exit /b 0
:fail
docker exec exam_sqlserver rm -f %REMOTE%
echo LOI: sao luu that bai.
exit /b 1
