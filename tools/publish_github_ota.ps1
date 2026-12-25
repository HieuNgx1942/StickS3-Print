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

# Parse version info from AndroidManifest.xml and manifest.json
$manifestXml = Get-Content (Join-Path $root "AndroidApp\AndroidManifest.xml") -Raw -Encoding UTF8
$verName = if ($manifestXml -match 'android:versionName="([^"]+)"') { $Matches[1] } else { "unknown" }
$verCode = if ($manifestXml -match 'android:versionCode="([^"]+)"') { $Matches[1] } else { "0" }
$hotManifest = Get-Content (Join-Path $hotDir "manifest.json") -Raw -Encoding UTF8 | ConvertFrom-Json
$hotVer = $hotManifest.hotVersion
$changelog = $hotManifest.changelog
$buildUtc = (Get-Date).ToUniversalTime().ToString("yyyy-MM-dd HH:mm 'UTC'")
$versionedApkName = "StickS3Companion-v${verName}.apk"
$versionedApkPath = Join-Path $root "build\$versionedApkName"
Copy-Item -Path $apk -Destination $versionedApkPath -Force

# Remove older versioned APKs on release so only the latest stays attached
$existingAssets = & $ghCmd release view $ReleaseTag -R $Repo --json assets --jq '.assets[].name' 2>$null
if ($LASTEXITCODE -eq 0 -and $existingAssets) {
    foreach ($a in ($existingAssets -split "`r?`n")) {
        $a = $a.Trim()
        if ($a -match '^StickS3Companion-v.*\.apk$' -and $a -ne $versionedApkName) {
            Write-Host "Xoa asset APK cu: $a" -ForegroundColor DarkYellow
            & $ghCmd release delete-asset $ReleaseTag $a -R $Repo -y
        }
    }
}

# Upload APK + versioned APK + firmware to GitHub Release using gh plugin launcher
$assets = @(
    $apk,
    $versionedApkPath,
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

$notes = @"
## StickS3 Companion v${verName} (code ${verCode})
- **Hot Script:** v${hotVer}
- **Build time:** ${buildUtc}
- **OTA URL:** https://hieungx1942.github.io/StickS3-Print
- **Changelog:** ${changelog}

### Assets
- ``${versionedApkName}`` & ``StickS3Companion.apk`` (Android Companion APK)
- ``bootloader.bin``, ``partitions.bin``, ``boot_app0.bin``, ``firmware.bin`` (M5Stack StickS3 Firmware)
"@

& $ghCmd release edit $ReleaseTag -R $Repo --latest --title "StickS3 Companion v${verName} (code ${verCode})" --notes $notes
if ($LASTEXITCODE -ne 0) {
    throw "Cap nhat tieu de/ghi chu release that bai!"
}
Write-Host "Da cap nhat Release '$ReleaseTag' thanh StickS3 Companion v${verName} (code ${verCode})!" -ForegroundColor Green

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
