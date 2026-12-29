[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [string] $ZipPath
)

$ErrorActionPreference = 'Stop'
$zip = Get-Item -LiteralPath $ZipPath
$expectedHash = (Get-Content -LiteralPath "$($zip.FullName).sha256") -split '  ', 2 | Select-Object -First 1
if ((Get-FileHash -LiteralPath $zip.FullName -Algorithm SHA256).Hash -ne $expectedHash) {
    throw 'Release ZIP checksum did not match.'
}

# Exercise the extracted executable and fallback from a distinct working directory.
$target = Join-Path $zip.DirectoryName ("Reconcile smoke $([char]0x00E9) " + [Guid]::NewGuid())
Expand-Archive -LiteralPath $zip.FullName -DestinationPath $target
$folders = @(Get-ChildItem -LiteralPath $target -Directory)
if ($folders.Count -ne 1) { throw 'Expected one extracted release folder.' }
$bundle = $folders[0]
$exe = Join-Path $bundle.FullName 'ReconcileEngine.exe'
$compose = Join-Path $bundle.FullName 'compose.yaml'
$outside = $zip.DirectoryName
$child = $null
try {
    $child = Start-Process -FilePath $exe -WorkingDirectory $outside -PassThru
    $deadline = [DateTime]::UtcNow.AddSeconds(35)
    do {
        if ($child.HasExited) { throw "The launcher exited early with code $($child.ExitCode)." }
        $child.Refresh()
        if ($child.MainWindowTitle -eq 'Reconcile Engine') { break }
        Start-Sleep -Milliseconds 250
    } while ([DateTime]::UtcNow -lt $deadline)
    if ($child.MainWindowTitle -ne 'Reconcile Engine') { throw 'The launcher window did not appear.' }
    Write-Output 'The packaged launcher opened from a separate directory.'

    $savedCompose = "$compose.saved"
    Move-Item -LiteralPath $compose -Destination $savedCompose
    try {
        foreach ($name in 'Launch Reconcile Engine.bat', 'Stop Reconcile Engine.bat') {
            $start = [Diagnostics.ProcessStartInfo]::new((Join-Path $env:SystemRoot 'System32/cmd.exe'))
            $start.WorkingDirectory = $outside
            $start.UseShellExecute = $false
            $start.CreateNoWindow = $true
            $start.RedirectStandardOutput = $true
            $start.EnvironmentVariables['RECONCILE_TEST_BATCH'] = Join-Path $bundle.FullName $name
            $start.Arguments = '/d /s /c ""%RECONCILE_TEST_BATCH%" < NUL"'
            $fallback = [Diagnostics.Process]::Start($start)
            try {
                if (-not $fallback.WaitForExit(10000)) {
                    $fallback.Kill()
                    throw "$name did not return after finding the missing configuration."
                }
                if ($fallback.ExitCode -ne 1 -or $fallback.StandardOutput.ReadToEnd() -notmatch 'compose\.yaml is missing') {
                    throw "$name did not report the missing Compose file."
                }
            }
            finally {
                $fallback.Dispose()
            }
        }
        Write-Output 'Both standalone fallback scripts resolved the Unicode release directory and reported the missing configuration.'
    }
    finally {
        Move-Item -LiteralPath $savedCompose -Destination $compose
    }
}
finally {
    if ($child -and -not $child.HasExited) {
        $null = $child.CloseMainWindow()
        if (-not $child.WaitForExit(5000)) {
            Stop-Process -Id $child.Id
        }
    }
}
