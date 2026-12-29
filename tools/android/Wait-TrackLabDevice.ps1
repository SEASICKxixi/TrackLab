param(
    [Parameter(Mandatory=$true)][string]$Adb,
    [ValidatePattern('^emulator-\d{4,5}$')][string]$Device='emulator-5580',
    [ValidateRange(1,600)][int]$TimeoutSeconds=180,
    [ValidateSet('dev.tracklab.observer','net.crigh.xbgysport')][string]$ForegroundPackage,
    [switch]$Example
)
$ErrorActionPreference='Stop'

# Windows PowerShell 5.1 can turn redirected native stderr into a terminating
# NativeCommandError. Keep transient boot errors local to these read-only probes.
function Get-TrackLabProbe([string]$Command) {
    $p = New-Object System.Diagnostics.Process
    $p.StartInfo.FileName=$Adb
    $p.StartInfo.Arguments=$Command
    $p.StartInfo.UseShellExecute=$false
    $p.StartInfo.CreateNoWindow=$true
    $p.StartInfo.RedirectStandardOutput=$true
    $p.StartInfo.RedirectStandardError=$true
    try {
        [void]$p.Start()
        $output=$p.StandardOutput.ReadToEndAsync()
        $errors=$p.StandardError.ReadToEndAsync()
        if (!$p.WaitForExit(6000)) {
            if (!$p.HasExited) { $p.Kill() }
            return ''
        }
        if ($p.ExitCode -eq 0) { return $output.Result.Trim() }
        return ''
    } finally { $p.Dispose() }
}

$clock=[Diagnostics.Stopwatch]::StartNew()
if ($ForegroundPackage) {
    # am start -W sometimes reports "timeout" while the launcher is still
    # finishing boot. Verify the actual foreground activity and observer state.
    Write-Host "Waiting for $ForegroundPackage on $Device..."
    $pattern='(?m)^\s*(?:mResumedActivity:|topResumedActivity=).*\s'+[regex]::Escape($ForegroundPackage)+'/'
    do {
        $activities=Get-TrackLabProbe "-s $Device shell dumpsys activity activities"
        if ($activities -match $pattern) {
            if ($ForegroundPackage -eq 'net.crigh.xbgysport') {
                Write-Host "App is open on $Device. No location playback has been started."
                return
            }
            $summary=Get-TrackLabProbe "-s $Device shell run-as dev.tracklab.observer cat files/report.json"
            if ($summary) {
                try { $state=$summary | ConvertFrom-Json } catch { $state=$null }
                if ($state.active -and $state.exampleMode -eq [bool]$Example) {
                    Write-Host "Observer ready on $Device. Select $Device in TrackLab to begin."
                    return
                }
            }
        }
        Start-Sleep -Seconds 1
    } while ($clock.Elapsed.TotalSeconds -lt $TimeoutSeconds)
    throw "Could not verify $ForegroundPackage in the foreground. Check the emulator screen and, for the observer, GPS and precise location permission."
}
$previous=''
$nextUpdate=0
do {
    $devices=Get-TrackLabProbe 'devices'
    if ($devices -notmatch "(?m)^$Device\s+(\S+)") {
        $stage='waiting for ADB registration'
    } elseif ($Matches[1] -ne 'device') {
        $stage="ADB status $($Matches[1])"
    } elseif ((Get-TrackLabProbe "-s $Device shell getprop sys.boot_completed") -ne '1') {
        $stage='waiting for Android to finish booting'
    } elseif ((Get-TrackLabProbe "-s $Device shell pm path android") -notmatch '^package:') {
        $stage='waiting for Android package manager'
    } else {
        $name=((Get-TrackLabProbe "-s $Device emu avd name") -split '[\r\n]')[0].Trim()
        if ($name -ceq 'TrackLab_API30') {
            Write-Host "$Device / TrackLab_API30 ready."
            return
        }
        if ($name -and $name -notmatch '^(OK|KO\b)') {
            throw "Unexpected AVD '$name' on $Device. Only TrackLab_API30 is supported."
        }
        $stage='checking virtual device name'
    }
    $seconds=[int]$clock.Elapsed.TotalSeconds
    if ($stage -ne $previous -or $seconds -ge $nextUpdate) {
        Write-Host "$Device - $stage ($seconds/$TimeoutSeconds s)"
        $previous=$stage
        $nextUpdate=$seconds+10
    }
    Start-Sleep -Seconds 2
} while ($clock.Elapsed.TotalSeconds -lt $TimeoutSeconds)
$log=Join-Path $env:USERPROFILE "AppData\Local\TrackLab\Android-API30\$Device.log"
throw "$Device timed out after $TimeoutSeconds seconds while $stage. Check the emulator window and $log, then retry."
