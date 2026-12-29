param(
    [string]$Sdk=$env:ANDROID_HOME,
    [ValidatePattern('^emulator-\d{4,5}$')][string]$Device='emulator-5580',
    [string]$Apk=(Join-Path $PSScriptRoot '..\..\observer\TrackLabObserver.apk'),
    [switch]$Example
)
$ErrorActionPreference='Stop'
if (!$Sdk) { $Sdk=$env:ANDROID_SDK_ROOT }
if (!$Sdk) { $Sdk=Join-Path $env:USERPROFILE 'AppData\Local\Android\Sdk' }
if (!(Test-Path -LiteralPath $Sdk) -and (Test-Path -LiteralPath 'E:\Android\SDK')) { $Sdk='E:\Android\SDK' }
$adb=Join-Path $Sdk 'platform-tools\adb.exe'
if (!(Test-Path -LiteralPath $Apk)) { throw 'Missing TrackLabObserver.apk. Run observer\Build.ps1 or pass -Apk.' }
if (!(Test-Path -LiteralPath $adb)) { throw 'Missing platform-tools. Pass -Sdk pointing to the Android SDK.' }
function Invoke-TrackLabAdb {
    $result = & $adb -s $Device @args
    if ($LASTEXITCODE -ne 0) { throw "ADB command failed on $Device." }
    return $result
}
& "$PSScriptRoot\Wait-TrackLabDevice.ps1" -Adb $adb -Device $Device
Invoke-TrackLabAdb install -r -g $Apk
if ($Example) {
    Invoke-TrackLabAdb shell am start -S -n dev.tracklab.observer/.MainActivity --ez example true
} else {
    Invoke-TrackLabAdb shell am start -S -n dev.tracklab.observer/.MainActivity
}
& "$PSScriptRoot\Wait-TrackLabDevice.ps1" -Adb $adb -Device $Device -TimeoutSeconds 45 -ForegroundPackage dev.tracklab.observer -Example:$Example
