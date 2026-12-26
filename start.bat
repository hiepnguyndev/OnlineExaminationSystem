@echo off
chcp 65001 >nul
cd /d "%~dp0"
if exist .env goto cert

for /f %%v in ('docker volume ls -q --filter name^=mssql-data') do goto old
powershell -NoProfile -Command "$h={param($n) $b=New-Object byte[] 16; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); (($b|ForEach-Object{$_.ToString('x2')}) -join '').Substring(0,$n)}; $a=& $h 14; $t=[IO.File]::ReadAllText('.env.example'); $t=$t -replace '(?m)^MSSQL_SA_PASSWORD=.*?(\r?)$',('MSSQL_SA_PASSWORD=Ex1-'+(& $h 24)+'$1') -replace '(?m)^ADMIN_PASSWORD=.*?(\r?)$',('ADMIN_PASSWORD='+$a+'$1'); [IO.File]::WriteAllText('.env',$t); Write-Host ('Da tao .env. Tai khoan quan tri: admin / '+$a+'  (dang nhap xong hay doi)')"
if not exist .env (echo LOI: khong tao duoc file .env& pause& exit /b 1)

:cert
if exist certs\fullchain.pem goto run
if exist certs\server.p12 goto run
findstr /r /c:"^ALLOW_PLAINTEXT=true" /c:"^SEED_DEMO=true" .env >nul && goto run
echo Chua co chung chi TLS trong thu muc certs. Chon mot cach roi chay lai:
echo   1. Dat fullchain.pem + privkey.pem (hoac server.p12) vao certs (README muc 3.2)
echo   2. Dat ALLOW_PLAINTEXT=true va WEB_HOST_PORT=80 trong .env neu chi thi trong LAN tin cay (khong dung duoc camera)
pause
exit /b 1

:run
echo Dang build va khoi dong server thi (lan dau co the mat vai phut)...
docker compose up -d --build
if errorlevel 1 (echo.& echo LOI: xem thong bao o tren. Neu chua mo Docker Desktop thi mo len roi chay lai.& pause& exit /b 1)
echo.
echo Server dang khoi dong: admin 2203, giam thi 1702, thi sinh 2009.
echo Xem log: docker compose logs -f exam_server
pause
exit /b 0

:old
echo Da co co so du lieu tu ban cu nhung chua co file .env.
echo Hay lam theo README, muc "Nang cap tu ban cu", roi chay lai.
pause
exit /b 1
