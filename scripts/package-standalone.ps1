# Offline assembly with pinned, pre-provisioned inputs. See docs/standalone/README.md.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot\..").Path
$tools = Join-Path $root '.tools'
$version = '4.2.0-rc.2'
if ($env:CLERKLET_RELEASE_PROJECT_TOKEN) { throw 'RC2 evaluation packages must have usage sharing unconfigured.' }
$destination = "$root\dist\standalone\Clerklet-$version-windows-x64"
if ((Test-Path $destination) -or (Test-Path "$destination.zip")) {
    throw 'Preserve the previous build in another folder before packaging.'
}
$env:JAVA_HOME = "$tools\jdk21\jdk21.0.13_1"
$env:PATH = "$tools\dotnet-10.0.405;$tools\node-v24.15.0-win-x64;$env:JAVA_HOME\bin;$tools\apache-maven-3.9.12\bin;$env:PATH"
$env:DOTNET_CLI_HOME = "$tools\v41-dotnet-home"
$env:NUGET_PACKAGES = "$tools\v41-nuget"
$env:DOTNET_CLI_TELEMETRY_OPTOUT = '1'
$env:NG_CLI_ANALYTICS = 'false'
$stage = "$tools\standalone"
$null = New-Item -ItemType Directory -Path $stage -Force

Push-Location $root
try {
    & mvn.cmd -o "-Dmaven.repo.local=$tools\maven-repository" -f backend/pom.xml package -DskipTests
    if ($LASTEXITCODE) { throw 'Backend build failed' }
    Set-Location frontend
    & npm.cmd run build
    if ($LASTEXITCODE) { throw 'Web build failed' }
    Set-Location "$root\launcher"
    & dotnet.exe restore Standalone --configfile "$tools\v41-nuget.config"
    if ($LASTEXITCODE) { throw 'Restore the local runtime packs first' }
    & dotnet.exe publish Standalone --no-restore -c Release -warnaserror -o "$stage\publish"
    if ($LASTEXITCODE) { throw 'Launcher build failed' }
    Set-Location $root
    if (!(Test-Path "$stage\java")) {
        & jlink.exe --add-modules java.se,jdk.unsupported,jdk.crypto.ec,jdk.charsets,jdk.zipfs,jdk.management,jdk.localedata --strip-debug --no-man-pages --no-header-files --output "$stage\java"
        if ($LASTEXITCODE) { throw 'Java runtime build failed' }
    }
    & .\.venv\Scripts\python.exe deploy\standalone\assemble.py
    if ($LASTEXITCODE) { throw 'Assembly failed' }
    $actual = (Get-FileHash -LiteralPath "$destination.zip" -Algorithm SHA256).Hash
    $expected = (Get-Content "$destination.zip.sha256").Split(' ')[0]
    if ($actual -ne $expected) { throw 'Archive checksum mismatch' }
} finally {
    Pop-Location
}
