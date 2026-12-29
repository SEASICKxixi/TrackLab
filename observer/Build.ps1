param(
    [string] $Sdk = $env:ANDROID_HOME,
    [string] $BuildTools = "35.0.0",
    [int] $Platform = 36
)
$ErrorActionPreference = 'Stop'
if (!$Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (!$Sdk) { $Sdk = Join-Path $env:USERPROFILE 'AppData\Local\Android\Sdk' }
if (!(Test-Path -LiteralPath $Sdk) -and (Test-Path -LiteralPath 'E:\Android\SDK')) { $Sdk = 'E:\Android\SDK' }
$android = Join-Path $Sdk "platforms\android-$Platform\android.jar"
$tools = Join-Path $Sdk "build-tools\$BuildTools"
if (!(Test-Path -LiteralPath $android) -or !(Test-Path -LiteralPath "$tools\aapt2.exe")) { throw "Missing Android platform $Platform or Build Tools $BuildTools in $Sdk" }
$javaBin = Split-Path (Get-Command javac.exe -ErrorAction Stop).Source
$build = Join-Path $PSScriptRoot 'build'
$run = Join-Path $build ([guid]::NewGuid().ToString('N'))
$apk = Join-Path $PSScriptRoot 'TrackLabObserver.apk'
$key = Join-Path $build 'test-key.jks'
New-Item -ItemType Directory -Force -Path "$run\classes","$run\dex","$run\tests" | Out-Null
function Invoke-CheckedTool {
    param([string]$Exe, [string[]]$Options)
    & $Exe @Options
    if ($LASTEXITCODE -ne 0) { throw "$Exe failed (exit $LASTEXITCODE)" }
}
Invoke-CheckedTool "$javaBin\javac.exe" @('-encoding','UTF-8','--release','8','-d',"$run\tests","$PSScriptRoot\PreviewStats.java","$PSScriptRoot\PreviewStatsTest.java")
Invoke-CheckedTool "$javaBin\java.exe" @('-cp',"$run\tests",'dev.tracklab.observer.PreviewStatsTest')
# Locally signed test APK, never publish the key or use it to sign production apps.
if (!(Test-Path -LiteralPath $key)) {
    Invoke-CheckedTool "$javaBin\keytool.exe" @('-genkeypair','-keystore',$key,'-alias','tracklab','-keyalg','RSA','-keysize','2048','-storepass','android','-keypass','android','-validity','3650','-dname','CN=TrackLab Observer Test')
}
Invoke-CheckedTool "$tools\aapt2.exe" @('link','-o',"$run\app.apk",'-I',$android,'--manifest',"$PSScriptRoot\AndroidManifest.xml")
Invoke-CheckedTool "$javaBin\javac.exe" @('-encoding','UTF-8','--release','8','-classpath',$android,'-d',"$run\classes","$PSScriptRoot\MainActivity.java","$PSScriptRoot\PreviewStats.java")
Invoke-CheckedTool "$javaBin\jar.exe" @('cf',"$run\classes.jar",'-C',"$run\classes",'.')
Invoke-CheckedTool "$javaBin\java.exe" @('-cp',"$tools\lib\d8.jar",'com.android.tools.r8.D8','--min-api','30','--lib',$android,'--output',"$run\dex","$run\classes.jar")
Invoke-CheckedTool "$javaBin\jar.exe" @('uf',"$run\app.apk",'-C',"$run\dex",'classes.dex')
Invoke-CheckedTool "$tools\zipalign.exe" @('-f','4',"$run\app.apk","$run\aligned.apk")
Invoke-CheckedTool "$javaBin\java.exe" @('-jar',"$tools\lib\apksigner.jar",'sign','--ks',$key,'--ks-key-alias','tracklab','--ks-pass','pass:android','--v4-signing-enabled','false','--out',$apk,"$run\aligned.apk")
Invoke-CheckedTool "$javaBin\java.exe" @('-jar',"$tools\lib\apksigner.jar",'verify','--verbose',$apk)
Write-Output "Observer APK: $apk"
