param([string]$Sdk, [string]$Device)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\Phone.ps1"
$script:TrackLabAdb = Find-TrackLabAdb $Sdk
$phone = Select-TrackLabPhone $Device
$shell = @('-s',$phone.Serial,'shell')

function Read-TrackLabPreviewSample([switch]$Observer) {
    $package = if ($Observer) { 'dev.tracklab.observer' } else { 'dev.tracklab.mobile' }
    $raw = Invoke-TrackLabBridge -Arguments ($shell + @('run-as',$package,'cat','files/report.json')) -Optional
    if (!$raw) { return }
    try { $sample = ConvertFrom-Json -InputObject $raw -ErrorAction Stop } catch { return }
    if ($sample.version -eq 1 -and ($Observer -or $sample.state -in 'ready','preview','running','paused','stopped','completed','interrupted','failed','error')) {
        return $sample
    }
}

$location = Invoke-TrackLabBridge -Arguments ($shell + @('cmd','location','is-location-enabled')) -Optional
$locationText = switch ([string]$location) {
    'true' { '已开启' }
    'false' { '已关闭' }
    default { '无法确认，请检查手机定位设置' }
}
$ops = Invoke-TrackLabBridge -Arguments ($shell + @('appops','get','dev.tracklab.mobile','android:mock_location')) -Optional
Write-Host "系统定位  $locationText"
$mockStatus = Get-TrackLabMockPermission $ops
Write-Host "TrackLab 模拟位置权限  $mockStatus"
if ($mockStatus -ne '已允许') {
    Write-Host 'USB 调试和精确位置权限均不能代替模拟权限。请检查「开发者选项 → 选择模拟位置信息应用 → TrackLab Mobile」。'
}
Write-Host '仅检查 TrackLab 控制端和观察器，不能据此判断第三方应用是否采用了定位。'
$first = Read-TrackLabPreviewSample
if (!$first) {
    Write-Host '未读到有效摘要。请检查 USB 连接、控制端是否已安装并生成报告，以及手机是否允许 run-as。'
    return
}
Write-Host "最近保存的摘要状态  $($first.state)（可能来自上次测试）"
if ($first.state -cne 'preview') {
    Write-Host '未发现可复核的静止预览。需要检查时，请在预览期间重新运行。'
    return
}
Write-Host '6 秒后复查同一会话的预览点计数，请保持控制端可见。'
$rxFirst = Read-TrackLabPreviewSample -Observer
Start-Sleep -Seconds 6
$rxSecond = Read-TrackLabPreviewSample -Observer
$second = Read-TrackLabPreviewSample
if (!$second) {
    Write-Host '复查时无法读取摘要，请检查 USB 连接。'
} elseif (Test-TrackLabStaticPreview $first $second) {
    Write-Host "已确认采样期间控制端发送静止预览点  $($first.previewFixes) → $($second.previewFixes)，运动点、距离和运动时长均为 0。"
    if (Test-TrackLabLiveReception $second $rxFirst $rxSecond) {
        Write-Host ("同一会话观察器接收  {0} → {1}，相对首点的最大漂移 {2:N2} 米。" -f $rxFirst.previewPointCount,$rxSecond.previewPointCount,$rxSecond.previewMaxDriftMeters)
        Write-Host '请在观察器查看当前模拟坐标，核对目标起点。漂移小也可能整体偏离目标。'
    } else {
        Write-Host '未确认观察器同步接收。请用 1.2.1 或更高版本开始观察，等收到首个预览点再自检。'
    }
} else {
    Write-Host "未确认持续发送静止点。最新摘要状态为 $($second.state)，请检查预览是否结束、切换会话或被系统挂起。"
}
