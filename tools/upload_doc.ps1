param(
    [Parameter(Mandatory = $true)]
    [string]$File,
    [string]$Name = "",
    [string]$Port = ""
)

$ErrorActionPreference = "Stop"

if (-not (Test-Path $File)) {
    throw "Không tìm thấy file: $File"
}

if ([string]::IsNullOrWhiteSpace($Port)) {
    $ports = [System.IO.Ports.SerialPort]::GetPortNames()
    if ($ports.Count -eq 0) {
        throw "Không tìm thấy cổng COM nào. Hãy cắm M5Stack StickS3 qua USB-C."
    }
    $Port = $ports[0]
}

if ([string]::IsNullOrWhiteSpace($Name)) {
    $Name = [System.IO.Path]::GetFileName($File)
}
# Remove spaces and unsafe chars
$Name = $Name -replace '[^a-zA-Z0-9_\-\.]', '_'

$rawText = [System.IO.File]::ReadAllText((Resolve-Path $File), [System.Text.Encoding]::UTF8)
$normText = $rawText.Normalize([System.Text.NormalizationForm]::FormC)
$bytes = [System.Text.Encoding]::UTF8.GetBytes($normText)

$sp = New-Object System.IO.Ports.SerialPort $Port, 115200, "None", 8, "One"
$sp.ReadTimeout = 5000
$sp.WriteTimeout = 5000
$sp.DtrEnable = $true
$sp.RtsEnable = $true
$sp.Open()

try {
    Start-Sleep -Milliseconds 300
    $sp.DiscardInBuffer()

    $cmd = "PUT $Name $($bytes.Length)`n"
    $sp.Write($cmd)

    $resp = $sp.ReadLine().Trim()
    if ($resp -ne "READY") {
        throw "Thiết bị không sẵn sàng: $resp"
    }

    # Write in chunks of 512 bytes for USB CDC stability
    $offset = 0
    while ($offset -lt $bytes.Length) {
        $chunk = [Math]::Min(512, $bytes.Length - $offset)
        $sp.Write($bytes, $offset, $chunk)
        $offset += $chunk
        Start-Sleep -Milliseconds 5
    }

    $done = $sp.ReadLine().Trim()
    Write-Host "Kết quả từ StickS3: $done" -ForegroundColor Green
} finally {
    $sp.Close()
}
