param([string]$Sdk, [string]$Device, [string]$OutDir)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\Phone.ps1"
$script:TrackLabAdb = Find-TrackLabAdb $Sdk
$phone = Select-TrackLabPhone $Device

function Read-TrackLabSummary([string]$Package, [string]$Label, [string[]]$Fields) {
    try {
        $raw = Invoke-TrackLabBridge -Arguments @('-s',$phone.Serial,'shell','run-as',$Package,'cat','files/report.json')
        $data = ConvertFrom-Json -InputObject $raw
        if ($data -isnot [pscustomobject] -or $data.version -ne 1) { throw '摘要格式不受支持。' }
        return $data | Select-Object -Property $Fields
    } catch {
        throw "无法读取$Label。请检查两个测试应用均已安装并已生成摘要。若设备限制 run-as，可在应用内手动导出。$($_.Exception.Message)"
    }
}

# Read only the aggregate fields; never copy raw locations, routes, or USB identifiers.
$c = Read-TrackLabSummary 'dev.tracklab.mobile' '控制端摘要' @(
    'version','state','sessionId','startedAtMillis','endedAtMillis','exampleMode',
    'targetMetres','targetSeconds','targetSecondsPerKm','playedMetres','activeSeconds',
    'playedSecondsPerKm','acknowledgedFixes','previewFixes','maxSendGapSeconds','pauseCount','warning','message'
)
$o = Read-TrackLabSummary 'dev.tracklab.observer' '观察端摘要' @(
    'version','active','pointCount','exampleMode','ignoredBeforeStart','repeatedPoints',
    'distanceMeters','elapsedSeconds','paceSecondsPerKm','maxGapSeconds','allInsideExample',
    'lastSpeedMps','mobileMode','mockPointCount','allMock','error','interrupted',
    'firstFixAtMillis','lastFixAtMillis','sessionId','mixedSessions',
    'previewSessionId','previewPointCount','previewMaxDriftMeters','previewMixedSessions','previewLastFixAtMillis'
)
$check = Compare-TrackLabSession $c $o
$diagnostics = @()
if ($c.maxSendGapSeconds -gt 2.5) { $diagnostics += ('控制端发送最长间隔 {0:N2} 秒。建议在小窗或分屏下保持应用可见。' -f $c.maxSendGapSeconds) }
if ($o.maxGapSeconds -gt 2.5) { $diagnostics += ('观察端接收最长间隔 {0:N2} 秒，轨迹可能缺段。请亮屏重测。' -f $o.maxGapSeconds) }
$now = [DateTimeOffset]::UtcNow
$report = [ordered]@{
    version=1
    exportedAtUtc=$now.ToString('o')
    phone=[ordered]@{model=$phone.Model; androidVersion=$phone.Release; androidApi=$phone.Api}
    controller=$c
    observer=$o
    comparison=$check
    diagnostics=$diagnostics
}
if (!$OutDir) { $OutDir = Join-Path (Split-Path $PSScriptRoot) 'reports' }
$dir = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutDir)
[void][IO.Directory]::CreateDirectory($dir)
$path = Join-Path $dir ('TrackLab-' + $now.ToString('yyyyMMdd-HHmmss-fff') + 'Z.json')
[IO.File]::WriteAllText($path, ($report | ConvertTo-Json -Depth 6), [Text.UTF8Encoding]::new($false))

$status = @{pass='标准示例通过'; fail='标准示例未通过'; manual='请人工核对'; unpaired='无法配对'; preview='静止预览已配对'}
Write-Host ("控制端目标  {0:N1} 米，{1:N1} 秒，{2:N1} 秒/公里" -f $c.targetMetres,$c.targetSeconds,$c.targetSecondsPerKm)
Write-Host ("控制端回放  {0:N1} 米，{1:N1} 秒，{2:N1} 秒/公里" -f $c.playedMetres,$c.activeSeconds,$c.playedSecondsPerKm)
Write-Host ("观察端实测  {0:N1} 米，{1:N1} 秒，{2:N1} 秒/公里" -f $o.distanceMeters,$o.elapsedSeconds,$o.paceSecondsPerKm)
Write-Host ("模拟位置点  {0}/{1}" -f $o.mockPointCount,$o.pointCount)
if ($null -ne $c.previewFixes) { Write-Host ("预览点      {0} 个，不计入运动" -f $c.previewFixes) }
if (Test-TrackLabPreviewMatch $c $o) {
    Write-Host ("预览接收    {0} 个，相对首点的最大漂移 {1:N2} 米" -f $o.previewPointCount,$o.previewMaxDriftMeters)
}
if ($o.exampleMode) { Write-Host ("全部在示例范围内  {0}" -f $o.allInsideExample) }
else { Write-Host "自定义路线由控制端检查区域，观察器只测量收到的点。" }
Write-Host ("对照结果    {0}" -f $status[$check.status])
foreach ($reason in $check.reasons) { Write-Host "  · $reason" }
foreach ($hint in $diagnostics) { Write-Host "  · $hint" }
Write-Host "已保存 $path"
