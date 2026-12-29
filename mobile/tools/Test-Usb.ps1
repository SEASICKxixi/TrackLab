# Offline regression tests. All ADB and USB inventory calls are replaced in this scope.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\Phone.ps1"
function Assert-UsbTest($Value, [string]$Case) {
    if (!$Value) { throw "未通过测试 $Case" }
    $script:caseCount++
}
function Assert-PhoneRejected([string]$Pattern, [string]$Id='') {
    $err = ''
    try { [void](Select-TrackLabPhone $Id) } catch { $err = $_.Exception.Message }
    Assert-UsbTest ($err -match $Pattern) "拒绝连接 $Pattern ($err)"
}
function Invoke-TrackLabBridge {
    param([string[]]$Arguments, [int]$TimeoutSeconds, [switch]$Optional)
    switch -Regex ($Arguments -join ' ') {
        '^devices -l$' { return $script:rowsStub }
        '^-d get-serialno$' { return $script:usbStub }
        '^-s (ONE|TWO) shell getprop (\S+)$' { return $script:propertiesStub[$Matches[2]] }
        default { throw "未预期的 ADB 命令 $Arguments" }
    }
}
function Get-CimInstance { return [pscustomobject]@{PNPDeviceID='USB\VID_FAKE\TWO'} }
$caseCount = 0
$propertiesStub = @{'ro.hardware'='fake'; 'ro.build.version.sdk'='35'; 'ro.build.version.release'='15'; 'ro.product.model'='Mock Phone'}
$rowsStub = @'
List of devices attached
emulator-5580 device product:sdk
adb-x._adb-tls-connect._tcp device
10.0.0.1:5555 device
OFF offline usb:1-1
NO unauthorized usb:1-2
'@
$usbStub = ''
Assert-PhoneRejected '没有已授权'
$mixedRows = $script:rowsStub
$script:rowsStub = 'List of devices attached'
Assert-PhoneRejected '未检测到 USB'
$script:rowsStub = 'ONE unauthorized'
Assert-PhoneRejected '未授权'
$script:rowsStub = 'ONE offline'
Assert-PhoneRejected '设备离线'
Assert-PhoneRejected '序列号' 'TWO'
$script:rowsStub = $mixedRows
$rowsStub += [Environment]::NewLine + 'ONE device product:test'
Assert-PhoneRejected '无法确认'
$usbStub = 'ONE'
Assert-UsbTest ((Select-TrackLabPhone).Serial -eq 'ONE') '已授权 USB 手机'
Assert-PhoneRejected '没有已授权' '10.0.0.1:5555'
$usbStub = ''
$rowsStub = 'ONE device usb:1-1' + [Environment]::NewLine + 'TWO device product:test'
Assert-PhoneRejected '多台'
Assert-UsbTest ((Select-TrackLabPhone 'TWO').Serial -eq 'TWO') 'Windows 多台手机选择'
$propertiesStub['ro.hardware']='ranchu'
Assert-PhoneRejected '模拟器' 'ONE'
$propertiesStub['ro.hardware']='fake'
$propertiesStub['ro.build.version.sdk']='29'
Assert-PhoneRejected 'Android 11' 'ONE'

