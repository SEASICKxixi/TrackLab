#Requires -Version 7.0
[CmdletBinding()]
param(
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$GradleHome = $env:GRADLE_HOME,
    [string]$BuildTools = '36.1.0',
    [switch]$TestOnly,
    [switch]$SkipTests
)
$ErrorActionPreference='Stop'
if ($TestOnly -and $SkipTests) { throw 'Use -TestOnly or -SkipTests, not both.' }
$work = Join-Path $env:LOCALAPPDATA 'TrackLab\MobileBuild'
$cache = Join-Path $work 'deps'
$run = Join-Path $work ('runs\' + [guid]::NewGuid().ToString('N'))
New-Item -Force -ItemType Directory -Path $cache,$run | Out-Null

# Pin the compiler to the one shipped in the Gradle 9.4.1 distribution. No
# Android Gradle plugin resolution or additional Kotlin installation required.
if (!$GradleHome) {
    $userHome = if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { Join-Path $env:USERPROFILE '.gradle' }
    $found = Get-ChildItem "$userHome\wrapper\dists\gradle-9.4.1-*\*\gradle-9.4.1\bin\gradle.bat" -File -ErrorAction SilentlyContinue |
        Select-Object -First 1 -ExpandProperty FullName
    if (!$found) { $found = (Get-Command gradle.bat -CommandType Application -ErrorAction SilentlyContinue).Source }
    if ($found) { $GradleHome=Split-Path (Split-Path $found) }
}
if (!$GradleHome -or !(Test-Path -LiteralPath "$GradleHome\lib\kotlin-compiler-embeddable-2.3.0.jar")) {
    throw 'Install Gradle 9.4.1 and pass -GradleHome pointing to the extracted gradle-9.4.1 directory.'
}
$lib = Join-Path $GradleHome 'lib'
$javaBin = if ($env:JAVA_HOME -and (Test-Path -LiteralPath "$env:JAVA_HOME\bin\javac.exe")) {
    Join-Path $env:JAVA_HOME 'bin'
} else { Split-Path (Get-Command javac.exe -CommandType Application -ErrorAction Stop).Source }
$java = Join-Path $javaBin 'java.exe'

function Invoke-TrackLabTool([string]$Executable, [string[]]$Arguments) {
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Build failed: $(Split-Path $Executable -Leaf) returned $LASTEXITCODE." }
}

function Get-TrackLabJar([string]$Path, [string]$Sha256) {
    $name = Split-Path $Path -Leaf
    $dest = Join-Path $cache $name
    if ((Test-Path -LiteralPath $dest) -and (Get-FileHash -LiteralPath $dest).Hash -eq $Sha256) { return $dest }
    $temp = Join-Path $run $name
    foreach ($origin in 'https://repo.maven.apache.org/maven2','https://maven-central.storage-download.googleapis.com/maven2','https://maven.aliyun.com/repository/central') {
        try {
            Invoke-WebRequest -Uri "$origin/$Path" -OutFile $temp -TimeoutSec 40 -ErrorAction Stop
            if ((Get-FileHash -LiteralPath $temp).Hash -ne $Sha256) { throw "SHA-256 mismatch: $name" }
            [IO.File]::Move($temp,$dest,$true)
            return $dest
        } catch { Write-Warning "$origin - $($_.Exception.Message)" }
    }
    throw "Cannot obtain a verified $name. Expected SHA-256: $Sha256."
}

$jts = Get-TrackLabJar 'org/locationtech/jts/jts-core/1.20.0/jts-core-1.20.0.jar' '6A783D8F9DBA3D3CF7265435F134402F63C05838AA6CBCC4297AD3A5B2842BAF'
# Build Tools 36.1.0 includes D8 9.0.3-dev, which can read metadata through
# Kotlin 2.2. Use matching language, API and runtime versions for both targets.
$stdlib = Get-TrackLabJar 'org/jetbrains/kotlin/kotlin-stdlib/2.2.21/kotlin-stdlib-2.2.21.jar' '6558A3D233DA56A20934B32159F9DB5F86ED5816EF098F78A2C223DC6ABB79DD'
$kotlinc = @('-Xmx1g','-Dfile.encoding=UTF-8','-cp',"$lib\*",'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib','-no-reflect','-jvm-target','1.8','-language-version','2.2','-api-version','2.2')
if (!$SkipTests) {
    # org.json is part of Android. The JVM-only jar must never enter the APK.
    $json = Get-TrackLabJar 'org/json/json/20250517/json-20250517.jar' '3EA61B2A06E31EDF1C91134FE9106B0EBB16628BE169F3DB75BC7A2B06B45796'
    $classpath="$stdlib;$jts;$json"
    $tests=Join-Path $run 'tests.jar'
    Invoke-TrackLabTool $java ($kotlinc + @('-classpath',$classpath,'-d',$tests,
        "$PSScriptRoot\src\dev\tracklab\mobile\core","$PSScriptRoot\tests"))
    Invoke-TrackLabTool $java @('-Dfile.encoding=UTF-8','-cp',"$tests;$classpath",'CoreTestsKt')
}
if ($TestOnly) { return }

if (!$Sdk) { $Sdk=$env:ANDROID_SDK_ROOT }
if (!$Sdk) { $Sdk=Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (!(Test-Path -LiteralPath "$Sdk\platforms\android-36\android.jar") -and (Test-Path -LiteralPath 'E:\Android\SDK\platforms\android-36\android.jar')) { $Sdk='E:\Android\SDK' }
$android = Join-Path $Sdk 'platforms\android-36\android.jar'
$tools = Join-Path $Sdk "build-tools\$BuildTools"
if (!(Test-Path -LiteralPath $android) -or !(Test-Path -LiteralPath "$tools\aapt2.exe")) {
    throw "Install Android SDK Platform 36 and Build Tools $BuildTools or supply -Sdk."
}
$classes=Join-Path $run 'classes'
$dex=Join-Path $run 'dex'
$generated=Join-Path $run 'generated'
New-Item -ItemType Directory -Force -Path $classes,$generated,$dex | Out-Null
$link=@('link','-I',$android,'-o',"$run\unsigned.apk",'--manifest',"$PSScriptRoot\AndroidManifest.xml",'--java',$generated)
if (Test-Path -LiteralPath "$PSScriptRoot\res") {
    Invoke-TrackLabTool "$tools\aapt2.exe" @('compile','--dir',"$PSScriptRoot\res",'-o',"$run\resources.zip")
    $link += "$run\resources.zip"
}
Invoke-TrackLabTool "$tools\aapt2.exe" $link
$rClasses=@((Get-ChildItem -LiteralPath $generated -Filter 'R.java' -Recurse -File).FullName)
if ($rClasses.Count -gt 0) {
    Invoke-TrackLabTool "$javaBin\javac.exe" (@('-encoding','UTF-8','--release','8','-d',$classes) + $rClasses)
}
Invoke-TrackLabTool $java ($kotlinc + @('-classpath',"$stdlib;$android;$jts;$classes",'-d',$classes,"$PSScriptRoot\src"))
Invoke-TrackLabTool "$javaBin\jar.exe" @('cf',"$run\app.jar",'-C',$classes,'.')
Invoke-TrackLabTool $java @('-Xmx1g','-cp',"$tools\lib\d8.jar",'com.android.tools.r8.D8','--min-api','30',
    '--lib',$android,'--output',$dex,"$run\app.jar",$stdlib,$jts)
# jar normalizes Windows separators in nested asset paths for Android.
Invoke-TrackLabTool "$javaBin\jar.exe" @('uf',"$run\unsigned.apk",'-C',$dex,'.','-C',$PSScriptRoot,'assets')
Invoke-TrackLabTool "$tools\zipalign.exe" @('-f','4',"$run\unsigned.apk","$run\aligned.apk")
Invoke-TrackLabTool "$tools\zipalign.exe" @('-c','4',"$run\aligned.apk")

# Persistent local development signature. Never distribute this key.
$key=Join-Path $work 'mobile-debug.jks'
if (!(Test-Path -LiteralPath $key)) {
    Invoke-TrackLabTool "$javaBin\keytool.exe" @('-genkeypair','-keystore',"$run\mobile-debug.jks",'-alias','tracklab',
        '-storepass','android','-keypass','android','-keyalg','RSA','-keysize','2048','-validity','3650','-dname','CN=TrackLab Mobile Test')
    try { [IO.File]::Move("$run\mobile-debug.jks",$key) }
    catch [System.IO.IOException] { if (!(Test-Path -LiteralPath $key)) {throw} }
}
Invoke-TrackLabTool $java @('-jar',"$tools\lib\apksigner.jar",'sign','--ks',$key,'--ks-key-alias','tracklab',
    '--ks-pass','pass:android','--v4-signing-enabled','false','--out',"$run\signed.apk","$run\aligned.apk")
Invoke-TrackLabTool $java @('-jar',"$tools\lib\apksigner.jar",'verify','--verbose',"$run\signed.apk")
$dest=Join-Path $PSScriptRoot 'TrackLab-Mobile.apk'
Copy-Item -LiteralPath "$run\signed.apk" -Destination $dest -Force
Write-Host "Mobile APK: $dest"
