#Requires -Version 7.0
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$dist = Join-Path $root 'dist'

# Explicit paths only. Never enumerate a working directory or a previous
# distribution, which may contain reports, private routes and signing keys.
$shared = @(
    '使用指南.html', 'samples/test-loop.tracklab', 'Check-Phone.cmd',
    'docs/guide.png', 'docs/mobile.png', 'docs/ready.png', 'docs/wait.png',
    'docs/control.png', 'docs/live.png', 'docs/result.png', 'docs/segments.png',
    'docs/measurements.json',
    'docs/campus12.png', 'docs/circle12.png', 'docs/youyi12.png',
    'docs/trace12.png', 'docs/fence12.png', 'docs/prep12.png',
    'assets/maps/NOTICE.txt', 'assets/maps/changan.json', 'assets/maps/youyi.json',
    'tools/Phone.ps1', 'tools/Install-Phone.ps1',
    'tools/Read-PhoneReport.ps1', 'tools/Test-Usb.ps1', 'tools/Check-Phone.ps1',
    'assets/licenses/NOTICE.txt', 'assets/licenses/Apache-2.0.txt',
    'assets/licenses/JTS-EDLv1.txt', 'assets/licenses/JTS-OSGEO.txt',
    'assets/licenses/Kotlin-COPYRIGHT.txt', 'assets/licenses/Kotlin-Boost.txt',
    'assets/licenses/Kotlin-ThreeTenBP.txt'
)
$sourceOnly = @(
    'mobile/AndroidManifest.xml', 'mobile/Build.ps1', 'mobile/Package.ps1',
    'mobile/build.gradle', 'mobile/settings.gradle', 'mobile/tests/CoreTests.kt',
    'mobile/tests/MapGeometryTests.kt', 'mobile/tests/RouteLibraryTests.kt',
    'mobile/tools/Build-CampusData.py',
    'mobile/res/drawable/track_icon.xml',
    'mobile/src/dev/tracklab/mobile/MainActivity.kt',
    'mobile/src/dev/tracklab/mobile/MapActivity.kt',
    'mobile/src/dev/tracklab/mobile/core/MapGeometry.kt',
    'mobile/src/dev/tracklab/mobile/core/RouteLibrary.kt',
    'mobile/src/dev/tracklab/mobile/ui/CampusMap.kt',
    'mobile/src/dev/tracklab/mobile/ui/RouteShelf.kt',
    'mobile/src/dev/tracklab/mobile/PlaybackService.kt',
    'mobile/src/dev/tracklab/mobile/core/Geo.kt',
    'mobile/src/dev/tracklab/mobile/core/Projects.kt',
    'mobile/src/dev/tracklab/mobile/core/Timing.kt',
    'mobile/src/dev/tracklab/mobile/ui/Dashboard.kt',
    'mobile/src/dev/tracklab/mobile/ui/MiniDashboard.kt',
    'mobile/src/dev/tracklab/mobile/ui/TrackDiagram.kt',
    'observer/AndroidManifest.xml', 'observer/MainActivity.java',
    'observer/PreviewStats.java', 'observer/PreviewStatsTest.java',
    'observer/Build.ps1', 'observer/.gitignore'
)
if (!(Test-Path -LiteralPath (Join-Path $root 'mobile/TrackLab-Mobile.apk') -PathType Leaf) -or
    !(Test-Path -LiteralPath (Join-Path $root 'observer/TrackLabObserver.apk') -PathType Leaf)) {
    throw 'Please run mobile\Build.ps1 and observer\Build.ps1 first.'
}
$binary = [ordered]@{
    'TrackLab-Mobile/TrackLab-Mobile.apk'   = 'mobile/TrackLab-Mobile.apk'
    'TrackLab-Mobile/TrackLab-Observer.apk' = 'observer/TrackLabObserver.apk'
}
$source = [ordered]@{}
foreach ($item in $shared) {
    $binary["TrackLab-Mobile/$item"] = "mobile/$item"
    $source["mobile/$item"] = "mobile/$item"
}
foreach ($item in $sourceOnly) { $source[$item] = $item }

$archives = [ordered]@{
    'TrackLab-Mobile.zip' = $binary
    'TrackLab-Mobile-source.zip' = $source
}
$checksums = 'SHA256SUMS-mobile.txt'

# Check every path before publishing anything. Reject redirection through
# junctions or links, even if the name itself is on the list.
function Assert-TrackLabPackagePath([string]$Relative, [switch]$OutputFile) {
    $path = $root
    foreach ($part in $Relative.Split('/')) {
        $path = Join-Path $path $part
        $node = Get-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue
        if (!$node) {
            if ($OutputFile) { return }
            throw "Missing package input: $Relative"
        }
        if ($node.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Linked path: $path" }
    }
    if ($node.PSIsContainer) { throw "Expected a file: $path" }
}
foreach ($item in @($source.Values) + @($binary.Values)) { Assert-TrackLabPackagePath $item }
foreach ($item in @($archives.Keys) + @($binary.Keys) + $checksums) {
    Assert-TrackLabPackagePath "dist/$item" -OutputFile
}

foreach ($entry in $binary.GetEnumerator()) {
    $target = Join-Path $dist $entry.Key
    [void][IO.Directory]::CreateDirectory((Split-Path $target))
    [IO.File]::Copy((Join-Path $root $entry.Value), $target, $true)
}
foreach ($bundle in $archives.GetEnumerator()) {
    $target = Join-Path $dist $bundle.Key
    $buffer = [IO.MemoryStream]::new()
    try {
        $zip = [IO.Compression.ZipArchive]::new($buffer, 'Create', $true, [Text.Encoding]::UTF8)
        try {
            foreach ($entry in $bundle.Value.GetEnumerator()) {
                $file = if ($bundle.Key -eq 'TrackLab-Mobile.zip') {
                    Join-Path $dist $entry.Key
                } else {
                    Join-Path $root $entry.Value
                }
                [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $file, $entry.Key, 'Optimal')
            }
        } finally { $zip.Dispose() }
        [IO.File]::WriteAllBytes($target, $buffer.ToArray())
    } finally { $buffer.Dispose() }
    Write-Host "Created $target"
}

$lines = foreach ($name in @($archives.Keys) + 'TrackLab-Mobile/TrackLab-Mobile.apk' + 'TrackLab-Mobile/TrackLab-Observer.apk') {
    $hash = Get-FileHash -LiteralPath (Join-Path $dist $name) -Algorithm SHA256
    $hash.Hash.ToLowerInvariant() + '  ' + $name
}
[IO.File]::WriteAllText((Join-Path $dist $checksums), ($lines -join "`n") + "`n", [Text.Encoding]::ASCII)
