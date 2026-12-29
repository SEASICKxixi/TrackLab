param([string]$Sdk=$env:ANDROID_HOME,[switch]$Example,[switch]$App)
$ErrorActionPreference='Stop'
if ($App -and $Example) { throw 'Choose either -App or -Example.' }
if (!$Sdk) { $Sdk=$env:ANDROID_SDK_ROOT }
if (!$Sdk) { $Sdk=Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (!(Test-Path -LiteralPath "$Sdk\platform-tools\adb.exe") -and (Test-Path -LiteralPath 'E:\Android\SDK\platform-tools\adb.exe')) { $Sdk='E:\Android\SDK' }
$adb=Join-Path $Sdk 'platform-tools\adb.exe'
$desktop=Join-Path $PSScriptRoot 'TrackLab.exe'
if (!(Test-Path -LiteralPath $desktop)) { $desktop=Join-Path $PSScriptRoot 'dist\TrackLab\TrackLab.exe' }
if (!(Test-Path -LiteralPath $desktop)) { throw 'TrackLab.exe not found. Please extract the release or build it first.' }
if (!(Test-Path -LiteralPath $adb)) { throw 'Pass the Android SDK path using -Sdk.' }
$devices=& $adb devices
if ($LASTEXITCODE -ne 0) { throw 'Cannot list emulators.' }
if (!($devices -match '^emulator-5580\s')) {
    # An existing emulator may already own the ports before ADB lists it.
    $ports=[Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port
    if ($ports -notcontains 5580 -and $ports -notcontains 5581) {
        & "$PSScriptRoot\tools\android\Start-ObserverEmulator.ps1" -Sdk $Sdk -ShowWindow
    }
}
if ($App) {
    & "$PSScriptRoot\tools\android\Wait-TrackLabDevice.ps1" -Adb $adb
    $component=& $adb -s emulator-5580 shell cmd package resolve-activity --brief net.crigh.xbgysport | Select-Object -Last 1
    if ($LASTEXITCODE -ne 0 -or !$component -or $component.Trim() -notmatch '^net\.crigh\.xbgysport/[\w.$]+$') {
        throw 'Cannot find net.crigh.xbgysport. Install its APK in the TrackLab_API30 emulator, then retry -App.'
    }
    & $adb -s emulator-5580 shell am start -n $component.Trim()
    if ($LASTEXITCODE -ne 0) { throw 'Could not open net.crigh.xbgysport in the emulator.' }
    & "$PSScriptRoot\tools\android\Wait-TrackLabDevice.ps1" -Adb $adb -TimeoutSeconds 45 -ForegroundPackage net.crigh.xbgysport
} else {
    & "$PSScriptRoot\tools\android\Install-Observer.ps1" -Sdk $Sdk -Device 'emulator-5580' -Example:$Example
}
if (Get-Process -Name TrackLab -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $desktop }) {
    Write-Host 'TrackLab is already open. Switch to its window and select emulator-5580.'
    return
}
$previous=$env:ANDROID_HOME
try {
    $env:ANDROID_HOME=$Sdk
    Start-Process -FilePath $desktop -WorkingDirectory (Split-Path $desktop) -WindowStyle Normal
} finally { $env:ANDROID_HOME=$previous }
