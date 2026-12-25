param(
    [Parameter(Mandatory = $true)][string]$Tool,
    [string]$ArgsJson = "{}",
    [int]$TimeoutSec = 70
)

$ErrorActionPreference = "Stop"
$argsObj = $ArgsJson | ConvertFrom-Json
$payload = @{
    jsonrpc = "2.0"
    id      = 1
    method  = "tools/call"
    params  = @{
        name      = $Tool
        arguments = $argsObj
    }
} | ConvertTo-Json -Depth 10 -Compress

$resp = Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:8765/mcp" -ContentType "application/json; charset=utf-8" -Body ([System.Text.Encoding]::UTF8.GetBytes($payload)) -TimeoutSec $TimeoutSec
if ($resp.result -and $resp.result.content) {
    Write-Output $resp.result.content[0].text
} else {
    Write-Output ($resp | ConvertTo-Json -Depth 10)
}
