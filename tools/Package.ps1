$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
Set-Location -LiteralPath $root
$dist = Join-Path $root 'dist'
$app = Join-Path $dist 'TrackLab'
if (!(Test-Path -LiteralPath "$app\TrackLab.exe") -or !(Test-Path -LiteralPath "$app\licenses\DotNet.txt")) {
    throw 'Please run tools\Build.ps1 first.'
}
if (!(Test-Path -LiteralPath 'observer\TrackLabObserver.apk' -PathType Leaf)) {
    throw 'Please run observer\Build.ps1 first.'
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
$common = @('图文教程.html','01-验证模拟定位.cmd','02-打开西工大体育.cmd',
    'observer\TrackLabObserver.apk','tools\android\Wait-TrackLabDevice.ps1',
    'tools\android\Install-Observer.ps1','tools\android\Start-ObserverEmulator.ps1','tools\android\Prepare-Image.ps1','Start-Test.ps1')
foreach ($dir in @('docs','samples','licenses')) {
    foreach ($file in Get-ChildItem -LiteralPath $dir -Recurse -File) {
        if ($file.Extension -in @('.md','.txt','.png','.json','.osm','.gpx','.kml','.tracklab')) {
            $common += $file.FullName.Substring($root.Length+1)
        }
    }
}
foreach ($relative in $common) {
    $to = Join-Path $app $relative
    New-Item -ItemType Directory -Path (Split-Path $to) -Force | Out-Null
    Copy-Item -LiteralPath (Join-Path $root $relative) -Destination $to -Force
}
$source = @($common | Where-Object { $_ -ne 'observer\TrackLabObserver.apk' }) + @('TrackLab.slnx','.gitignore','Directory.Build.props',
    'observer\AndroidManifest.xml','observer\MainActivity.java','observer\Build.ps1','observer\.gitignore',
    'observer\PreviewStats.java','observer\PreviewStatsTest.java')
foreach ($file in Get-ChildItem -LiteralPath 'src','tests','tools' -Recurse -File) {
    $r = $file.FullName.Substring($root.Length+1)
    if ($r -notmatch '\\(bin|obj)\\' -and ($r -match '\.(cs|csproj|ps1|js|html|css|ico|png|manifest|lock.json)$' -or $file.Name -eq 'LICENSE')) { $source += $r }
}
function Write-TrackLabZip([string]$name,[string]$folder,[string]$prefix,[string[]]$items) {
    $zipPath = Join-Path $dist "$name.zip"
    $temp = Join-Path $dist "$name-$([guid]::NewGuid().ToString('N')).tmp"
    $zip = [IO.Compression.ZipFile]::Open($temp,'Create')
    try {
        foreach ($r in ($items | Sort-Object -Unique)) {
            if (($r -match '(\.apk|\.jks|\.keystore|\.pfx|\.pem|\.user|\.log|\.key|\.pdb|\.tmp)($|\.)' -and $r -ne 'observer\TrackLabObserver.apk') -or
                $r -match '(^|\\)(\.build|\.git|bin|obj|build|out|dist)(\\|$)') { throw "Unexpected file $r" }
            $entry = "$prefix/" + $r.Replace('\','/')
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,(Join-Path $folder $r),$entry,'Optimal') | Out-Null
        }
    } finally { $zip.Dispose() }
    [IO.File]::Move($temp,$zipPath,$true)
    Get-Item -LiteralPath $zipPath | Select-Object Name,Length
}
$published = @(Get-ChildItem -LiteralPath $app -Recurse -File | ForEach-Object { $_.FullName.Substring($app.Length+1) })
Write-TrackLabZip 'TrackLab-win-x64' $app 'TrackLab' $published
Write-TrackLabZip 'TrackLab-source' $root 'TrackLab-source' $source
Get-FileHash -LiteralPath "$dist\TrackLab-win-x64.zip","$dist\TrackLab-source.zip" -Algorithm SHA256 |
    ForEach-Object { $_.Hash.ToLowerInvariant() + '  ' + (Split-Path $_.Path -Leaf) } |
    Set-Content -LiteralPath "$dist\SHA256SUMS.txt" -Encoding ascii
