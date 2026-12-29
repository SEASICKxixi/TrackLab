param(
    [ValidatePattern('^emulator-[0-9]{4,5}$')][string]$Device='emulator-5580',
    [string]$Sdk=$env:ANDROID_HOME,
    [ValidateRange(1,3)][int]$Count=3
)
$ErrorActionPreference='Stop'
if (!$Sdk) { $Sdk=$env:ANDROID_SDK_ROOT }
if (!$Sdk) { $Sdk=Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$adb=Join-Path $Sdk 'platform-tools\adb.exe'
if (!(Test-Path -LiteralPath $adb)) { throw 'Pass -Sdk with your Android SDK path.' }
$env:ANDROID_HOME=$Sdk
$root=Split-Path $PSScriptRoot
$tests=Join-Path $root 'tests\Track.Tests\bin\Release\net10.0\Track.Tests.exe'
if (!(Test-Path -LiteralPath $tests)) { throw 'Build Track.Tests in Release first.' }
function Invoke-ObserverAdb {
    $r=& $adb -s $Device @args
    if($LASTEXITCODE -ne 0){throw 'ADB command failed.'}
    return $r
}
if ((Invoke-ObserverAdb emu avd name | Select-Object -First 1).Trim() -ne 'TrackLab_API30') { throw 'Wrong AVD. Select the isolated TrackLab_API30 test device.' }
$folder=Join-Path $root ('out\measurements\'+(Get-Date -Format 'yyyyMMdd-HHmmss'))
New-Item -ItemType Directory -Path $folder -Force | Out-Null
Write-Output "Saving verification results in $folder"
$failed=0
foreach($i in 1..$Count) {
    # Prime with a distinct synthetic location, so an old final fix cannot start a new trial.
    Invoke-ObserverAdb emu geo fix 0.001 0.001 0 6 0 | Out-Null
    Start-Sleep -Milliseconds 1500
    Invoke-ObserverAdb shell am start -S -W -n dev.tracklab.observer/.MainActivity --ez example true | Out-Null
    for($n=0; $n -lt 18; $n++){
        Start-Sleep -Seconds 1
        $ready = (Invoke-ObserverAdb shell run-as dev.tracklab.observer cat files/report.json) | ConvertFrom-Json
        if($ready.active -and $ready.exampleMode -and $ready.ignoredBeforeStart -gt 0){break}
    }
    if($n -ge 18 -or $ready.pointCount -ne 0){ throw "Observer isn't listening. Check initial fix and GPS permissions." }
    Write-Output "Run $i started $(Get-Date -Format 'HH:mm:ss')"
    $response=& $tests --test-device $Device
    if($LASTEXITCODE -ne 0){throw 'Device replay failed.'}
    $control = $response | ConvertFrom-Json
    Start-Sleep -Milliseconds 2000
    $obs=(Invoke-ObserverAdb shell run-as dev.tracklab.observer cat files/report.json) | ConvertFrom-Json
    $passed=($obs.pointCount -ge 2 -and $obs.allInsideExample -and [Math]::Abs(400-$obs.distanceMeters) -le 8 -and [Math]::Abs(144-$obs.elapsedSeconds) -le 2 -and [Math]::Abs(360-$obs.paceSecondsPerKm) -le 15)
    $out=[ordered]@{run=$i;emulator='TrackLab_API30';verified=$passed;controller=$control;observer=$obs}
    $out | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $folder "run-$i.json") -Encoding utf8
    Write-Output ($out|ConvertTo-Json -Depth 8 -Compress)
    if(!$passed){$failed++}
}
if($failed -gt 0){throw "$failed runs out of tolerance."}
