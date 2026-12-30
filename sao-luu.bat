@echo off
set "PGBIN=C:\Program Files\PostgreSQL\19\bin"
rem Doi dong duoi thanh thu muc Google Drive, vi du G:\My Drive\SaoLuuBVTV
set "DIR=%USERPROFILE%\SaoLuuBVTV"
if not exist "%DIR%" mkdir "%DIR%"
for /f %%i in ('powershell -NoProfile -Command "Get-Date -Format yyyy-MM-dd_HHmm"') do set "NOW=%%i"
"%PGBIN%\pg_dump.exe" -h localhost -p 5433 -U postgres -w -F c -f "%DIR%\bvtv_%NOW%.dump" daily_bvtv
if errorlevel 1 (
  del "%DIR%\bvtv_%NOW%.dump" 2>nul
  echo SAO LUU THAT BAI
  pause
  exit /b 1
)
forfiles /p "%DIR%" /m bvtv_*.dump /d -30 /c "cmd /c del @path" 2>nul
echo Sao luu xong: %DIR%\bvtv_%NOW%.dump
exit /b 0
