param([switch]$NoRestore)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
Set-Location -LiteralPath $root
$dotnet = Join-Path $env:USERPROFILE '.dotnet\dotnet.exe'
if (!(Test-Path -LiteralPath $dotnet)) { $dotnet = (Get-Command dotnet.exe -CommandType Application).Source }
$env:DOTNET_ROOT = Split-Path $dotnet
$env:DOTNET_CLI_HOME = Join-Path $root '.build'
$env:NUGET_PACKAGES = Join-Path $env:DOTNET_CLI_HOME 'packages'
$env:DOTNET_NOLOGO = '1'
$env:DOTNET_CLI_TELEMETRY_OPTOUT = '1'
$env:PATH = "$env:DOTNET_ROOT;$env:PATH"
function Invoke-TrackLabDotnet {
    & $dotnet @args
    if ($LASTEXITCODE -ne 0) { throw "dotnet failed ($LASTEXITCODE) $args" }
}
$app = 'src/Track.App/Track.App.csproj'
if (!$NoRestore) {
    Invoke-TrackLabDotnet restore TrackLab.slnx --locked-mode '-m:1'
    Invoke-TrackLabDotnet restore $app -r win-x64 '-p:SelfContained=true' --locked-mode '-m:1'
}
Invoke-TrackLabDotnet run --project tests/Track.Tests --no-restore -c Release
Invoke-TrackLabDotnet publish $app -c Release -r win-x64 --self-contained true --no-restore '-p:DebugType=None' '-p:DebugSymbols=false' -o dist/TrackLab
$dest = Join-Path $root 'dist\TrackLab\licenses'
New-Item -Path $dest -ItemType Directory -Force | Out-Null
$deps = Get-Content -LiteralPath 'dist\TrackLab\TrackLab.deps.json' -Raw | ConvertFrom-Json
function Copy-TrackLabLicense([string]$name, [string]$file, [string]$output) {
    $key = $deps.libraries.PSObject.Properties.Name | Where-Object { $_ -like "$name/*" -or $_ -like "runtimepack.$name/*" } | Select-Object -First 1
    if (!$key) { throw "Dependency $name not found in release." }
    $package = Join-Path $env:NUGET_PACKAGES "$name\$(($key -split '/')[-1])"
    Copy-Item -LiteralPath (Join-Path $package $file) -Destination (Join-Path $dest $output) -Force
}
Copy-TrackLabLicense 'Microsoft.NETCore.App.Runtime.win-x64' 'LICENSE.TXT' 'DotNet.txt'
Copy-TrackLabLicense 'Microsoft.NETCore.App.Runtime.win-x64' 'THIRD-PARTY-NOTICES.TXT' 'DotNet-notices.txt'
Copy-TrackLabLicense 'Microsoft.WindowsDesktop.App.Runtime.win-x64' 'LICENSE' 'WindowsDesktop.txt'
Copy-TrackLabLicense 'Microsoft.Web.WebView2' 'LICENSE.txt' 'WebView2.txt'
Copy-TrackLabLicense 'Microsoft.Web.WebView2' 'NOTICE.txt' 'WebView2-notices.txt'
Copy-Item -LiteralPath 'licenses\NetTopologySuite.txt' -Destination $dest -Force
Write-Host 'Build and tests passed. Run dist\TrackLab\TrackLab.exe.'
