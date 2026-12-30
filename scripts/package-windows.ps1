[CmdletBinding()]
param(
    [string] $OutputDirectory = 'dist/windows',
    [ValidatePattern('^ghcr\.io/[a-z0-9][a-z0-9-]*/[a-z0-9][a-z0-9._-]*$')]
    [string] $ImagePrefix = 'ghcr.io/threepointplay/reconcile-engine',
    [ValidatePattern('^v4\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$')]
    [string] $ImageVersion,
    [string] $Dotnet = 'dotnet',
    [switch] $NoRestore
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$dotnetPath = (Get-Command $Dotnet -CommandType Application).Source
$launcher = Join-Path $root 'launcher'
$project = Join-Path $launcher 'ReconcileEngine/ReconcileEngine.csproj'
$version = 'v' + ([xml](Get-Content -Raw -LiteralPath $project)).Project.PropertyGroup.Version
if ($version -cnotmatch '^v4\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$') {
    throw "Invalid launcher version $version"
}
if (-not $ImageVersion) { $ImageVersion = $version }

$releaseName = "reconcile-engine-$version"
$output = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDirectory)
$null = New-Item -ItemType Directory -Force -Path $output
$staging = Join-Path $output "${releaseName}-staging"
$bundle = Join-Path $output $releaseName
$null = New-Item -ItemType Directory -Force -Path $bundle
$inputs = [ordered]@{
    'ReconcileEngine.exe'           = Join-Path $staging 'ReconcileEngine.exe'
    'Launch Reconcile Engine.bat'   = Join-Path $root 'deploy/windows/Launch Reconcile Engine.bat'
    'Stop Reconcile Engine.bat'     = Join-Path $root 'deploy/windows/Stop Reconcile Engine.bat'
    'Compose Reconcile Engine.cmd'  = Join-Path $root 'deploy/windows/Compose Reconcile Engine.cmd'
    'README.txt'                    = Join-Path $root 'deploy/windows/README.txt'
    '.env.example'                  = Join-Path $root '.env.example'
}
$projectLicense = Join-Path $root 'LICENSE'
if (Test-Path -LiteralPath $projectLicense -PathType Leaf) {
    $inputs['LICENSE'] = $projectLicense
}

Push-Location -LiteralPath $launcher
try {
    $publish = @('publish', $project, '-c', 'Release', '--output', $staging, '-warnaserror')
    if ($NoRestore) { $publish += '--no-restore' }
    & $dotnetPath @publish
    if ($LASTEXITCODE -ne 0) { throw 'Launcher publishing failed.' }
}
finally {
    Pop-Location
}

$assets = Get-Content -Raw -LiteralPath (Join-Path (Split-Path $project) 'obj/project.assets.json') | ConvertFrom-Json
$packs = @{
    'Microsoft.NETCore.App.Runtime.win-x64' = @{
        'DOTNET-LICENSE.txt'            = 'LICENSE.TXT'
        'DOTNET-THIRD-PARTY-NOTICES.txt' = 'THIRD-PARTY-NOTICES.TXT'
    }
    'Microsoft.WindowsDesktop.App.Runtime.win-x64' = @{
        'DOTNET-WINDOWSDESKTOP-LICENSE.txt' = 'LICENSE'
    }
}
foreach ($pack in $packs.Keys) {
    $dependency = $assets.project.frameworks.PSObject.Properties.Value.downloadDependencies |
        Where-Object name -eq $pack
    if (-not $dependency) { throw "Missing runtime pack $pack" }
    $packVersion = $dependency.version.Trim([char[]]'[]').Split(',')[0].Trim()
    foreach ($name in $packs[$pack].Keys) {
        $notice = foreach ($cache in $assets.packageFolders.PSObject.Properties.Name) {
            $candidate = Join-Path $cache "$($pack.ToLowerInvariant())/$packVersion/$($packs[$pack][$name])"
            if (Test-Path -LiteralPath $candidate -PathType Leaf) { $candidate }
        }
        $inputs[$name] = $notice | Select-Object -First 1
        if (-not $inputs[$name]) { throw "Missing license or notice in $pack" }
    }
}

foreach ($name in $inputs.Keys) {
    Copy-Item -LiteralPath $inputs[$name] -Destination (Join-Path $bundle $name) -Force
}

$compose = Get-Content -Raw -LiteralPath (Join-Path $root 'deploy/compose.release.yaml')
$compose = $compose -creplace '\$\{RECONCILE_IMAGE_PREFIX:-[^}]+\}', $ImagePrefix
$compose = $compose -creplace '\$\{RECONCILE_PROCESSOR_VERSION:-\$\{RECONCILE_VERSION:-[^}]+\}\}', $version
$compose = $compose -creplace '\$\{RECONCILE_VERSION:-[^}]+\}', $ImageVersion
foreach ($service in 'backend', 'frontend', 'processor') {
    $serviceVersion = if ($service -eq 'processor') { $version } else { $ImageVersion }
    $expectedImage = "image: $ImagePrefix-${service}:${serviceVersion}"
    if (-not $compose.Contains($expectedImage)) { throw "Missing pinned image $expectedImage" }
}
$lf = [string][char]10
[IO.File]::WriteAllText((Join-Path $bundle 'compose.yaml'), ($compose -replace '\r\n', $lf))

$files = @($inputs.Keys) + 'compose.yaml'
$manifest = foreach ($name in ($files | Sort-Object)) {
    $hash = Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $bundle $name)
    "$($hash.Hash.ToLowerInvariant())  $name"
}
[IO.File]::WriteAllText((Join-Path $bundle 'checksums.txt'), ($manifest -join $lf) + $lf)

# Add only the allowlisted files. Fixed entry times keep the archive stable across rebuilds.
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = Join-Path $output "$releaseName-windows-x64.zip"
$stream = [IO.File]::Create($zip)
$archive = [IO.Compression.ZipArchive]::new($stream, [IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($name in (($files + 'checksums.txt') | Sort-Object)) {
        $entry = $archive.CreateEntry("$releaseName/$name", [IO.Compression.CompressionLevel]::Optimal)
        $entry.LastWriteTime = [DateTimeOffset]::new(2000, 1, 1, 0, 0, 0, [TimeSpan]::Zero)
        $destination = $entry.Open()
        try {
            $source = [IO.File]::OpenRead((Join-Path $bundle $name))
            try { $source.CopyTo($destination) }
            finally { $source.Dispose() }
        }
        finally {
            $destination.Dispose()
        }
    }
}
finally {
    $archive.Dispose()
    $stream.Dispose()
}

$archive = [IO.Compression.ZipFile]::OpenRead($zip)
try {
    $expectedEntries = ($files + 'checksums.txt') | ForEach-Object { "$releaseName/$_" }
    if (Compare-Object $expectedEntries $archive.Entries.FullName -CaseSensitive) {
        throw 'Unexpected ZIP contents.'
    }
    foreach ($line in $manifest) {
        $expectedHash, $name = $line -split '  ', 2
        $entryStream = $archive.GetEntry("$releaseName/$name").Open()
        try {
            $actualHash = (Get-FileHash -InputStream $entryStream -Algorithm SHA256).Hash
            if ($actualHash -ne $expectedHash) { throw "Checksum mismatch for $name" }
        }
        finally {
            $entryStream.Dispose()
        }
    }
}
finally {
    $archive.Dispose()
}

$zipHash = (Get-FileHash -Algorithm SHA256 -LiteralPath $zip).Hash.ToLowerInvariant()
[IO.File]::WriteAllText("$zip.sha256", "$zipHash  $([IO.Path]::GetFileName($zip))$lf")
Write-Output $zip
