param(
    [string]$Sdk = $env:ANDROID_HOME,
    [ValidateRange(5554,5584)] [int]$Port = 5580,
    [string]$Work = (Join-Path $env:USERPROFILE 'AppData\Local\TrackLab\Android-API30'),
    [switch]$ShowWindow
)
$ErrorActionPreference = 'Stop'
if ($Port % 2) { throw 'Emulator console port must be even.' }
if (!$Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (!$Sdk) { $Sdk = Join-Path $env:USERPROFILE 'AppData\Local\Android\Sdk' }
if (!(Test-Path -LiteralPath $Sdk) -and (Test-Path -LiteralPath 'E:\Android\SDK')) { $Sdk='E:\Android\SDK' }
$Sdk = (Resolve-Path -LiteralPath $Sdk).Path
$exe = Join-Path $Sdk 'emulator\emulator.exe'
if (!(Test-Path -LiteralPath $exe)) { throw "Missing Android Emulator in $Sdk" }
$image = 'system-images\android-30\google_apis\x86_64'
$folder = Join-Path $Work "sdk\$image"
if (!(Test-Path -LiteralPath "$folder\system.img")) { $folder = Join-Path $Sdk $image }
if (!(Test-Path -LiteralPath "$folder\system.img")) {
    throw 'Install the Android 11 (API 30) Google APIs x86_64 image using SDK Manager or tools\android\Prepare-Image.ps1.'
}
$active = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
if ($active.Port -contains $Port -or $active.Port -contains ($Port+1)) { throw "Port pair $Port/$($Port+1) already in use." }
$name = 'TrackLab_API30'
$avd = Join-Path $Work 'avd'
$homeDir = Join-Path $Work 'user'
$dataDir = Join-Path $avd "$name.avd"
New-Item -ItemType Directory -Force -Path $homeDir,$dataDir | Out-Null
$utf8 = New-Object System.Text.UTF8Encoding($false)
if (!(Test-Path -LiteralPath "$avd\$name.ini")) {
    [IO.File]::WriteAllLines("$avd\$name.ini", [string[]]@(
        'avd.ini.encoding=UTF-8', "path=$dataDir", 'target=android-30'
    ), $utf8)
}
if (!(Test-Path -LiteralPath "$dataDir\config.ini")) {
    [IO.File]::WriteAllLines("$dataDir\config.ini", [string[]]@(
        "AvdId=$name", "avd.ini.displayname=$name", 'abi.type=x86_64', 'tag.id=google_apis',
        'tag.display=Google APIs', "image.sysdir.1=$folder\", 'hw.cpu.arch=x86_64',
        'hw.cpu.ncore=2', 'hw.ramSize=2048', 'disk.dataPartition.size=2G',
        'hw.lcd.width=720', 'hw.lcd.height=1440', 'hw.lcd.density=320',
        'hw.gps=yes', 'hw.keyboard=yes', 'hw.gpu.enabled=yes', 'hw.gpu.mode=auto',
        'hw.camera.back=none', 'hw.camera.front=none', 'hw.audioInput=no',
        'hw.audioOutput=no', 'hw.mainKeys=no', 'showDeviceFrame=no'
    ), $utf8)
}
$flags = @('-avd', $name, '-port', $Port, '-no-snapshot', '-no-boot-anim', '-no-audio', '-gpu', 'swiftshader_indirect', '-no-metrics')
if (!$ShowWindow) { $flags += '-no-window' }
$settings = @{
    ANDROID_HOME=$Sdk
    ANDROID_SDK_ROOT=$Sdk
    ANDROID_AVD_HOME=$avd
    ANDROID_EMULATOR_HOME=$homeDir
    ANDROID_USER_HOME=$homeDir
}
$saved = @{}
# Establish a host ADB server before the AVD registers, even when this is the
# first emulator session since login. Never restart an existing ADB server.
& "$Sdk\platform-tools\adb.exe" start-server
if ($LASTEXITCODE -ne 0) { throw "Unable to start Android SDK platform-tools." }
try {
    foreach ($key in $settings.Keys) {
        $saved[$key] = [Environment]::GetEnvironmentVariable($key)
        [Environment]::SetEnvironmentVariable($key, $settings[$key])
    }
    $style = if ($ShowWindow) { 'Normal' } else { 'Hidden' }
    $p = Start-Process -FilePath $exe -ArgumentList $flags -WindowStyle $style -WorkingDirectory $Work -PassThru `
        -RedirectStandardOutput "$Work\emulator-$Port.log" -RedirectStandardError "$Work\emulator-$Port.err"
    Write-Output "Started $name as emulator-$Port (PID $($p.Id)). Boot log at $Work\emulator-$Port.log"
} finally {
    foreach ($key in $saved.Keys) { [Environment]::SetEnvironmentVariable($key, $saved[$key]) }
}
