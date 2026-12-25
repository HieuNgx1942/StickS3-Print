param(
    [int]$Port = 8765,
    [string]$OtaDir = "d:\Stick S3 Print\ota",
    [string]$BridgeToken = "S3MCP2026",
    [int]$IdleTimeoutSeconds = 300
)

$ErrorActionPreference = "Stop"

if (-not (Test-Path $OtaDir)) {
    throw "Chưa có thư mục OTA: $OtaDir. Hãy chạy AndroidApp\build_apk.ps1 trước!"
}

$bridgeDir = Join-Path $OtaDir ".bridge"
New-Item -ItemType Directory -Force -Path $bridgeDir | Out-Null

$ips = @(Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
    Where-Object { $_.IPAddress -notlike "127.*" -and $_.IPAddress -notlike "169.254.*" } |
    Select-Object -ExpandProperty IPAddress)

$mimeMap = @{
    ".json" = "application/json; charset=utf-8"
    ".js"   = "application/javascript; charset=utf-8"
    ".apk"  = "application/vnd.android.package-archive"
    ".bin"  = "application/octet-stream"
    ".txt"  = "text/plain; charset=utf-8"
    ".md"   = "text/markdown; charset=utf-8"
}

$mcpToolsJson = @'
[
  {"name":"device_info","description":"Read phone status, USB devices, BLE state, and recent app logs","inputSchema":{"type":"object","properties":{}}},
  {"name":"usb_request_perm","description":"Request Android USB OTG permission for connected StickS3","inputSchema":{"type":"object","properties":{}}},
  {"name":"usb_read_log","description":"Read raw serial output from StickS3 over USB-C without resetting","inputSchema":{"type":"object","properties":{"durationMs":{"type":"integer"}}}},
  {"name":"usb_serial_cmd","description":"Send a serial command (e.g. PING, LIST, FIX_SOFT, FIX_DEEP) over USB-C","inputSchema":{"type":"object","properties":{"cmd":{"type":"string"},"readMs":{"type":"integer"}},"required":["cmd"]}},
  {"name":"usb_hard_reset","description":"Pulse RTS to hard reset StickS3 and capture boot/panic log","inputSchema":{"type":"object","properties":{"durationMs":{"type":"integer"}}}},
  {"name":"usb_rom_probe","description":"Sync with ESP32-S3 ROM bootloader and read chip magic register 0x40001000","inputSchema":{"type":"object","properties":{}}},
  {"name":"usb_rom_erase","description":"Erase a specific flash region on ESP32-S3 via ROM bootloader","inputSchema":{"type":"object","properties":{"offset":{"type":"integer"},"size":{"type":"integer"},"resetAfter":{"type":"boolean"}},"required":["offset","size"]}},
  {"name":"usb_erase_device","description":"Erase StickS3 bootloader/partitions/NVS/app0/LittleFS header via ROM bootloader","inputSchema":{"type":"object","properties":{}}},
  {"name":"usb_flash_full","description":"Download all 4 firmware v2.3 bins from server and flash full ESP32-S3 firmware over USB-C","inputSchema":{"type":"object","properties":{}}},
  {"name":"ble_fix","description":"Send BLE fix command (mode 0=soft RAM/screen fix, 1=deep clean Flash)","inputSchema":{"type":"object","properties":{"mode":{"type":"integer"}}}},
  {"name":"ble_send_text","description":"Push text/markdown to StickS3 over BLE","inputSchema":{"type":"object","properties":{"title":{"type":"string"},"text":{"type":"string"},"save":{"type":"boolean"}},"required":["text"]}}
]
'@

function Send-HttpResponse {
    param($Stream, [string]$StatusLine, [string]$ContentType, [byte[]]$BodyBytes, [bool]$HeadOnly = $false)
    $headerText = "$StatusLine`r`n" +
                  "Content-Type: $ContentType`r`n" +
                  "Content-Length: $($BodyBytes.Length)`r`n" +
                  "Cache-Control: no-store, no-cache, must-revalidate`r`n" +
                  "Connection: close`r`n`r`n"
    $headerBytes = [System.Text.Encoding]::ASCII.GetBytes($headerText)
    $Stream.Write($headerBytes, 0, $headerBytes.Length)
    if (-not $HeadOnly -and $BodyBytes.Length -gt 0) {
        $Stream.Write($BodyBytes, 0, $BodyBytes.Length)
    }
    $Stream.Flush()
}

