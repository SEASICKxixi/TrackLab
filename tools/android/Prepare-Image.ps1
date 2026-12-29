# Optional, for an existing licensed Android SDK. Never changes the installed SDK.
param(
    [string]$Sdk=$env:ANDROID_HOME,
    [string]$Work=(Join-Path $env:USERPROFILE 'AppData\Local\TrackLab\Android-API30')
)
$ErrorActionPreference='Stop'
if (!$Sdk) { $Sdk=$env:ANDROID_SDK_ROOT }
if (!$Sdk) { $Sdk=Join-Path $env:USERPROFILE 'AppData\Local\Android\Sdk' }
if (!(Test-Path -LiteralPath $Sdk) -and (Test-Path -LiteralPath 'E:\Android\SDK')) { $Sdk='E:\Android\SDK' }
$sub='system-images\android-30\google_apis\x86_64'
function Test-TrackLabImage([string]$directory) {
    return ((Test-Path -LiteralPath "$directory\system.img") -and
        (Test-Path -LiteralPath "$directory\vendor.img") -and
        (Test-Path -LiteralPath "$directory\ramdisk.img") -and
        (Test-Path -LiteralPath "$directory\source.properties"))
}
if ((Test-TrackLabImage "$Work\sdk\$sub") -or (Test-TrackLabImage "$Sdk\$sub")) {
    Write-Output 'The API 30 Google APIs x86_64 image is already present.'
    return
}
$license=Join-Path $Sdk 'licenses\android-sdk-license'
if (!(Test-Path -LiteralPath "$Sdk\emulator\emulator.exe") -or
    !(Test-Path -LiteralPath "$Sdk\platform-tools\adb.exe") -or
    !(Test-Path -LiteralPath $license) -or
    !((Get-Content -LiteralPath $license) -contains '24333f8a63b6825ea9c5514f83c2829b004d1fee')) {
    throw 'Use Android Studio SDK Manager to install the emulator, platform-tools and API 30 Google APIs x86_64 image.'
}
New-Item -ItemType Directory -Path $Work -Force | Out-Null
$zip=Join-Path $Work 'x86_64-30_r16.zip'
$url='https://dl.google.com/android/repository/sys-img/google_apis/x86_64-30_r16.zip'
# Google repository sys-img2-3.xml, system-images;android-30;google_apis;x86_64 revision 16.
if (!(Test-Path -LiteralPath $zip) -or (Get-Item -LiteralPath $zip).Length -lt 1438186618) {
    Write-Output 'Downloading the 1.44 GB Google system image. A partial download can be resumed by rerunning this script.'
    & curl.exe --fail --location --silent --show-error --continue-at - --retry 3 --connect-timeout 25 --max-time 1800 --output $zip $url
    if ($LASTEXITCODE -ne 0) { throw "Download failed ($LASTEXITCODE)." }
}
if ((Get-Item -LiteralPath $zip).Length -ne 1438186618 -or
    (Get-FileHash -LiteralPath $zip -Algorithm SHA1).Hash -ne '6ae21030eaadc041078444d3798e4b399f3e787d') {
    throw "Image mismatch. Check the file at $zip before trying again."
}
$dest=Join-Path $Work 'sdk\system-images\android-30\google_apis'
if (Test-Path -LiteralPath "$dest\x86_64") { throw "Existing incomplete image. Inspect $dest\x86_64 first." }
New-Item -ItemType Directory -Path $dest -Force | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem
[IO.Compression.ZipFile]::ExtractToDirectory($zip,$dest)
if (!(Test-TrackLabImage "$dest\x86_64")) { throw 'Incomplete Android image.' }
Write-Output "Verified and prepared Android 11 under $dest"
