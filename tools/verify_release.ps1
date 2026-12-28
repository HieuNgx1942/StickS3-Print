$ErrorActionPreference = "Stop"
$root = "d:\Stick S3 Print"

function Assert-True($cond, $msg) {
  if (-not $cond) {
    Write-Error "VERIFY FAIL: $msg"
    exit 1
  }
  Write-Output "  [OK] $msg"
}

# Returns the brace-balanced body of the first function whose signature matches $sigRegex
function Get-FuncBody([string]$text, [string]$sigRegex) {
  $m = [regex]::Match($text, $sigRegex)
  if (-not $m.Success) { return $null }
  $start = $text.IndexOf('{', $m.Index + $m.Length)
  if ($start -lt 0) { return $null }
  $depth = 0
  for ($i = $start; $i -lt $text.Length; $i++) {
    $ch = $text[$i]
    if ($ch -eq '{') { $depth++ }
    elseif ($ch -eq '}') {
      $depth--
      if ($depth -eq 0) { return $text.Substring($start, $i - $start + 1) }
    }
  }
  return $null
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
Assert-True ($dl -match 'delay\(1\);|yield\(\);') "doc_layout.cpp yields to FreeRTOS watchdog during layout"

# 4. StickS3MathReader.ino output_power = false
$ino = Get-Content "$root\StickS3MathReader\StickS3MathReader.ino" -Raw
Assert-True ($ino -match 'cfg\.output_power\s*=\s*false') "StickS3MathReader.ino keeps cfg.output_power = false"
Assert-True ($ino -match 'heap_caps_malloc_extmem_enable\s*\(') "StickS3MathReader.ino routes large mallocs to PSRAM (heap_caps_malloc_extmem_enable)"
Assert-True ($ino -match 'cfg\.internal_rtc\s*=\s*false') "StickS3MathReader.ino disables RTC for lightweight boot/RAM (cfg.internal_rtc = false)"
Assert-True ($ino -match 'Serial\.setRxBufferSize\s*\(\s*4096\s*\)') "StickS3MathReader.ino expands USB-C HWCDC RX buffer to 4096 B"

# 4b. v3.7 PSRAM canvas + 24h auto-purge + fast USB-C raw streaming
Assert-True ($ui -match 'g_canvas\.setPsram\(true\)') "ui_app.cpp allocates g_canvas in PSRAM"
$stor = Get-Content "$root\StickS3MathReader\storage.cpp" -Raw
$sp = Get-Content "$root\StickS3MathReader\serial_proto.cpp" -Raw
Assert-True ($stor -match 'advanceDocAgesAndPurge') "storage.cpp implements advanceDocAgesAndPurge (24h uptime-age purge)"
Assert-True ($ui -match 'advanceDocAgesAndPurge') "ui_app.cpp calls advanceDocAgesAndPurge"
Assert-True ($sp -match 'bool\s+isReceivingRaw\s*\(') "serial_proto.cpp exposes isReceivingRaw()"
Assert-True ($ui -match 'SerialProto::isReceivingRaw\(\)') "ui_app.cpp stays awake and fast-polls during raw USB-C transfers"
Assert-True ($sp -match 'equalsIgnoreCase\("POWEROFF"\)') "serial_proto.cpp supports POWEROFF command"
Assert-True ($ui -match 'M5\.Power\.powerOff\(\)') "ui_app.cpp invokes M5.Power.powerOff() for cool shutdown"

# 4c. ble_link.cpp never free(g_rxBuf) inside a critical section
$bl = Get-Content "$root\StickS3MathReader\ble_link.cpp" -Raw
$critFree = $false
foreach ($cm in [regex]::Matches($bl, 'portENTER_CRITICAL\s*\([^)]*\)([\s\S]*?)portEXIT_CRITICAL')) {
  if ($cm.Groups[1].Value -match 'free\s*\(\s*g_rxBuf\s*\)') { $critFree = $true }
}
Assert-True (-not $critFree) "ble_link.cpp never calls free(g_rxBuf) inside portENTER_CRITICAL"

# 4d. DocLayout::build() yields with delay(1)
$buildBody = Get-FuncBody $dl 'void\s+(DocLayout::)?build\s*\(\s*const\s+String&\s*docName'
Assert-True ($buildBody -ne $null) "doc_layout.cpp defines DocLayout::build()"
Assert-True ($buildBody -match 'delay\(1\)') "doc_layout.cpp DocLayout::build() calls delay(1) to feed watchdog"

# 4e. Zero Chibi Pet & zero RTC/time-sync symbols in firmware & Android sources
$petPat = 'renderChibiPet|stepPetMovement|swShowPet|setPetEnabledOnS3|setPetEnabledOverUsb'
$petFiles = @(Get-ChildItem "$root\StickS3MathReader" -Include *.cpp,*.h,*.ino -Recurse -File) +
            @(Get-ChildItem "$root\AndroidApp\src" -Include *.java -Recurse -File)
$petHits = @($petFiles | Select-String -Pattern $petPat)
foreach ($h in $petHits) { Write-Output "    pet symbol: $($h.Filename):$($h.LineNumber)" }
Assert-True ($petHits.Count -eq 0) "Zero Chibi Pet symbols in firmware and Android sources"
$rtcPat = 'M5\.Rtc|syncRtcTime|setTimeSyncCallback|syncTimeOverUsb|sendTimeBestEffort'
$rtcHits = @($petFiles | Select-String -Pattern $rtcPat)
foreach ($h in $rtcHits) { Write-Output "    rtc symbol: $($h.Filename):$($h.LineNumber)" }
Assert-True ($rtcHits.Count -eq 0) "Zero RTC/time-sync symbols in firmware and Android sources"

# 5. RemoteDebugBridge + MainActivity UI-thread safety
$rdb = Get-Content "$root\AndroidApp\src\com\sticks3\companion\RemoteDebugBridge.java" -Raw
Assert-True ($rdb -match 'Looper\.getMainLooper\(\)') "RemoteDebugBridge.java posts FW flash callbacks on main thread"
Assert-True ($rdb -match 'isValidFwBin') "RemoteDebugBridge.java validates firmware binary magic headers"

$ma = Get-Content "$root\AndroidApp\src\com\sticks3\companion\MainActivity.java" -Raw
Assert-True ($ma -match 'runUsbAction[\s\S]{0,1200}runOnUiThread') "MainActivity.java runUsbAction updates UI on main thread"
Assert-True ($ma -match 'detachWebView') "MainActivity.java detaches shared WebView safely without killing background mode"

# 5b. v3.8 Background BLE, Whitelist & Shizuku deep keep-alive checks
$amx = Get-Content "$root\AndroidApp\AndroidManifest.xml" -Raw
Assert-True ($amx -match 'FOREGROUND_SERVICE_CONNECTED_DEVICE') "AndroidManifest declares FOREGROUND_SERVICE_CONNECTED_DEVICE"
Assert-True ($amx -match 'POST_NOTIFICATIONS') "AndroidManifest declares POST_NOTIFICATIONS"
Assert-True ($amx -match 'RECEIVE_BOOT_COMPLETED') "AndroidManifest declares RECEIVE_BOOT_COMPLETED"
Assert-True ($amx -match 'REQUEST_IGNORE_BATTERY_OPTIMIZATIONS') "AndroidManifest declares REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"
Assert-True ($amx -match 'moe\.shizuku\.privileged\.api') "AndroidManifest queries Shizuku manager package"
Assert-True ($amx -match 'rikka\.shizuku\.ShizukuProvider') "AndroidManifest registers ShizukuProvider"
Assert-True ($amx -match 'StickS3BackgroundService[\s\S]{0,140}connectedDevice') "AndroidManifest registers StickS3BackgroundService as connectedDevice"
Assert-True ($amx -match 'SystemBootReceiver') "AndroidManifest registers SystemBootReceiver"

$bmj = Get-Content "$root\AndroidApp\src\com\sticks3\companion\BleManager.java" -Raw
Assert-True ($bmj -match 'KEY_LAST_S3_MAC') "BleManager.java persists last StickS3 MAC"
Assert-True ($bmj -match 'connectGatt\(ctx,\s*true,\s*gattCb') "BleManager.java uses GATT autoConnect=true for background standby"

$szb = Get-Content "$root\AndroidApp\src\com\sticks3\companion\ShizukuBridge.java" -Raw
Assert-True ($szb -match 'attachApplicationV13') "ShizukuBridge.java implements attachApplicationV13 handshake"
Assert-True ($szb -match 'deviceidle whitelist') "ShizukuBridge.java manages Doze deviceidle whitelist"
Assert-True ($szb -match 'RUN_ANY_IN_BACKGROUND') "ShizukuBridge.java manages AppOps RUN_ANY_IN_BACKGROUND"
Assert-True ($szb -match 'restrict-background-whitelist') "ShizukuBridge.java manages NetPolicy restrict-background-whitelist"

$core = Get-Content "$root\AndroidApp\src\com\sticks3\companion\StickS3Core.java" -Raw
Assert-True ($core -match 'onRenderProcessGone') "StickS3Core.java recovers from WebView renderer kill"
Assert-True ($core -match 'webPageLoaded') "StickS3Core.java guards cold WebView race with webPageLoaded"
Assert-True ($core -match 'getUsbFallback') "StickS3Core.java falls back to USB-C when BLE is offline"
$coreCode = (Get-Content "$root\AndroidApp\src\com\sticks3\companion\StickS3Core.java" | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
Assert-True ($coreCode -notmatch '\.setCookie\(') "StickS3Core.java never calls CookieManager.setCookie()"

# 5c. v3.9 Critical audit regression guards
Assert-True ($dl -match 'if \(i > start\)') "doc_layout.cpp guarantees forward progress on unclosed $/\\( tokens"
$oc = Get-Content "$root\AndroidApp\src\com\sticks3\companion\OfficeConverter.java" -Raw
Assert-True ($oc -match 'MAX_ZIP_TOTAL_BYTES') "OfficeConverter.java enforces zip-bomb total byte cap"
Assert-True ($oc -notmatch 'while\s*\(!\(ev == XmlPullParser\.END_TAG') "OfficeConverter.java checks END_DOCUMENT on every inner XML loop"
Assert-True ($bmj -match 'gatt != g') "BleManager.java ignores stale GATT disconnect callbacks"
Assert-True ($bmj -match 'scanTimeoutTask') "BleManager.java cancels previous scan timeout before rescheduling"
$gbjs = Get-Content "$root\AndroidApp\assets\hot\gemini_bridge.js" -Raw
Assert-True ($gbjs -notmatch 'rawText\.length < 2') "gemini_bridge.js allows 1-char MCQ replies (rawText)"
Assert-True ($gbjs -notmatch 'currentText\.length < 2') "gemini_bridge.js allows 1-char MCQ replies (currentText)"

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
  "$root\AndroidApp\src\com\sticks3\companion\StickS3Core.java",
  "$root\AndroidApp\src\com\sticks3\companion\StickS3BackgroundService.java",
  "$root\AndroidApp\src\com\sticks3\companion\SystemBootReceiver.java",
  "$root\AndroidApp\src\com\sticks3\companion\ShizukuBridge.java",
  "$root\AndroidApp\src\com\sticks3\companion\BackgroundWhitelistHelper.java",
  "$root\AndroidApp\src\rikka\shizuku\ShizukuProvider.java",
  "$root\AndroidApp\src\moe\shizuku\api\BinderContainer.java",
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
$axmlVer = [regex]::Match($axml, 'android:versionName="([^"]+)"').Groups[1].Value
Assert-True ($axmlVer -ne '') "AndroidManifest declares versionName ($axmlVer)"
Assert-True ($hotJava -match "NATIVE_VERSION_NAME = `"$([regex]::Escape($axmlVer))`";") "HotUpdater NATIVE_VERSION_NAME matches AndroidManifest ($axmlVer)"

Write-Output "=== [2/4] Compile StickS3 Firmware ==="
& "$root\.tools\arduino-cli\arduino-cli.exe" --config-file "$root\.tools\arduino-cli.yaml" compile --fqbn m5stack:esp32:m5stack_sticks3 --output-dir "$root\build_out" "$root\StickS3MathReader"
if ($LASTEXITCODE -ne 0) { Write-Error "Firmware compile failed!"; exit $LASTEXITCODE }
# Remove stale *_flashed.bin (esptool v5.3.0 fast-reflash bug reuses them and skips real writes)
$stale = @(Get-ChildItem "$root\build_out" -Filter '*_flashed.bin' -File -ErrorAction SilentlyContinue)
foreach ($sf in $stale) { Remove-Item $sf.FullName -Force; Write-Output "  removed stale $($sf.Name)" }
Assert-True (@(Get-ChildItem "$root\build_out" -Filter '*_flashed.bin' -File -ErrorAction SilentlyContinue).Count -eq 0) "No stale *_flashed.bin left in build_out"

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
Write-Output "ALL RELEASE CHECKS PASSED (v$($axmlVer) / code $($manifestJson.latestNativeVersion) / hot v$($manifestJson.hotVersion))!"
