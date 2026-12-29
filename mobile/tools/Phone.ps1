# Shared by the Windows USB entry points. Do not change the global ADB server.
function Find-TrackLabAdb([string]$SdkRoot) {
    if ($SdkRoot) {
        $exe = Join-Path $SdkRoot 'platform-tools\adb.exe'
        if (!(Test-Path -LiteralPath $exe -PathType Leaf)) { throw "找不到 $exe，请检查 -Sdk 路径。" }
        return (Resolve-Path -LiteralPath $exe).Path
    }
    foreach ($root in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, "$env:LOCALAPPDATA\Android\Sdk", 'E:\Android\SDK')) {
        if ($root -and (Test-Path -LiteralPath "$root\platform-tools\adb.exe" -PathType Leaf)) {
            return (Resolve-Path -LiteralPath "$root\platform-tools\adb.exe").Path
        }
    }
    $cmd = Get-Command adb.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($cmd) { return $cmd.Source }
    throw '找不到 adb.exe，请安装 Android SDK Platform Tools 并用 -Sdk 指定 SDK 目录。'
}

# Capture both streams without PowerShell 5.1's NativeCommandError translation.
function Invoke-TrackLabBridge {
    param([string[]]$Arguments, [int]$TimeoutSeconds=20, [switch]$Optional)
    $p = New-Object System.Diagnostics.Process
    $info = $p.StartInfo
    $info.FileName = $script:TrackLabAdb
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $info.StandardOutputEncoding = [Text.Encoding]::UTF8
    $info.StandardErrorEncoding = [Text.Encoding]::UTF8
    foreach ($var in 'ADB_SERVER_SOCKET','ANDROID_ADB_SERVER_ADDRESS','ANDROID_ADB_SERVER_PORT','ANDROID_SERIAL') {
        $info.EnvironmentVariables.Remove($var)
    }
    $quoted = foreach ($arg in $Arguments) {
        if ($arg -match '["\x00\r\n]') { throw '无效的 ADB 参数。' }
        '"' + $arg + '"'
    }
    $info.Arguments = $quoted -join ' '
    try {
        [void]$p.Start()
        $outTask = $p.StandardOutput.ReadToEndAsync()
        $errTask = $p.StandardError.ReadToEndAsync()
        if (!$p.WaitForExit(1000*$TimeoutSeconds)) {
            if (!$p.HasExited) { $p.Kill() }
            throw 'ADB 超时。请检查手机屏幕上是否需要确认以及 USB 连接是否正常。'
        }
        $stdout = $outTask.Result.Trim()
        $stderr = $errTask.Result.Trim()
        if ($p.ExitCode -ne 0) {
            if ($Optional) { return }
            $why = if ($stderr) { $stderr } else { $stdout }
            throw "ADB 操作失败。$why"
        }
        return $stdout
    } finally { $p.Dispose() }
}

