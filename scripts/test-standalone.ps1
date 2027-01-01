# Uses the real GUI and default browser. Only disposable profiles are supported.
param([Parameter(Mandatory)][string] $Extracted, [switch] $BrowserSuite)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path "$PSScriptRoot\..").Path
$bundle = (Resolve-Path -LiteralPath $Extracted).Path
$exe = Join-Path $bundle 'Clerklet.exe'
if (Get-Process -Name Clerklet -ErrorAction SilentlyContinue) { throw 'Close existing Clerklet windows first.' }
$test = New-Item -ItemType Directory -Path "$repo\.tools\standalone\run-$([guid]::NewGuid().ToString('N'))"
Write-Output "Evidence in $test"
$profileRoot = Join-Path $test 'Clerklet'
$log = Join-Path $profileRoot 'Logs\Clerklet.log'
$exportPath = '/api/v4/workspaces/1683c444-f29a-4610-9387-f245b82fee04/export'

function Start-Candidate {
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $exe
    $info.WorkingDirectory = $test.FullName
    $info.UseShellExecute = $false
    $info.EnvironmentVariables['LOCALAPPDATA'] = $test.FullName
    $info.EnvironmentVariables['PATH'] = "$env:SystemRoot\System32;$env:SystemRoot"
    $info.EnvironmentVariables['DOTNET_ROOT'] = ''
    $info.EnvironmentVariables['JAVA_HOME'] = ''
    return [System.Diagnostics.Process]::Start($info)
}

function Wait-ForDirectory($process, $number) {
    $timer = [Diagnostics.Stopwatch]::StartNew()
    while ($timer.Elapsed.TotalSeconds -lt 150 -and !$process.HasExited) {
        if (Test-Path -LiteralPath $log) {
            $lines = Get-Content -LiteralPath $log
            if ($lines[-1] -match 'Unavailable') { break }
            if (@($lines | Select-String 'Ready on port').Count -ge $number) {
                $port = (Get-Content -Raw "$profileRoot\Current.json" | ConvertFrom-Json).Port
                $env:WORKSPACE_BASE_URL = "http://127.0.0.1:$port"
                $null = Invoke-RestMethod "$env:WORKSPACE_BASE_URL/api/v4/workspaces/recent?page=0" -TimeoutSec 5
                Write-Output "Launch $number ready at $env:WORKSPACE_BASE_URL after $($timer.ElapsedMilliseconds) ms"
                return
            }
        }
        Start-Sleep -Milliseconds 150
    }
    throw 'Candidate did not become ready.'
}

function Set-DisposableSession {
    # Simulate the fragment handed to the default browser in this disposable profile only.
    Add-Type -AssemblyName System.Security
    $selection = Get-Content -Raw "$profileRoot\Current.json" | ConvertFrom-Json
    $port = $selection.Port
    $env:WORKSPACE_BASE_URL = "http://127.0.0.1:$port"
    $instance = Invoke-RestMethod "$env:WORKSPACE_BASE_URL/api/desktop/state"
    $data = [System.Security.Cryptography.ProtectedData]::Unprotect(
        [IO.File]::ReadAllBytes("$profileRoot\Access.bin"), $null, 'CurrentUser')
    $appKey = ([Text.Encoding]::UTF8.GetString($data) | ConvertFrom-Json).App
    $hmac = New-Object System.Security.Cryptography.HMACSHA256
    try {
        $hmac.Key = [byte[]] ([regex]::Matches($appKey, '..') | ForEach-Object { [Convert]::ToByte($_.Value, 16) })
        $bytes = $hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes("desktop/$instance/$port"))
        $env:CLERKLET_TEST_SESSION = [BitConverter]::ToString($bytes).Replace('-', '')
    } finally { $hmac.Dispose() }
}

function Close-Candidate($process) {
    Set-DisposableSession
    $timer = [Diagnostics.Stopwatch]::StartNew()
    $reply = Invoke-RestMethod "$env:WORKSPACE_BASE_URL/api/desktop/quit" -Method Post -Headers @{
        Origin = $env:WORKSPACE_BASE_URL
        'X-Clerklet-Session' = $env:CLERKLET_TEST_SESSION
    }
    if (!$reply.closing -or !$process.WaitForExit(75000)) { throw 'Shutdown failed' }
    Write-Output "Shutdown took $($timer.ElapsedMilliseconds) ms"
}

function Test-Recovery {
    Invoke-WebRequest -UseBasicParsing "$env:WORKSPACE_BASE_URL$exportPath" -OutFile "$test\after.jsonl"
    if ((Get-FileHash "$test\before.jsonl").Hash -ne (Get-FileHash "$test\after.jsonl").Hash) {
        throw 'Financial evidence changed'
    }
    Write-Output 'PASS matching financial export'
}

try {
    $app = Start-Candidate
    Wait-ForDirectory $app 1
    $again = Start-Candidate
    if (!$again.WaitForExit(10000) -or $app.HasExited) { throw 'Duplicate launch failed' }
    Write-Output 'PASS second launch returned'
    $children = Get-Process -Name Clerklet,postgres,python,java | Where-Object { $_.Path -like "$bundle\*" }
    $children | Select-Object Name,Id,WorkingSet64,PrivateMemorySize64 | Format-Table
    $listeners = Get-NetTCPConnection -State Listen | Where-Object OwningProcess -In $children.Id
    $listeners | Select-Object LocalAddress,LocalPort,OwningProcess | Format-Table
    if ($listeners.Count -ne 3 -or ($listeners | Where-Object LocalAddress -ne '127.0.0.1')) { throw 'Unexpected listeners' }
    $total = ($children | Measure-Object WorkingSet64 -Sum).Sum
    Write-Output "Combined working sets $total bytes"
    Write-Output "Combined private $(($children | Measure-Object PrivateMemorySize64 -Sum).Sum) bytes"
    Set-DisposableSession
    node.exe "$repo\deploy\standalone\browser.cjs" "$test\before.jsonl"
    if ($LASTEXITCODE) { throw 'Browser smoke failed' }
    Close-Candidate $app
    $app = Start-Candidate
    Wait-ForDirectory $app 2
    Test-Recovery
    $app.Kill()
    $app.WaitForExit()
    $app = Start-Candidate
    Wait-ForDirectory $app 3
    Test-Recovery
    if ($BrowserSuite) {
        $env:CLERKLET_DESKTOP_ORIGIN = $env:WORKSPACE_BASE_URL
        $env:E2E_ADVISORY_MODE = 'off'
        $env:PLAYWRIGHT_CHANNEL = 'msedge'
        $env:NO_COLOR = $null
        $env:FORCE_COLOR = $null
        Push-Location "$repo\frontend"
        try {
            & .\node_modules\.bin\playwright.cmd test --workers=2 --reporter=list
            if ($LASTEXITCODE) { throw 'Playwright failed' }
        } finally { Pop-Location }
    }
} finally {
    if ($app -and !$app.HasExited) { Close-Candidate $app }
    $env:CLERKLET_TEST_SESSION = $null
    if (Test-Path -LiteralPath $log) { Get-Content -LiteralPath $log -Tail 30 }
    $left = Get-Process -Name Clerklet,postgres,python,java -ErrorAction SilentlyContinue |
        Where-Object { $_.Path -like "$bundle\*" }
    if ($left) { throw 'Processes remain' }
}