$controller = [pscustomobject]@{
    state='completed'; exampleMode=$true; pauseCount=0; acknowledgedFixes=145
    maxSendGapSeconds=1.01; warning=''
    sessionId='sample'; startedAtMillis=1700000000000; endedAtMillis=1700000144000
    targetMetres=400; targetSeconds=144; targetSecondsPerKm=360
    playedMetres=400; activeSeconds=144; playedSecondsPerKm=360
}
$observer = [pscustomobject]@{
    sessionId='sample'; firstFixAtMillis=1700000000000; lastFixAtMillis=1700000144000
    mobileMode=$true; mixedSessions=$false; active=$false; interrupted=$false
    exampleMode=$true; allInsideExample=$true; pointCount=145; mockPointCount=145; allMock=$true
    distanceMeters=400; elapsedSeconds=144; paceSecondsPerKm=360; maxGapSeconds=1.02
}
function Assert-Comparison([string]$Case, [string]$Expected) {
    $r = Compare-TrackLabSession $controller $observer
    Assert-UsbTest ($r.status -eq $Expected -and $r.verified -eq ($Expected -eq 'pass')) "$Case ($($r.status))"
}
Assert-Comparison '标准样例' 'pass'
foreach ($change in @(
    @('sessionId',$null,'unpaired'), @('sessionId','prior','unpaired'),
    @('maxGapSeconds',2.5,'pass'), @('maxGapSeconds',2.51,'manual'),
    @('mixedSessions',$true,'unpaired'), @('firstFixAtMillis',1700000003000,'unpaired'),
    @('exampleMode',$false,'manual'), @('allInsideExample',$false,'fail'), @('allMock',$false,'fail'),
    @('mockPointCount',140,'fail'), @('distanceMeters',392,'pass'), @('distanceMeters',408.1,'fail'),
    @('elapsedSeconds',146,'pass'), @('elapsedSeconds',141,'fail'), @('paceSecondsPerKm',345,'pass'),
    @('paceSecondsPerKm',376,'fail'), @('paceSecondsPerKm',$null,'fail'), @('active',$true,'fail'),
    @('interrupted',$true,'fail'), @('allMock','false','fail'), @('allInsideExample',$null,'fail')
)) {
    $field,$value,$expected = $change
    $prior = $observer.$field
    $observer.$field = $value
    Assert-Comparison $field $expected
    $observer.$field = $prior
}
$controller.maxSendGapSeconds=10
Assert-Comparison '控制端丢点' 'manual'
$controller.maxSendGapSeconds=1.01
$controller.warning='原始轨迹含停顿'
Assert-Comparison '文件原速警告' 'manual'
$controller.warning=''
$controller.pauseCount=1
Assert-Comparison '暂停过的回放' 'fail'
$controller.pauseCount=0
$controller.playedMetres=$null
Assert-Comparison '控制端距离缺失' 'fail'
$controller.playedMetres=400
Assert-UsbTest ((Get-TrackLabMockPermission 'MOCK_LOCATION: allow; time=1') -eq '已允许') '模拟权限允许'
Assert-UsbTest ((Get-TrackLabMockPermission 'MOCK_LOCATION: deny; time=+2d13h48m ago') -match '未获得') '真机已拒绝模拟定位'
Assert-UsbTest ((Get-TrackLabMockPermission 'android:mock_location: ignore') -match '未获得') '模拟权限禁用'
Assert-UsbTest ((Get-TrackLabMockPermission 'No operations.') -match '无法确认') '无权限记录'
$initial = [pscustomobject]@{
    sessionId='abc'; state='preview'; previewFixes=5; endedAtMillis=0
    acknowledgedFixes=0; playedMetres=0; activeSeconds=0
}
$next = $initial.PSObject.Copy()
$next.previewFixes = 10L
Assert-UsbTest (Test-TrackLabStaticPreview $initial $next) '同一会话预览计数增加'
foreach ($change in @(
    @('previewFixes',5), @('previewFixes',0), @('previewFixes','10'), @('state','stopped'),
    @('sessionId','different'), @('sessionId',$null), @('endedAtMillis',123),
    @('acknowledgedFixes',1), @('playedMetres',0.1), @('activeSeconds',1), @('activeSeconds',$null)
)) {
    $bad = $next.PSObject.Copy()
    $bad.($change[0]) = $change[1]
    Assert-UsbTest (!(Test-TrackLabStaticPreview $initial $bad)) "拒绝静止预览误判 $($change[0])"
}
$rxFirst = [pscustomobject]@{
    previewSessionId='abc'; previewMixedSessions=$false; previewPointCount=4; previewLastFixAtMillis=10000L
    previewMaxDriftMeters=0.0; mobileMode=$true; active=$true; error=$null; interrupted=$false
    pointCount=0; elapsedSeconds=0; distanceMeters=0
}
$rxNext=$rxFirst.PSObject.Copy()
$rxNext.previewPointCount=9L
$rxNext.previewLastFixAtMillis=16000L
$rxNext.previewMaxDriftMeters=0.25
Assert-UsbTest (Test-TrackLabLiveReception $next $rxFirst $rxNext) '同一会话静止点独立接收'
Assert-UsbTest (!(Test-TrackLabLiveReception $next $null $rxNext)) '没有首份观察摘要'
Assert-UsbTest (!(Test-TrackLabLiveReception $next $rxFirst $observer)) '旧版无预览摘要'
foreach ($change in @(
    @('previewMixedSessions',$true), @('previewMixedSessions',$null), @('previewSessionId','old'),
    @('previewPointCount',4), @('previewPointCount','10'), @('previewLastFixAtMillis',9999L),
    @('previewMaxDriftMeters',-1.0), @('previewMaxDriftMeters',[double]::NaN),
    @('previewMaxDriftMeters',$null), @('active',$false), @('interrupted',$true),
    @('mobileMode',$false), @('pointCount',1), @('distanceMeters',1), @('elapsedSeconds',1),
    @('error','failed')
)) {
    $bad=$rxNext.PSObject.Copy()
    $bad.($change[0])=$change[1]
    Assert-UsbTest (!(Test-TrackLabLiveReception $next $rxFirst $bad)) "预览接收拒绝 $($change[0])"
}
$next.state='stopped'
$rxNext.active=$false
$paired=Compare-TrackLabSession $next $rxNext
Assert-UsbTest ($paired.status -eq 'preview' -and $paired.paired -and !$paired.verified) '预览配对不能作为跑步验证'
$rxNext.previewMixedSessions=$true
Assert-UsbTest ((Compare-TrackLabSession $next $rxNext).status -eq 'unpaired') '混合预览不得配对'
Write-Host "$caseCount 项离线 USB 测试通过。"