function Select-TrackLabPhone([string]$Serial) {
    $list = Invoke-TrackLabBridge -Arguments @('devices','-l')
    $candidates = @($list -split '[\r\n]+' | Where-Object { $_ -cmatch '^[\w.-]+\s+(device|unauthorized|offline)(?:\s|$)' -and
        $_ -notmatch '^(emulator-|adb-.+_adb-tls-connect)' })
    if ($Serial) {
        $candidates = @($candidates | Where-Object { ($_ -split '\s+')[0] -ceq $Serial })
        if (!$candidates.Count) { throw '没有已授权的指定 USB 真机。请检查 -Device 序列号和 USB 连接。' }
    }
    $rows = @($candidates | Where-Object { $_ -cmatch '^\S+\s+device(?:\s|$)' })
    if (!$rows.Count) {
        $hints = @(
            if ($candidates -match '^\S+\s+unauthorized\b') { '未授权。请解锁手机并允许这台电脑进行 USB 调试。' }
            if ($candidates -match '^\S+\s+offline\b') { '设备离线。请重新插拔数据线，并检查 USB 调试是否开启。' }
        )
        if (!$hints.Count) { throw '没有已授权的 USB 真机。ADB 未检测到 USB 真机，请检查数据线、USB 端口、文件传输模式、USB 调试和驱动。' }
        throw ('没有已授权的 USB 真机。' + ($hints -join ' '))
    }

    # Windows Platform Tools may omit the usb: marker. In this case use ADB's
    # USB-only selector, or exact attached USB serials if several phones are connected.
    $single = Invoke-TrackLabBridge -Arguments @('-d','get-serialno') -Optional
    $usbIds = @()
    if (!$single -and ($rows | Where-Object { $_ -notmatch '\susb:\S+' })) {
        try {
            $usbIds = @(Get-CimInstance -ClassName Win32_PnPEntity -Filter "Present=TRUE AND PNPDeviceID LIKE 'USB%'" |
                Where-Object { $_.PNPDeviceID -like 'USB\VID_*' } |
                ForEach-Object { ($_.PNPDeviceID -split '\\')[-1] })
        } catch { $usbIds = @() }
    }
    $phones = @(foreach ($row in $rows) {
        $id = ($row -split '\s+')[0]
        if (($row -match '\susb:\S+') -or ($id -ceq $single) -or ($usbIds -contains $id)) { $id }
    })
    if ($phones.Count -gt 1) { throw '检测到多台 USB 手机。请用 adb devices -l 查看序列号，并用 -Device 指定其中一台。' }
    if (!$phones.Count) { throw '无法确认 USB 真机连接。请断开其他设备并使用数据线连接一台已授权的手机。' }
    $id = $phones[0]
    $props = @{}
    foreach ($key in 'ro.kernel.qemu','ro.boot.qemu','ro.hardware','ro.product.model','ro.build.version.sdk','ro.build.version.release') {
        $props[$key] = Invoke-TrackLabBridge -Arguments @('-s',$id,'shell','getprop',$key)
    }
    if ($props['ro.kernel.qemu'] -eq '1' -or $props['ro.boot.qemu'] -eq '1' -or $props['ro.hardware'] -in 'ranchu','goldfish') {
        throw '请选择 USB 真机。此工具不操作模拟器。'
    }
    if ([int]$props['ro.build.version.sdk'] -lt 30) { throw '测试手机需要 Android 11 或更高版本。' }
    Write-Host ("已连接 {0}，Android {1}，API {2}" -f $props['ro.product.model'],$props['ro.build.version.release'],$props['ro.build.version.sdk'])
    return [pscustomobject]@{
        Serial=$id
        Model=$props['ro.product.model']
        Api=[int]$props['ro.build.version.sdk']
        Release=$props['ro.build.version.release']
    }
}

function Get-TrackLabMockPermission([string]$AppOps) {
    if ($AppOps -match '(?im)^\s*(?:Uid mode:\s*)?(?:android:)?mock_location:\s*(\w+)') {
        switch ($Matches[1]) {
            'allow' { return '已允许' }
            { $_ -in 'ignore','deny','errored','default','foreground' } { return '未获得完整授权，请检查开发者选项' }
        }
    }
    return '无法确认，请检查开发者选项中的模拟位置信息应用'
}

function Test-TrackLabStaticPreview($First, $Second) {
    if ([string]::IsNullOrWhiteSpace($First.sessionId) -or $First.sessionId -cne $Second.sessionId) { return $false }
    foreach ($sample in @($First,$Second)) {
        if ($sample.state -cne 'preview' -or $sample.endedAtMillis -ne 0 -or
            $sample.acknowledgedFixes -ne 0 -or $sample.playedMetres -ne 0 -or $sample.activeSeconds -ne 0 -or
            ($sample.previewFixes -isnot [int] -and $sample.previewFixes -isnot [long]) -or
            $sample.previewFixes -lt 1) { return $false }
    }
    return $Second.previewFixes -gt $First.previewFixes
}

