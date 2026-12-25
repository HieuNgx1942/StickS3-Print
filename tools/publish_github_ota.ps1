param(
    [string]$Repo = "HieuNgx1942/StickS3-Print",
    [string]$ReleaseTag = "latest",
    [switch]$SkipGitPush
)

$ErrorActionPreference = "Stop"

$root   = "d:\Stick S3 Print"
$hotDir = Join-Path $root "AndroidApp\assets\hot"
$fwSrc  = Join-Path $root "ota\fw"
$docs   = Join-Path $root "docs"
$docsFw = Join-Path $docs "fw"
$apk    = Join-Path $root "build\StickS3Companion.apk"
$ghCmd  = "C:\Users\Hieu\.gemini\config\plugins\github\skills\github\scripts\gh.cmd"

if (-not (Test-Path $apk)) {
    throw "Khong thay APK: $apk. Hay chay AndroidApp\build_apk.ps1 truoc!"
}

New-Item -ItemType Directory -Force -Path $docs, $docsFw | Out-Null
Copy-Item -Path (Join-Path $hotDir "manifest.json")    -Destination $docs -Force
Copy-Item -Path (Join-Path $hotDir "gemini_bridge.js") -Destination $docs -Force
Copy-Item -Path (Join-Path $hotDir "config.json")      -Destination $docs -Force

foreach ($fn in @("bootloader.bin", "partitions.bin", "boot_app0.bin", "firmware.bin")) {
    $src = Join-Path $fwSrc $fn
    if (-not (Test-Path $src)) {
        throw "Thieu file firmware: $src"
    }
    Copy-Item -Path $src -Destination (Join-Path $docsFw $fn) -Force
}

Write-Host "Da dong bo hot files + 4 file firmware vao $docs" -ForegroundColor Cyan

# Upload APK + firmware to GitHub Release using gh plugin launcher
$assets = @(
    $apk,
    (Join-Path $docsFw "bootloader.bin"),
    (Join-Path $docsFw "partitions.bin"),
    (Join-Path $docsFw "boot_app0.bin"),
    (Join-Path $docsFw "firmware.bin")
)
Write-Host "Dang upload len GitHub Release '$ReleaseTag' ($Repo)..." -ForegroundColor Yellow
& $ghCmd release upload $ReleaseTag @assets -R $Repo --clobber
if ($LASTEXITCODE -ne 0) {
    throw "Upload release asset that bai!"
}
Write-Host "Da upload thanh cong APK + 4 bin len Release '$ReleaseTag'!" -ForegroundColor Green

if (-not $SkipGitPush) {
    Push-Location $root
    try {
        git add docs/
        $staged = git diff --cached --name-only
        if ($staged) {
            git commit -m "chore(ota): publish docs/ OTA files [skip ci]"
            git push origin main
            Write-Host "Da push docs/ len GitHub Pages!" -ForegroundColor Green
        } else {
            Write-Host "docs/ khong co thay doi moi." -ForegroundColor Gray
        }
    } finally {
        Pop-Location
    }
}
