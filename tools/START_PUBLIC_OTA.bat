@echo off
chcp 65001 >nul
echo === StickS3 Public HTTPS OTA (4G/5G/Khac mang) ===
echo Dang kiem tra server OTA noi bo tren cong 8765...
powershell -NoProfile -Command "if (-not (Get-NetTCPConnection -LocalPort 8765 -State Listen -ErrorAction SilentlyContinue)) { Start-Process powershell -ArgumentList '-NoProfile -ExecutionPolicy Bypass -File \"%~dp0update_server.ps1\"' }"
timeout /t 2 >nul
echo Dang mo Cloudflare HTTPS Tunnel (copy link https://...trycloudflare.com dan vao App)...
"d:\Stick S3 Print\.tools\cloudflared.exe" tunnel --url http://127.0.0.1:8765 --no-autoupdate
pause
