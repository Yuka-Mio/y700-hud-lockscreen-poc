param([switch]$BuildOnly)
$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$sdk = 'C:\Android\Sdk'
$bt = "$sdk\build-tools\36.0.0"
$androidJar = "$sdk\platforms\android-36\android.jar"
$adb = "$sdk\platform-tools\adb.exe"

Push-Location $root
try {
$srcMain = "app\src\main"
$buildDir = "build"
$genDir = "$buildDir\gen"
$objDir = "$buildDir\obj"
$dexDir = "$buildDir\dex"
$resFlatDir = "$buildDir\res_flat"

New-Item -ItemType Directory -Force -Path $genDir, $objDir, $dexDir, $resFlatDir | Out-Null

# 1. Verify official Endfield A.I.C. voice audio assets exist in res/raw
foreach ($vf in @("entering_core_aic_area.mp3", "alert_insufficient_power.m4a", "supplies_have_arrived.m4a")) {
  $vp = "$srcMain\res\raw\$vf"
  if (-not (Test-Path $vp)) { throw "Missing Endfield voice asset: $vp" }
  Write-Host "[1/6] Using Endfield voice: $vf ($((Get-Item $vp).Length) bytes)"
}

# 2. Compile resources with aapt2 (using relative paths to avoid non-ASCII path issues)
& "$bt\aapt2.exe" compile --dir "$srcMain\res" -o "$resFlatDir\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }
& "$bt\aapt2.exe" link `
  -I $androidJar `
  --manifest "$srcMain\AndroidManifest.xml" `
  -A "$srcMain\assets" `
  --java $genDir `
  -o "$buildDir\unsigned.apk" `
  "$resFlatDir\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }
Write-Host "[2/6] aapt2 compile & link complete"

# 3. Compile Java sources
$javaFiles = @(Get-ChildItem "$srcMain\java" -Recurse -Filter "*.java" | ForEach-Object { Resolve-Path -Relative $_.FullName }) +
             @(Get-ChildItem $genDir -Recurse -Filter "*.java" | ForEach-Object { Resolve-Path -Relative $_.FullName })
& javac --release 17 -encoding UTF-8 -classpath $androidJar -d $objDir @javaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }
Write-Host "[3/6] javac compiled $($javaFiles.Count) files"

# 4. Convert .class to classes.dex with d8
$classFiles = Get-ChildItem $objDir -Recurse -Filter "*.class" | ForEach-Object { Resolve-Path -Relative $_.FullName }
& "$bt\d8.bat" --min-api 33 --lib $androidJar --output $dexDir @classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }
Write-Host "[4/6] d8 generated classes.dex"

# 5. Normalize Windows backslash asset paths to '/' AND add classes.dex into APK
Add-Type -AssemblyName System.IO.Compression.FileSystem
$unsignedFull = (Resolve-Path "$buildDir\unsigned.apk").Path
$dexFull = (Resolve-Path "$dexDir\classes.dex").Path
$zip = [System.IO.Compression.ZipFile]::Open($unsignedFull, 'Update')

# Fix aapt2 Windows bug: entries like 'assets/endfield\foo.png' must be 'assets/endfield/foo.png'
$badEntries = @($zip.Entries | Where-Object { $_.FullName -like '*\*' })
foreach ($bad in $badEntries) {
  $fixedName = $bad.FullName -replace '\\', '/'
  $ms = New-Object System.IO.MemoryStream
  $s = $bad.Open()
  $s.CopyTo($ms)
  $s.Dispose()
  $bad.Delete()
  $level = if ($fixedName -match '\.(png|jpg|webp|ogg|wav|mp3|m4a|ttf)$') {
    [System.IO.Compression.CompressionLevel]::NoCompression
  } else {
    [System.IO.Compression.CompressionLevel]::Optimal
  }
  $newEntry = $zip.CreateEntry($fixedName, $level)
  $ns = $newEntry.Open()
  $ms.Position = 0
  $ms.CopyTo($ns)
  $ns.Dispose()
  $ms.Dispose()
}

$existing = $zip.GetEntry('classes.dex')
if ($existing) { $existing.Delete() }
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $dexFull, 'classes.dex', 'Optimal') | Out-Null