function Send-Json {
    param($Stream, [string]$Json, [string]$StatusLine = "HTTP/1.1 200 OK")
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($Json)
    Send-HttpResponse -Stream $Stream -StatusLine $StatusLine -ContentType "application/json; charset=utf-8" -BodyBytes $bytes
}

$listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Any, $Port)
$listener.Start()

Write-Host "=== StickS3 OTA + Remote MCP Bridge Server ===" -ForegroundColor Cyan
Write-Host "Thu muc phat: $OtaDir"
Write-Host "MCP endpoint: http://127.0.0.1:$Port/mcp" -ForegroundColor Magenta
foreach ($ip in $ips) {
    Write-Host "LAN URL: http://${ip}:$Port" -ForegroundColor Green
}
if ($IdleTimeoutSeconds -gt 0) {
    Write-Host "Tu dong tat cong OTA & tunnel sau $IdleTimeoutSeconds giay (5 phut) khong hoat dong." -ForegroundColor Yellow
}
Write-Host "Nhan Ctrl+C de dung server.`n"

$lastActivity = Get-Date
$autoClosed = $false

try {
    while ($true) {
        if (-not $listener.Pending()) {
            if ($IdleTimeoutSeconds -gt 0 -and ((Get-Date) - $lastActivity).TotalSeconds -ge $IdleTimeoutSeconds) {
                Write-Host "`n[AUTO-CLOSE] Khong co hoat dong trong $IdleTimeoutSeconds giay. Tu dong dong cong OTA $Port va tunnel!" -ForegroundColor Yellow
                $autoClosed = $true
                break
            }
            Start-Sleep -Milliseconds 25
            continue
        }
        $client = $listener.AcceptTcpClient()
        $lastActivity = Get-Date
        try {
            $client.ReceiveTimeout = 10000
            $client.SendTimeout = 120000
            $stream = $client.GetStream()

            # Read HTTP header bytes directly until \r\n\r\n so binary/UTF-8 POST bodies stay exact
            $hdrBuf = New-Object System.Collections.Generic.List[byte]
            $matchState = 0
            while ($hdrBuf.Count -lt 32768) {
                $b = $stream.ReadByte()
                if ($b -lt 0) { break }
                $hdrBuf.Add([byte]$b)
                if ($matchState -eq 0 -and $b -eq 13) { $matchState = 1 }
                elseif ($matchState -eq 1 -and $b -eq 10) { $matchState = 2 }
                elseif ($matchState -eq 2 -and $b -eq 13) { $matchState = 3 }
                elseif ($matchState -eq 3 -and $b -eq 10) { break }
                else { $matchState = if ($b -eq 13) { 1 } else { 0 } }
            }
            if ($hdrBuf.Count -eq 0) { continue }

            $hdrStr = [System.Text.Encoding]::ASCII.GetString($hdrBuf.ToArray())
            $lines = $hdrStr -split "`r`n"
            $reqLine = $lines[0]
            if ([string]::IsNullOrWhiteSpace($reqLine)) { continue }

            $contentLen = 0
            for ($i = 1; $i -lt $lines.Count; $i++) {
                if ($lines[$i] -match '(?i)^Content-Length:\s*(\d+)') {
                    $contentLen = [int]$Matches[1]
                }
            }

            $bodyStr = ""
            if ($contentLen -gt 0 -and $contentLen -le 2097152) {
                $postBytes = New-Object byte[] $contentLen
                $got = 0
                while ($got -lt $contentLen) {
                    $r = $stream.Read($postBytes, $got, $contentLen - $got)
                    if ($r -le 0) { break }
                    $got += $r
                }
                $bodyStr = [System.Text.Encoding]::UTF8.GetString($postBytes, 0, $got)
            }

            $parts = $reqLine -split ' '
            $method = $parts[0].ToUpperInvariant()
            $rawTarget = if ($parts.Count -ge 2) { $parts[1] } else { "/" }
            $splitQ = $rawTarget -split '\?', 2
            $pathOnly = [System.Uri]::UnescapeDataString($splitQ[0])
            $queryStr = if ($splitQ.Count -ge 2) { $splitQ[1] } else { "" }

            # Parse query token if present
            $qToken = ""
            if ($queryStr -match '(?:^|&)token=([^&]+)') {
                $qToken = [System.Uri]::UnescapeDataString($Matches[1])
            }

            # =================================================================
            # Bridge Relay Endpoints (Android Phone <-> Server)
            # =================================================================
            if ($method -eq "POST" -and $pathOnly -eq "/bridge/poll") {
                if ($qToken -ne $BridgeToken) {
                    Send-Json -Stream $stream -Json '{"error":"bad_token"}' -StatusLine "HTTP/1.1 403 Forbidden"
                    continue
                }
                $stateWrap = @{
                    serverUtc = (Get-Date).ToUniversalTime().ToString("o")
                    phoneRaw  = $bodyStr
                } | ConvertTo-Json -Depth 10 -Compress
                [System.IO.File]::WriteAllText((Join-Path $bridgeDir "phone_state.json"), $stateWrap, [System.Text.Encoding]::UTF8)

                $pendingFile = Join-Path $bridgeDir "cmd_pending.json"
                $inflightFile = Join-Path $bridgeDir "cmd_inflight.json"
                if (Test-Path $pendingFile) {
                    $cmdJson = [System.IO.File]::ReadAllText($pendingFile, [System.Text.Encoding]::UTF8)
                    Move-Item -Path $pendingFile -Destination $inflightFile -Force
                    Write-Host "[BRIDGE->PHONE] $cmdJson" -ForegroundColor Cyan
                    Send-Json -Stream $stream -Json $cmdJson
                } else {
                    Send-Json -Stream $stream -Json '{"idle":true}'
                }
                continue
            }

            if ($method -eq "POST" -and $pathOnly -eq "/bridge/result") {
                if ($qToken -ne $BridgeToken) {
                    Send-Json -Stream $stream -Json '{"error":"bad_token"}' -StatusLine "HTTP/1.1 403 Forbidden"
                    continue
                }
                $resObj = $null
                try { $resObj = $bodyStr | ConvertFrom-Json } catch {}
                $cid = if ($resObj -and $resObj.id) { [string]$resObj.id } else { "unknown" }
                $safeId = $cid -replace '[^a-zA-Z0-9_-]', ''
                [System.IO.File]::WriteAllText((Join-Path $bridgeDir "res_$safeId.json"), $bodyStr, [System.Text.Encoding]::UTF8)
                [System.IO.File]::WriteAllText((Join-Path $bridgeDir "last_result.json"), $bodyStr, [System.Text.Encoding]::UTF8)
                Remove-Item -Force (Join-Path $bridgeDir "cmd_inflight.json") -ErrorAction SilentlyContinue
                Write-Host "[PHONE->BRIDGE] res_$safeId received" -ForegroundColor Green
                Send-Json -Stream $stream -Json '{"ack":true}'
                continue
            }

            # =================================================================
            # MCP JSON-RPC 2.0 Endpoint (PC / Agent -> Phone USB-C StickS3)
            # =================================================================
            if ($method -eq "POST" -and $pathOnly -eq "/mcp") {
                $rpc = $bodyStr | ConvertFrom-Json
                $rpcId = $rpc.id
                $rpcMethod = [string]$rpc.method

                if ($rpcMethod -eq "initialize") {
                    $respObj = @{
                        jsonrpc = "2.0"
                        id = $rpcId
                        result = @{
                            protocolVersion = "2024-11-05"
                            capabilities = @{ tools = @{} }
                            serverInfo = @{ name = "sticks3-phone-bridge"; version = "2.4" }
                        }
                    } | ConvertTo-Json -Depth 10 -Compress
                    Send-Json -Stream $stream -Json $respObj
                    continue
                }

                if ($rpcMethod -eq "tools/list") {
                    $resp = '{"jsonrpc":"2.0","id":' + ($rpcId | ConvertTo-Json -Compress) + ',"result":{"tools":' + $mcpToolsJson + '}}'
                    Send-Json -Stream $stream -Json $resp
                    continue
                }

                if ($rpcMethod -eq "tools/call") {
                    $toolName = [string]$rpc.params.name
                    $toolArgs = if ($rpc.params.arguments) { $rpc.params.arguments } else { @{} }
                    $cmdId = [guid]::NewGuid().ToString("N").Substring(0, 12)
                    $cmdObj = @{
                        id   = $cmdId
                        tool = $toolName
                        args = $toolArgs
                    } | ConvertTo-Json -Depth 10 -Compress
                    $pendingFile = Join-Path $bridgeDir "cmd_pending.json"
                    $resFile = Join-Path $bridgeDir "res_$cmdId.json"
                    [System.IO.File]::WriteAllText($pendingFile, $cmdObj, [System.Text.Encoding]::UTF8)

                    $deadline = (Get-Date).AddSeconds(60)
                    $resultText = $null
                    while ((Get-Date) -lt $deadline) {
                        if (Test-Path $resFile) {
                            $resultText = [System.IO.File]::ReadAllText($resFile, [System.Text.Encoding]::UTF8)
                            break
                        }
                        Start-Sleep -Milliseconds 150
                    }

                    if ($null -eq $resultText) {
                        $errWrap = @{
                            jsonrpc = "2.0"
                            id = $rpcId
                            result = @{
                                isError = $true
                                content = @(@{ type = "text"; text = "TIMEOUT waiting for phone bridge response (cmd=$toolName id=$cmdId). Ensure phone bridge is turned ON!" })
                            }
                        } | ConvertTo-Json -Depth 10 -Compress
                        Send-Json -Stream $stream -Json $errWrap
                    } else {
                        $okWrap = @{
                            jsonrpc = "2.0"
                            id = $rpcId
                            result = @{
                                isError = $false
                                content = @(@{ type = "text"; text = $resultText })
                            }
                        } | ConvertTo-Json -Depth 10 -Compress
                        Send-Json -Stream $stream -Json $okWrap
                    }
                    continue
                }

                Send-Json -Stream $stream -Json '{"jsonrpc":"2.0","error":{"code":-32601,"message":"Method not found"}}'
                continue
            }

            # =================================================================
            # Static OTA & Firmware File Server
            # =================================================================
            $relPath = $pathOnly.TrimStart('/')
            if ([string]::IsNullOrWhiteSpace($relPath)) { $relPath = "manifest.json" }

            $otaRoot = [System.IO.Path]::GetFullPath($OtaDir)
            $safeRel = $relPath -replace '/', '\'
            $fullPath = [System.IO.Path]::GetFullPath((Join-Path $otaRoot $safeRel))

            if (-not $fullPath.StartsWith($otaRoot, [System.StringComparison]::OrdinalIgnoreCase) -or $safeRel.StartsWith(".bridge")) {
                $bodyBytes = [System.Text.Encoding]::UTF8.GetBytes("Forbidden")
                Send-HttpResponse -Stream $stream -StatusLine "HTTP/1.1 403 Forbidden" -ContentType "text/plain; charset=utf-8" -BodyBytes $bodyBytes -HeadOnly ($method -eq "HEAD")
                Write-Host "[403] /$relPath" -ForegroundColor Red
            } elseif (Test-Path $fullPath -PathType Leaf) {
                $ext = [System.IO.Path]::GetExtension($fullPath).ToLowerInvariant()
                $contentType = if ($mimeMap.ContainsKey($ext)) { $mimeMap[$ext] } else { "application/octet-stream" }
                $bodyBytes = [System.IO.File]::ReadAllBytes($fullPath)
                Send-HttpResponse -Stream $stream -StatusLine "HTTP/1.1 200 OK" -ContentType $contentType -BodyBytes $bodyBytes -HeadOnly ($method -eq "HEAD")
                Write-Host "[200] /$relPath ($($bodyBytes.Length) B)" -ForegroundColor Gray
            } else {
                $bodyBytes = [System.Text.Encoding]::UTF8.GetBytes("Not found: $relPath")
                Send-HttpResponse -Stream $stream -StatusLine "HTTP/1.1 404 Not Found" -ContentType "text/plain; charset=utf-8" -BodyBytes $bodyBytes -HeadOnly ($method -eq "HEAD")
                Write-Host "[404] /$relPath" -ForegroundColor Yellow
            }
        } catch {
            Write-Host "[ERR] $($_.Exception.Message)" -ForegroundColor DarkYellow
        } finally {
            if ($client) { $client.Close() }
        }
    }
} finally {
    $listener.Stop()
    if ($autoClosed) {
        try {
            $tunnels = Get-CimInstance Win32_Process -Filter "Name = 'cloudflared.exe'" -ErrorAction SilentlyContinue |
                Where-Object { $_.CommandLine -like "*127.0.0.1:$Port*" }
            foreach ($t in $tunnels) {
                Write-Host "[AUTO-CLOSE] Dang dung Cloudflare Tunnel PID $($t.ProcessId)..." -ForegroundColor Yellow
                Stop-Process -Id $t.ProcessId -Force -ErrorAction SilentlyContinue
            }
        } catch {
            Write-Host "[AUTO-CLOSE] Khong dung duoc cloudflared: $($_.Exception.Message)" -ForegroundColor DarkYellow
        }
        Write-Host "[AUTO-CLOSE] Da dong hoan toan cong OTA $Port." -ForegroundColor Green
    }
}
