<#
.SYNOPSIS
    Starts the real NOVER app and checks that it keeps running.

.DESCRIPTION
    Launches Nover.exe (a published or installed copy, not the screenshot
    build), waits, and fails if the process has ended. On failure, and
    always for the record, it prints the app's own log
    (%LOCALAPPDATA%\NOVER\Logs), noverd's log (%ProgramData%\NOVER) and the
    crash entries Windows wrote to the Application event log since the
    start (.NET Runtime, Application Error, Windows Error Reporting).
    Closes the app at the end.
#>
param(
    [Parameter(Mandatory = $true)][string]$Exe,
    [int]$Seconds = 25
)

$ErrorActionPreference = 'Stop'
if (-not (Test-Path $Exe)) { throw "$Exe does not exist." }

$appLogs = Join-Path $env:LOCALAPPDATA 'NOVER\Logs'
$serviceLogs = Join-Path $env:ProgramData 'NOVER'

function Show-Logs([datetime]$since) {
    Write-Host '::group::App log'
    Get-ChildItem $appLogs -File -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTime -ge $since } |
        ForEach-Object { Write-Host "== $($_.FullName)"; Get-Content $_.FullName -Tail 200 }
    Write-Host '::endgroup::'
    Write-Host '::group::noverd log'
    Get-ChildItem $serviceLogs -File -Filter '*.log' -ErrorAction SilentlyContinue |
        ForEach-Object { Write-Host "== $($_.FullName)"; Get-Content $_.FullName -Tail 100 }
    Write-Host '::endgroup::'
    Write-Host '::group::Application event log (crashes)'
    try {
        Get-WinEvent -FilterHashtable @{ LogName = 'Application'; StartTime = $since } -ErrorAction Stop |
            Where-Object { $_.ProviderName -in '.NET Runtime', 'Application Error', 'Windows Error Reporting', 'Application Hang' } |
            ForEach-Object { Write-Host "-- $($_.TimeCreated) $($_.ProviderName) $($_.Id)"; Write-Host $_.Message }
    } catch {
        Write-Host "no entries ($_)"
    }
    Write-Host '::endgroup::'
}

$start = (Get-Date).AddSeconds(-2)
$p = Start-Process -FilePath $Exe -PassThru
$null = $p.Handle  # without this, ExitCode stays empty after the process ends
$exited = $p.WaitForExit($Seconds * 1000)
Show-Logs $start
if ($exited) {
    throw "Nover.exe ended after start (exit code $($p.ExitCode), 0x$('{0:X8}' -f $p.ExitCode))."
}
Write-Host "Nover.exe is still running after $Seconds seconds."
Stop-Process -Id $p.Id -Force