# Bundle native ARM64 Vulkan EndfieldHUD.exe Watch engine (.so) + shell packet + SPV shaders
$portDir = 'C:\Users\暮霞凌空\.gemini\antigravity\scratch\endfield-android-port'
$nativeSo = "$portDir\build\libendfield_watch.so"
if (Test-Path $nativeSo) {
  $soEntryName = 'lib/arm64-v8a/libendfield_watch.so'
  $exSo = $zip.GetEntry($soEntryName)
  if ($exSo) { $exSo.Delete() }
  [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $nativeSo, $soEntryName, 'Optimal') | Out-Null
  Write-Host "[5a/6] Bundled lib/arm64-v8a/libendfield_watch.so"

  $shellSrc = "$portDir\portable\EndfieldHUD\resources\shell"
  $shellFiles = @(Get-Item "$shellSrc\catalog.ehscene") + @(Get-ChildItem "$shellSrc\runtime-input" -Recurse -File)
  foreach ($sf in $shellFiles) {
    $rel = $sf.FullName.Substring($shellSrc.Length + 1) -replace '\\', '/'
    $entryName = "assets/endfield_shell/$rel"
    $ex = $zip.GetEntry($entryName)
    if ($ex) { $ex.Delete() }
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $sf.FullName, $entryName, 'Optimal') | Out-Null
  }
  $spvSrc = "$portDir\upstream\shaders"
  foreach ($spv in (Get-ChildItem "$spvSrc" -Filter "*.spv" -File)) {
    $entryName = "assets/endfield_spv/$($spv.Name)"
    $ex = $zip.GetEntry($entryName)
    if ($ex) { $ex.Delete() }
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $spv.FullName, $entryName, 'Optimal') | Out-Null
  }
  Write-Host "[5b/6] Bundled EndfieldHUD.exe shell packet ($($shellFiles.Count) files) + 8 Vulkan SPV shaders into APK assets"
}
$zip.Dispose()

& "$bt\zipalign.exe" -f 4 "$buildDir\unsigned.apk" "$buildDir\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

$keystore = "$buildDir\debug.keystore"
if (-not (Test-Path $keystore)) {
  $existingAndroidDebug = "$env:USERPROFILE\.android\debug.keystore"
  if (Test-Path $existingAndroidDebug) {
    Copy-Item $existingAndroidDebug $keystore
  } else {
    $keytool = (Get-Command keytool -ErrorAction SilentlyContinue).Source
    if (-not $keytool) {
      $keytool = Get-ChildItem "C:\Program Files\Java" -Filter "keytool.exe" -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty FullName
    }
    if (-not $keytool) { throw "keytool.exe not found" }
    & $keytool -genkeypair -v -keystore $keystore -storepass android -alias androiddebugkey -keypass android `
      -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Y700HudPoc,O=Local,C=CN" 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
  }
}
$finalApk = "$buildDir\y700-hud-poc.apk"
& "$bt\apksigner.bat" sign --ks $keystore --ks-pass pass:android --key-pass pass:android --out $finalApk "$buildDir\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }
Write-Host "[5/6] Signed APK ready: $finalApk ($((Get-Item $finalApk).Length) bytes)"
if ($BuildOnly) {
  Write-Host "[6/6] BuildOnly mode: skipped adb install (ready for next device connection)"
  return
}

# 6. Install to connected Y700 and grant non-root runtime/appops permissions
& $adb install -r $finalApk
if ($LASTEXITCODE -ne 0) { throw "adb install failed" }
& $adb shell appops set com.y700.hudlock.poc SYSTEM_ALERT_WINDOW allow
& $adb shell appops set com.y700.hudlock.poc WRITE_SETTINGS allow
& $adb shell pm grant com.y700.hudlock.poc android.permission.POST_NOTIFICATIONS
& $adb shell pm grant com.y700.hudlock.poc android.permission.RECORD_AUDIO
& $adb shell cmd notification disallow_listener com.y700.hudlock.poc/com.y700.hudlock.poc.HudNotificationListener
& $adb shell cmd notification allow_listener com.y700.hudlock.poc/com.y700.hudlock.poc.HudNotificationListener
& $adb shell cmd notification allow_dnd com.y700.hudlock.poc
& $adb shell dumpsys deviceidle whitelist +com.y700.hudlock.poc
Write-Host "[6/6] Installed and granted permissions (no system files modified)"
} finally {
  Pop-Location
}
