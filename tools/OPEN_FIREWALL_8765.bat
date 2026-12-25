@echo off
chcp 65001 >nul
echo Dang yeu cau quyen Administrator de mo cong Firewall TCP 8765 cho StickS3 OTA...
powershell -NoProfile -Command "Start-Process netsh -ArgumentList 'advfirewall firewall add rule name=\"StickS3 OTA 8765\" dir=in action=allow protocol=TCP localport=8765 profile=any' -Verb RunAs -Wait"
netsh advfirewall firewall show rule name="StickS3 OTA 8765"
echo.
echo Neu hien thong tin rule o tren la DA MO CONG THANH CONG!
echo Bay gio bam "Cap nhat ngay" tren dien thoai voi URL: http://192.168.31.139:8765
pause
