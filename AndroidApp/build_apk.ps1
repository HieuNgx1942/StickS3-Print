$ErrorActionPreference = "Stop"

$env:JAVA_HOME = "C:\Users\Hieu\tools\jdk-25"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"

$appDir     = "d:\Stick S3 Print\AndroidApp"
$sdkRoot    = "d:\Stick S3 Print\.tools\android-sdk"
$sttDir     = "d:\Stick S3 Print\.tools\stt"
$sherpaJar  = Join-Path $sttDir "aar_extracted\classes.jar"
$kotlinJar  = Join-Path $sttDir "kotlin-stdlib.jar"
$jniLibsDir = Join-Path $appDir "jniLibs"
$btDir      = Join-Path $sdkRoot "build-tools\34.0.0"
$androidJar = Join-Path $sdkRoot "platforms\android-34\android.jar"
$outBuild   = Join-Path $appDir "build"
$genDir     = Join-Path $outBuild "gen"
$clsDir     = Join-Path $outBuild "classes"
$resZip     = Join-Path $outBuild "res.zip"
$unaligned  = Join-Path $outBuild "unaligned.apk"
$aligned    = Join-Path $outBuild "aligned.apk"
$finalApk   = "d:\Stick S3 Print\build\StickS3Companion.apk"
$keystore   = Join-Path $appDir "debug.keystore"

Remove-Item -Recurse -Force $outBuild -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $genDir, $clsDir, "d:\Stick S3 Print\build" | Out-Null

$aapt2     = Join-Path $btDir "aapt2.exe"
$zipalign  = Join-Path $btDir "zipalign.exe"
$apksigner = Join-Path $btDir "apksigner.bat"

Write-Host "[1/5] aapt2 compile..."
& $aapt2 compile --dir (Join-Path $appDir "res") -o $resZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "[2/5] aapt2 link..."
& $aapt2 link -I $androidJar `
    --manifest (Join-Path $appDir "AndroidManifest.xml") `
    -A (Join-Path $appDir "assets") `
    --java $genDir `
    -o $unaligned `
    $resZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[3/5] javac --release 11..."
$cp = "$androidJar;$sherpaJar;$kotlinJar"
$javaFiles = @(Get-ChildItem -Path (Join-Path $appDir "src"), $genDir -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName)
& javac --release 11 -encoding UTF-8 -cp $cp -d $clsDir $javaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[4/5] d8 (R8 9.6.3) + pack classes.dex + arm64-v8a native libs..."
$classFiles = @(Get-ChildItem -Path $clsDir -Recurse -Filter "*.class" | Select-Object -ExpandProperty FullName)
$r8Jar = Join-Path $sdkRoot "r8-9.6.3.jar"
& java -Xmx2g -cp $r8Jar com.android.tools.r8.D8 --min-api 26 --lib $androidJar --output $outBuild $classFiles $sherpaJar $kotlinJar
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Push-Location $outBuild
& jar uf $unaligned "classes.dex"
Pop-Location
if ($LASTEXITCODE -ne 0) { throw "jar uf failed" }

$normApk = Join-Path $outBuild "unaligned_norm.apk"
if (Test-Path $normApk) { Remove-Item -Force $normApk }
& java "d:\Stick S3 Print\tools\fix_apk_zip.java" $unaligned $normApk $jniLibsDir
if ($LASTEXITCODE -ne 0) { throw "fix_apk_zip failed" }
Move-Item -Force $normApk $unaligned

Write-Host "[5/5] zipalign + sign + verify..."
& $zipalign -f -p 4 $unaligned $aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

if (-not (Test-Path $keystore)) {
    & keytool -genkeypair -v -keystore $keystore -storepass android -alias androiddebugkey -keypass android `
        -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=StickS3,O=Local,C=VN"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

& $apksigner sign --ks $keystore --ks-pass pass:android --key-pass pass:android --out $finalApk $aligned
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

& $apksigner verify --verbose $finalApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

$sz = (Get-Item $finalApk).Length
$mb = [math]::Round($sz / 1MB, 2)
Write-Host "APK READY: $finalApk ($sz bytes / $mb MB)" -ForegroundColor Green

# Sync OTA folder for direct Hot-Update & 1-tap APK updates
$otaDir = "d:\Stick S3 Print\ota"
New-Item -ItemType Directory -Force -Path $otaDir | Out-Null
Copy-Item -Path (Join-Path $appDir "assets\hot\*") -Destination $otaDir -Force
Copy-Item -Path $finalApk -Destination (Join-Path $otaDir "StickS3Companion.apk") -Force
Write-Host "OTA SYNCED: $otaDir" -ForegroundColor Cyan
