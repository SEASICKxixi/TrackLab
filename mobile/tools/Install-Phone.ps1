param([string]$Sdk, [string]$Device, [switch]$Start)
$ErrorActionPreference='Stop'
. "$PSScriptRoot\Phone.ps1"
$script:TrackLabAdb = Find-TrackLabAdb $Sdk
$root = Split-Path $PSScriptRoot
$mobile = Join-Path $root 'TrackLab-Mobile.apk'
$observer = Join-Path $root 'TrackLab-Observer.apk'
if (!(Test-Path -LiteralPath $observer -PathType Leaf) -and (Test-Path -LiteralPath "$root\src\dev\tracklab\mobile")) {
    $observer = Join-Path (Split-Path $root) 'observer\TrackLabObserver.apk'
}
foreach ($apk in $mobile,$observer) {
    if (!(Test-Path -LiteralPath $apk -PathType Leaf)) { throw "缺少 $apk，请完整解压真机版或先构建两个 APK。" }
}
$phone = Select-TrackLabPhone $Device
foreach ($apk in $mobile,$observer) {
    Write-Host ("安装 {0}，请留意手机上的安装确认。" -f (Split-Path $apk -Leaf))
    $result = Invoke-TrackLabBridge -Arguments @('-s',$phone.Serial,'install','--user','current','-r',$apk) -TimeoutSeconds 180
    if ($result -notmatch '(?m)^Success\s*$') { throw "未确认安装成功。$result" }
}
Write-Host '两款测试应用均已安装，请在手机上自行授予所需权限，并选择 TrackLab Mobile 作为模拟位置信息应用。'
if ($Start) {
    $result = Invoke-TrackLabBridge -Arguments @('-s',$phone.Serial,'shell','am','start','-n','dev.tracklab.mobile/.MainActivity')
    if ($result -match '(?m)^Error') { throw $result }
    Write-Host '已请求打开 TrackLab Mobile，尚未开始回放。'
}