function Test-TrackLabPreviewMatch($Controller, $Observer) {
    # The motion session starts later, so its timestamps and ID cannot pair a preview.
    if ([string]::IsNullOrWhiteSpace($Controller.sessionId) -or
        $Controller.sessionId -cne $Observer.previewSessionId -or
        $Controller.previewFixes -lt 1 -or $Observer.mobileMode -isnot [bool] -or !$Observer.mobileMode -or
        $Observer.previewMixedSessions -isnot [bool] -or $Observer.previewMixedSessions -or
        $Observer.error -or $Observer.interrupted) { return $false }
    foreach ($n in @($Observer.previewPointCount, $Observer.previewLastFixAtMillis)) {
        if (($n -isnot [int] -and $n -isnot [long]) -or $n -lt 1) { return $false }
    }
    $drift = $Observer.previewMaxDriftMeters
    return (($drift -is [double] -or $drift -is [int] -or $drift -is [long]) -and
        $drift -ge 0 -and ![double]::IsInfinity($drift) -and ![double]::IsNaN($drift))
}

function Test-TrackLabLiveReception($Controller, $First, $Second) {
    foreach ($sample in @($First, $Second)) {
        if (!(Test-TrackLabPreviewMatch $Controller $sample) -or $sample.active -isnot [bool] -or
            !$sample.active -or $sample.pointCount -ne 0 -or $sample.distanceMeters -ne 0 -or
            $sample.elapsedSeconds -ne 0) { return $false }
    }
    return ($Second.previewPointCount -gt $First.previewPointCount -and
        $Second.previewLastFixAtMillis -gt $First.previewLastFixAtMillis -and
        $Second.previewMaxDriftMeters -ge $First.previewMaxDriftMeters)
}

