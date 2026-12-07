@echo off
chcp 65001 >nul
echo Dang build va khoi dong server thi (lan dau co the mat vai phut)...
docker compose up -d --build
if errorlevel 1 (echo.& echo LOI: hay mo Docker Desktop truoc roi chay lai.& pause& exit /b 1)
echo.
echo Server dang chay: admin 2203, giam thi 1702, thi sinh 2009.
echo Xem log: docker compose logs -f exam_server
pause
