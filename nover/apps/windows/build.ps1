<#
.SYNOPSIS
    Builds NOVER for Windows: restore, build, test, publish (and optionally the installer).

.DESCRIPTION
    Run from any folder on Windows 10/11 with the .NET 8 SDK installed:

        powershell -ExecutionPolicy Bypass -File apps\windows\build.ps1

    Steps:
      1. dotnet restore        (app for the chosen platform, tests)
      2. dotnet build          (Release, chosen platform)
      3. dotnet test           (Nover.Core.Tests)
      4. dotnet publish        -> apps\windows\out\app  (self-contained .NET and Windows App SDK)

    Optional:
      -BuildService  also builds noverd.exe with Go into out\service (wintun.dll must be put there by hand)
                     With -ApiBase (or $env:NOVER_API_BASE) that noverd.exe is a production build for
                     that API; without it, it is a development build and the app says so.
      -Installer     also compiles installer\nover.iss with Inno Setup 6 (ISCC.exe) into out\installer

.PARAMETER Platform
    x64 (default) or ARM64. The installer is x64 only.

.PARAMETER ApiBase
    The NOVER API address compiled into noverd.exe, e.g. https://api.example.com
    (default: $env:NOVER_API_BASE). Only used with -BuildService.
#>
[CmdletBinding()]
param(
    [ValidateSet('x64', 'ARM64')]
    [string]$Platform = 'x64',
    [string]$Configuration = 'Release',
    [switch]$SkipTests,
    [switch]$BuildService,
    [switch]$Installer,
    [string]$ApiBase = $env:NOVER_API_BASE
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$root = $PSScriptRoot
$appProject = Join-Path $root 'src\Nover.App\Nover.App.csproj'
$testProject = Join-Path $root 'tests\Nover.Core.Tests\Nover.Core.Tests.csproj'
$outDir = Join-Path $root 'out'
$rid = if ($Platform -eq 'ARM64') { 'win-arm64' } else { 'win-x64' }
$appOut = if ($Platform -eq 'ARM64') { Join-Path $outDir 'app-arm64' } else { Join-Path $outDir 'app' }
$serviceOut = Join-Path $outDir 'service'

function Invoke-Step {
    param([string]$Name, [scriptblock]$Command)
    Write-Host ""
    Write-Host "==> $Name" -ForegroundColor Cyan
    & $Command
    if ($LASTEXITCODE -ne 0) {
        throw "$Name failed (exit code $LASTEXITCODE)."
    }
}

if (-not (Get-Command dotnet -ErrorAction SilentlyContinue)) {
    throw 'The .NET SDK (8.0 or later) is required: https://dotnet.microsoft.com/download'
}

$env:DOTNET_CLI_TELEMETRY_OPTOUT = '1'
$env:DOTNET_NOLOGO = '1'

Invoke-Step 'Restore' {
    dotnet restore $appProject -p:Platform=$Platform -r $rid
    if ($LASTEXITCODE -eq 0) { dotnet restore $testProject }
}

Invoke-Step "Build ($Configuration, $Platform)" {
    dotnet build $appProject -c $Configuration -p:Platform=$Platform -r $rid --no-restore
}

if (-not $SkipTests) {
    Invoke-Step 'Test' {
        dotnet test $testProject -c $Configuration --no-restore --logger 'console;verbosity=normal'
    }
}

if (Test-Path $appOut) {
    Remove-Item $appOut -Recurse -Force
}

Invoke-Step "Publish -> $appOut" {
    dotnet publish $appProject -c $Configuration -p:Platform=$Platform -r $rid --self-contained true `
        -p:WindowsAppSDKSelfContained=true -p:WindowsPackageType=None -o $appOut
}

if (-not (Test-Path (Join-Path $appOut 'Nover.exe'))) {
    throw "Publish did not produce $appOut\Nover.exe."
}

if ($BuildService) {
    if (-not (Get-Command go -ErrorAction SilentlyContinue)) {
        throw '-BuildService needs Go (see go.mod in the repository root).'
    }
    $repoRoot = (Resolve-Path (Join-Path $root '..\..')).Path
    $goArch = if ($Platform -eq 'ARM64') { 'arm64' } else { 'amd64' }
    if ($ApiBase -and $ApiBase -notmatch '^https://') {
        throw "-ApiBase must be an https:// URL (got '$ApiBase')."
    }
    # Same flag as scripts/build.sh: noverd only talks to this API, and the
    # app shows no "Development mode" badge.
    $goFlags = @('-trimpath')
    if ($ApiBase) {
        $goFlags += @('-ldflags', "-X main.apiBase=$ApiBase")
    }
    else {
        Write-Warning 'No -ApiBase or NOVER_API_BASE: noverd.exe is a development build.'
    }
    New-Item -ItemType Directory -Force -Path $serviceOut | Out-Null
    Invoke-Step "Build noverd ($goArch)" {
        Push-Location $repoRoot
        try {
            $env:GOOS = 'windows'
            $env:GOARCH = $goArch
            $env:CGO_ENABLED = '0'
            go build @goFlags -o (Join-Path $serviceOut 'noverd.exe') ./cmd/noverd
        }
        finally {
            Pop-Location
            Remove-Item Env:GOOS, Env:GOARCH, Env:CGO_ENABLED -ErrorAction SilentlyContinue
        }
    }
}

if ($Installer) {
    if ($Platform -ne 'x64') {
        throw 'The installer is x64 only.'
    }
    foreach ($file in 'noverd.exe', 'wintun.dll') {
        if (-not (Test-Path (Join-Path $serviceOut $file))) {
            throw "$serviceOut\$file is missing. See README.md (Installer)."
        }
    }
    $iscc = (Get-Command iscc -ErrorAction SilentlyContinue).Source
    if (-not $iscc) {
        $candidates = @(
            (Join-Path ${env:ProgramFiles(x86)} 'Inno Setup 6\ISCC.exe'),
            (Join-Path $env:ProgramFiles 'Inno Setup 6\ISCC.exe')
        )
        $iscc = $candidates | Where-Object { Test-Path $_ } | Select-Object -First 1
    }
    if (-not $iscc) {
        throw 'Inno Setup 6 (ISCC.exe) was not found: https://jrsoftware.org/isinfo.php'
    }
    Invoke-Step 'Installer' {
        & $iscc (Join-Path $root 'installer\nover.iss')
    }
}

Write-Host ""
Write-Host "Done. App: $appOut" -ForegroundColor Green
