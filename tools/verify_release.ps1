$ErrorActionPreference = "Stop"
$root = "d:\Stick S3 Print"

function Assert-True($cond, $msg) {
  if (-not $cond) {
    Write-Error "VERIFY FAIL: $msg"
    exit 1
  }
  Write-Output "  [OK] $msg"
}

Write-Output "=== [1/4] Static Anti-Bootloop & Regression Checks ==="

# 1. math_engine.cpp bounds checks
$math = Get-Content "$root\StickS3MathReader\math_engine.cpp" -Raw
Assert-True ($math -match 'validNode\(expr,') "math_engine.cpp guards node accesses with validNode()"
Assert-True ($math -match 'return \(a >= 0\) \? a : makeText\("", false, false\);') "math_engine.cpp parseSubOrGroup() never returns < 0"

# 2. ui_app.cpp poison-doc guard + safeMode + no BtnPWR
$ui = Get-Content "$root\StickS3MathReader\ui_app.cpp" -Raw
Assert-True ($ui -match 'g_rtcInDocBuild = 1;') "ui_app.cpp sets g_rtcInDocBuild poison-doc guard"
Assert-True ($ui -match 'if \(safeMode\)\s*\{\s*//[^\r\n]*\s*showEmptyState\(\);') "ui_app.cpp Safe Mode jumps directly to showEmptyState()"
Assert-True ($ui -notmatch 'M5\.BtnPWR') "ui_app.cpp never binds app logic to M5.BtnPWR"

# 3. doc_layout.cpp yields to watchdog
$dl = Get-Content "$root\StickS3MathReader\doc_layout.cpp" -Raw
Assert-True ($dl -match 'yield\(\);') "doc_layout.cpp yields to FreeRTOS watchdog during layout"

# 4. StickS3MathReader.ino output_power = false
$ino = Get-Content "$root\StickS3MathReader\StickS3MathReader.ino" -Raw
Assert-True ($ino -match 'cfg\.output_power\s*=\s*false') "StickS3MathReader.ino keeps cfg.output_power = false"

# 5. RemoteDebugBridge + MainActivity UI-thread safety
$rdb = Get-Content "$root\AndroidApp\src\com\sticks3\companion\RemoteDebugBridge.java" -Raw
Assert-True ($rdb -match 'Looper\.getMainLooper\(\)') "RemoteDebugBridge.java posts FW flash callbacks on main thread"
Assert-True ($rdb -match 'isValidFwBin') "RemoteDebugBridge.java validates firmware binary magic headers"

$ma = Get-Content "$root\AndroidApp\src\com\sticks3\companion\MainActivity.java" -Raw
Assert-True ($ma -match 'runUsbAction[\s\S]{0,1200}runOnUiThread') "MainActivity.java runUsbAction updates UI on main thread"

# 6. AiSessionCache.java cookie DB safety (ignore comments)
$ascCode = (Get-Content "$root\AndroidApp\src\com\sticks3\companion\AiSessionCache.java" | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
Assert-True ($ascCode -notmatch '\.setCookie\(') "AiSessionCache.java never calls CookieManager.setCookie()"

# 7. Zero emojis across key source/config files
$emojiPat = '[\uD83C-\uDBFF][\uDC00-\uDFFF]|[\u2600-\u27BF]|[\u2B50-\u2B55]'
$scanFiles = @(
  "$root\StickS3MathReader\ui_app.cpp",
  "$root\StickS3MathReader\doc_layout.cpp",
  "$root\StickS3MathReader\math_engine.cpp",
  "$root\StickS3MathReader\diagram_engine.cpp",
  "$root\AndroidApp\src\com\sticks3\companion\GlassUi.java",
  "$root\AndroidApp\src\com\sticks3\companion\GlassIcons.java",
  "$root\AndroidApp\src\com\sticks3\companion\WallpaperCropView.java",
  "$root\AndroidApp\src\com\sticks3\companion\MainActivity.java",
  "$root\AndroidApp\assets\hot\manifest.json",
  "$root\AndroidApp\assets\hot\config.json"
)
$emojiHits = @()
foreach ($f in $scanFiles) {
  $m = Select-String -Path $f -Pattern $emojiPat -AllMatches
  if ($m) { $emojiHits += $m }
}
Assert-True ($emojiHits.Count -eq 0) "Zero emojis in UI source and config files"

# 8. Version & JSON consistency
$manifestJson = Get-Content "$root\AndroidApp\assets\hot\manifest.json" -Raw | ConvertFrom-Json
$null = Get-Content "$root\AndroidApp\assets\hot\config.json" -Raw | ConvertFrom-Json
$axml = Get-Content "$root\AndroidApp\AndroidManifest.xml" -Raw
$hotJava = Get-Content "$root\AndroidApp\src\com\sticks3\companion\HotUpdater.java" -Raw
Assert-True ($axml -match "android:versionCode=`"$($manifestJson.latestNativeVersion)`"") "AndroidManifest versionCode matches manifest.json ($($manifestJson.latestNativeVersion))"
Assert-True ($hotJava -match "NATIVE_VERSION_CODE = $($manifestJson.latestNativeVersion);") "HotUpdater NATIVE_VERSION_CODE matches manifest.json ($($manifestJson.latestNativeVersion))"

Write-Output "=== [2/4] Compile StickS3 Firmware ==="
& "$root\.tools\arduino-cli\arduino-cli.exe" --config-file "$root\.tools\arduino-cli.yaml" compile --fqbn m5stack:esp32:m5stack_sticks3 --output-dir "$root\build_out" "$root\StickS3MathReader"
if ($LASTEXITCODE -ne 0) { Write-Error "Firmware compile failed!"; exit $LASTEXITCODE }

Write-Output "=== [3/4] Build & Sign Android APK ==="
powershell -NoProfile -ExecutionPolicy Bypass -File "$root\AndroidApp\build_apk.ps1"
if ($LASTEXITCODE -ne 0) { Write-Error "APK build failed!"; exit $LASTEXITCODE }

Write-Output "=== [4/4] Verify zipalign & Sync OTA/docs ==="
$za = "$root\.tools\android-sdk\build-tools\34.0.0\zipalign.exe"
$zaOut = & $za -c -v 4 "$root\build\StickS3Companion.apk" | Out-String
Assert-True ($zaOut -match "resources\.arsc \(OK\)") "APK resources.arsc aligned"
Assert-True ($zaOut -match "Verification succesful") "APK zipalign verified"

foreach ($dest in @("$root\ota", "$root\docs")) {
  Copy-Item "$root\build_out\StickS3MathReader.ino.bootloader.bin" "$dest\fw\bootloader.bin" -Force
  Copy-Item "$root\build_out\StickS3MathReader.ino.partitions.bin" "$dest\fw\partitions.bin" -Force
  Copy-Item "$root\build_out\StickS3MathReader.ino.bin" "$dest\fw\firmware.bin" -Force
  Copy-Item "$root\AndroidApp\assets\hot\manifest.json" "$dest\manifest.json" -Force
  Copy-Item "$root\AndroidApp\assets\hot\config.json" "$dest\config.json" -Force
  Copy-Item "$root\AndroidApp\assets\hot\gemini_bridge.js" "$dest\gemini_bridge.js" -Force
}
Write-Output "ALL RELEASE CHECKS PASSED (v3.5 / code $($manifestJson.latestNativeVersion) / hot v$($manifestJson.hotVersion))!"