function Compare-TrackLabSession($Controller, $Observer) {
    $c = $Controller
    $o = $Observer
    if ($c.previewFixes -gt 0 -and $c.acknowledgedFixes -eq 0 -and
        $c.playedMetres -eq 0 -and $c.activeSeconds -eq 0) {
        $matched = (Test-TrackLabPreviewMatch $c $o) -and $o.pointCount -eq 0 -and
            $o.distanceMeters -eq 0 -and $o.elapsedSeconds -eq 0
        $note = if ($matched) {
            '只核对了同一会话的静止预览，未测试运动轨迹或第三方应用。'
        } else {
            '没有同一会话的独立预览数据。请在观察器 1.2.1 或更高版本开始观察后再预览。'
        }
        return [pscustomobject]@{
            status=$(if ($matched) { 'preview' } else { 'unpaired' })
            paired=$matched; verified=$false; reasons=@($note); delta=$null; tolerance=$null
        }
    }
    $pairErrors = @(
        if ([string]::IsNullOrWhiteSpace($c.sessionId) -or [string]::IsNullOrWhiteSpace($o.sessionId)) {
            '缺少会话编号。部分手机可能会移除定位附加信息，无法确认两份摘要来自同一次回放。'
        } elseif ($c.sessionId -cne $o.sessionId) { '两份摘要的会话编号不同，请重新观察同一次回放。' }
        if ($o.mixedSessions -isnot [bool] -or $o.mixedSessions) { '观察结果包含多个会话或缺少会话一致性标记。' }
        if ($o.mobileMode -isnot [bool] -or !$o.mobileMode) { '请在观察端选择真机模式。' }
        if ($c.startedAtMillis -le 0 -or $c.endedAtMillis -le $c.startedAtMillis -or
            $o.firstFixAtMillis -le 0 -or $o.lastFixAtMillis -le $o.firstFixAtMillis -or
            [Math]::Abs([long]$o.firstFixAtMillis - [long]$c.startedAtMillis) -gt 2000 -or
            [Math]::Abs([long]$o.lastFixAtMillis - [long]$c.endedAtMillis) -gt 2000) {
            '首末定位时间与回放起止时间相差超过 2 秒，或时间记录不完整。'
        }
    )
    $isExample = ($c.exampleMode -is [bool] -and $c.exampleMode -and $o.exampleMode -is [bool] -and $o.exampleMode -and
        [Math]::Abs([double]$c.targetMetres - 400) -lt 0.01 -and
        [Math]::Abs([double]$c.targetSeconds - 144) -lt 0.01 -and
        [Math]::Abs([double]$c.targetSecondsPerKm - 360) -lt 0.1)
    $limits = [ordered]@{metres=8; seconds=2; secondsPerKm=15}
    $delta = [ordered]@{
        metres=$(if ($null -ne $o.distanceMeters) { $o.distanceMeters - $c.targetMetres })
        seconds=$(if ($null -ne $o.elapsedSeconds) { $o.elapsedSeconds - $c.targetSeconds })
        secondsPerKm=$(if ($null -ne $o.paceSecondsPerKm) { $o.paceSecondsPerKm - $c.targetSecondsPerKm })
    }
    $reasons = @(
        $pairErrors
        if (!$isExample) { '仅对双方选择标准 400 米示例的测试自动判定，自定义路线请人工核对。' }
        if ($c.state -cne 'completed' -or $c.pauseCount -ne 0 -or $c.acknowledgedFixes -lt 2) {
            '控制端未连续完成回放、曾暂停或有效定位不足。'
        }
        if ($o.active -isnot [bool] -or $o.active -or $o.interrupted -or $o.error) { '观察未结束、意外中断或报告了错误。' }
        if ($o.allMock -isnot [bool] -or !$o.allMock -or $o.pointCount -lt 2 -or $o.mockPointCount -ne $o.pointCount) {
            '无法确认至少两个观测点且全部标记为模拟位置。'
        }
        if ($isExample) {
            if ([Math]::Abs([double]$c.playedMetres - $c.targetMetres) -gt $limits.metres -or
                [Math]::Abs([double]$c.activeSeconds - $c.targetSeconds) -gt $limits.seconds -or
                [Math]::Abs([double]$c.playedSecondsPerKm - $c.targetSecondsPerKm) -gt $limits.secondsPerKm) {
                '控制端回放数据不完整或与目标偏差过大。'
            }
            if ($o.allInsideExample -isnot [bool] -or !$o.allInsideExample) { '无法确认全部观测点位于示例范围内。' }
            if ($null -eq $delta.metres -or [Math]::Abs($delta.metres) -gt $limits.metres) { '距离缺失或误差超过 8 米。' }
            if ($null -eq $delta.seconds -or [Math]::Abs($delta.seconds) -gt $limits.seconds) { '时长缺失或误差超过 2 秒。' }
            if ($null -eq $delta.secondsPerKm -or [Math]::Abs($delta.secondsPerKm) -gt $limits.secondsPerKm) { '配速缺失或误差超过 15 秒/公里。' }
        }
    )
    # Check continuity independently of the three tolerances. A gap on a straight
    # can leave the total distance and average pace looking completely normal.
    $needsReview = $c.maxSendGapSeconds -gt 2.5 -or $o.maxGapSeconds -gt 2.5 -or
        ![string]::IsNullOrWhiteSpace($c.warning)
    $status = if ($pairErrors.Count) { 'unpaired' } elseif (!$isExample) { 'manual' } elseif ($reasons.Count) { 'fail' } elseif ($needsReview) { 'manual' } else { 'pass' }
    if ($needsReview) { $reasons += '出现发送、接收间断或原始配速警告，请核对轨迹后再判定。' }
    [pscustomobject]@{
        status=$status
        paired=($pairErrors.Count -eq 0)
        verified=($status -eq 'pass')
        reasons=$reasons
        delta=$delta
        tolerance=$limits
    }
}
