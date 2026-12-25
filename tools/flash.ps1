param(
    [string]$Port = ""
)

$ErrorActionPreference = "Stop"
$cli = "d:\Stick S3 Print\.tools\arduino-cli\arduino-cli.exe"
$cfg = "d:\Stick S3 Print\.tools\arduino-cli.yaml"
$binDir = "d:\Stick S3 Print\build"

if (-not (Test-Path $cli)) {
    throw "Không tìm thấy arduino-cli tại $cli"
}
if (-not (Test-Path (Join-Path $binDir "StickS3MathReader.ino.bin"))) {
    throw "Chưa có file firmware trong $binDir. Hãy chạy biên dịch trước."
}

if ([string]::IsNullOrWhiteSpace($Port)) {
    $ports = [System.IO.Ports.SerialPort]::GetPortNames()
    if ($ports.Count -eq 0) {
        throw "Không tìm thấy cổng COM nào. Hãy cắm M5Stack StickS3 qua USB-C (giữ nút nguồn nếu cần vào Download Mode)."
    }
    if ($ports.Count -gt 1) {
        Write-Host "Tìm thấy nhiều cổng COM: $($ports -join ', ')"
        Write-Host "Vui lòng chỉ định rõ: .\tools\flash.ps1 -Port COMx"
        exit 1
    }
    $Port = $ports[0]
}

Write-Host "Đang nạp firmware StickS3MathReader vào cổng $Port ..."
& $cli --config-file $cfg upload `
    -p $Port `
    --fqbn "m5stack:esp32:m5stack_sticks3" `
    --input-dir $binDir

if ($LASTEXITCODE -eq 0) {
    Write-Host "Nạp firmware thành công! M5Stack StickS3 sẽ tự khởi động lại." -ForegroundColor Green
} else {
    Write-Host "Nạp thất bại (mã lỗi $LASTEXITCODE). Thử giữ nút nguồn/reset để vào chế độ Download Mode rồi chạy lại." -ForegroundColor Red
    exit $LASTEXITCODE
}
