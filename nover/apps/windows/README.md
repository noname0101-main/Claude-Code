# NOVER for Windows

The NOVER desktop app for Windows 10 (1809 or later) and Windows 11. It is an
unprivileged WinUI 3 app. Everything that needs privileges (the tunnel, the
firewall, DNS, talking to the NOVER API) happens in the NOVER service, `noverd`
(`NoverService`, "NOVER VPN Service"). The app talks to it over
`\\.\pipe\nover-daemon` using the protocol in [`docs/IPC.md`](../../docs/IPC.md).

The app shows only what noverd reports:
- "Protected" appears only when noverd's state says `protected: true`.
- Server lists, latency, load and account data come from noverd. A value it does not report is shown as "—".
- If the service is missing, not running or not trusted, the app says so and offers Retry.
- When noverd reports `environment: "development"`, a "Development mode" badge is shown.

## Layout

```
apps/windows/
  Nover.sln                     all three projects (x64 / ARM64)
  build.ps1                     restore, build, test, publish (+ optional service and installer)
  Directory.Build.props         shared settings (C# 12, nullable, version)
  src/Nover.Core/               net8.0, no Windows dependencies
    Ipc/                        pipe transport, line framing, request/response/event client,
                                pipe server verification
    Models/                     JSON models for docs/IPC.md (source-generated System.Text.Json)
    Services/                   NoverDaemonClient, session, connection, notifications, settings store
    Presentation/               status text and colours, formatting, error messages, server ranking
    ViewModels/                 shell, dashboard, servers, account, settings, sign in / register / reset
    Validation/                 e-mail, password, reset code, DNS and API address checks
    Localization/               English and Danish strings (.resw), ReswLocalizer
  src/Nover.App/                WinUI 3 (Windows App SDK 1.7, unpackaged, self-contained)
    Program.cs                  entry point: single instance, maintenance switches
    App.xaml(.cs)               composition, tray, close-to-tray, notifications
    MainWindow.xaml(.cs)        custom title bar, page hosts
    Views/                      Dashboard, Servers, Account, Settings, Login, Register, PasswordReset
    Themes/Theme.xaml           colours, type, brushes, control overrides
    Interop/                    tray icon (Shell_NotifyIcon), window subclass, P/Invoke
    Services/                   paths, log file, Run key, toasts, dialogs, restart
    Assets/                     NOVER icon and white logo (copied unchanged from /brand)
  tests/Nover.Core.Tests/       xUnit tests for Nover.Core (run on any OS)
  installer/nover.iss           Inno Setup 6 script
```

Nover.Core contains all of the logic, so it is tested without Windows. The App
project contains only the UI, the window and tray plumbing, and the Windows
services. Its code-behind only passes view models to views and handles Enter in
forms.

## Requirements

- Windows 10 1809+ or Windows 11, x64 or ARM64.
- .NET 8 SDK.
- To build in Visual Studio 2022 (17.8+), install the "Windows application development" workload. The `dotnet` CLI alone also works.
- Inno Setup 6.3+ (`ISCC.exe`) for the installer.
- Go (see the repository's `go.mod`) to build `noverd.exe` with `-BuildService`.

## Build

```powershell
# Restore, build Release x64, run tests, publish to apps\windows\out\app
powershell -ExecutionPolicy Bypass -File apps\windows\build.ps1

# Also build noverd.exe (Go) into out\service, then the installer into out\installer
powershell -ExecutionPolicy Bypass -File apps\windows\build.ps1 -BuildService -Installer

# ARM64 app (published to out\app-arm64; the installer is x64 only)
powershell -ExecutionPolicy Bypass -File apps\windows\build.ps1 -Platform ARM64
```

The same steps by hand:

```powershell
cd apps\windows
dotnet restore src\Nover.App\Nover.App.csproj -p:Platform=x64 -r win-x64
dotnet build   src\Nover.App\Nover.App.csproj -c Release -p:Platform=x64 -r win-x64
dotnet test    tests\Nover.Core.Tests\Nover.Core.Tests.csproj -c Release
dotnet publish src\Nover.App\Nover.App.csproj -c Release -p:Platform=x64 -r win-x64 `
    --self-contained true -p:WindowsAppSDKSelfContained=true -o out\app
```

`out\app` is self-contained. It includes the .NET runtime and the Windows App SDK
runtime, so nothing else needs to be installed on the target machine.

The tests run anywhere (`dotnet test tests/Nover.Core.Tests/Nover.Core.Tests.csproj`).
The App project builds on Windows only, because the WinUI XAML compiler is
Windows-only.

## Installer

`installer\nover.iss` expects:

| Path | Contents |
| --- | --- |
| `out\app\` | the published app (`build.ps1`) |
| `out\service\noverd.exe` | noverd for Windows amd64 (`build.ps1 -BuildService`, or the CI build) |
| `out\service\wintun.dll` | the amd64 `wintun.dll` from the official Wintun release. noverd loads it from its own folder. |

`iscc installer\nover.iss` (or `build.ps1 -Installer`) writes
`out\installer\NOVER-Setup-<version>-x64.exe`. The version is read from
`Nover.exe` unless `/DAppVersion=x.y.z` is given.

The installer:
- requires administrator rights and installs into `C:\Program Files\NOVER`;
- closes the app and stops an existing `NoverService` (`noverd.exe stop`) before copying files, because a running service locks `noverd.exe`;
- runs `noverd.exe install`, which creates the service or points the existing one at the new files, and starts it. A failure is reported instead of hidden;
- offers "Start NOVER when I sign in to Windows" (off by default). This runs `Nover.exe --enable-startup` as the user who started setup;
- adds a Start menu shortcut.

Uninstall:
- runs `Nover.exe --uninstall-cleanup` (removes the Run value and the notification registration);
- closes the app;
- runs `noverd.exe uninstall`;
- deletes `%ProgramData%\NOVER` (noverd's state and log).

An upgrade stops the service, so an active connection ends during the upgrade.

The installer and binaries are not code-signed by this script. Add `SignTool`
to `nover.iss` when a certificate is available.

## Running during development

The app connects only to a pipe served by a process running as LocalSystem
(see "Pipe server verification" below). For development, install the service
from an elevated prompt (`noverd.exe install`) instead of running `noverd run`
in a console. A console noverd runs as your user, and the app shows "The NOVER
service could not be verified".

When the app runs from `bin\` (no `noverd.exe` next to it), the image-path
check is skipped. The LocalSystem check is not.

## Pipe server verification

noverd's pipe allows SYSTEM, Administrators and interactive users. Another local
process could create the pipe name before noverd starts and pose as the service
to collect an e-mail address and password. So after connecting, and before
sending anything, `NamedPipeTransport` checks who serves the pipe
(`Ipc/PipeServerVerification.cs`):

1. `GetNamedPipeServerProcessId` and `GetNamedPipeServerSessionId` on the pipe handle.
2. `OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION)`, then `OpenProcessToken` and `GetTokenInformation(TokenUser)`. The token user must be LocalSystem (`S-1-5-18`).
3. If Windows denies opening the server's token, the pipe's owner must be SYSTEM or Administrators, and the server must run in session 0. Standard users usually get "access denied" for a LocalSystem process. Neither condition can be produced by a non-admin process.
4. If the app is installed next to `noverd.exe`, the server's image (`QueryFullProcessImageName`) must be that file.

If any check fails, the app closes the pipe without sending a request. It then shows "The NOVER service could not be verified" (error code `untrusted_service`).

## What the app stores

- `%LOCALAPPDATA%\NOVER\app-settings.json`: the app's own settings (start minimised, notifications, language).
- `%LOCALAPPDATA%\NOVER\Logs\app.log` (rotated at 1 MiB): events and error codes. The log never contains passwords, tokens, codes, e-mail addresses, exception messages or server addresses.
- `HKCU\Software\Microsoft\Windows\CurrentVersion\Run\NOVER`: only when "Start with Windows" is on.

The account session lives in noverd, not in the app.

## Settings

| Setting | Stored by | Notes |
| --- | --- | --- |
| Connect automatically, kill switch, allow local network, DNS (NOVER or custom, at most 8 servers) | noverd (`set_settings`) | |
| API address | noverd | Only in development mode |
| Start with Windows | HKCU Run key | |
| Start minimised to the tray | app | Applies only when Windows starts the app |
| Notifications on connection changes | app | |
| Language: Windows default, English, Dansk | app | Takes effect after a restart (offered in Settings) |

## Screenshots

A separate screenshot build renders the main screens (dashboard in each
state, servers, settings, account, sign-in, and three of them again in a
1440 px window when the screen allows it) into PNG files. It runs the real
window against the in-memory fake `noverd` from the tests, which serves test
data; nothing in it talks to a real service.

```powershell
dotnet build src\Nover.App\Nover.App.csproj -c Release -p:Platform=x64 -p:NoverScreenshots=true -o $env:TEMP\nover-shots
& $env:TEMP\nover-shots\Nover.exe --screenshots .\screenshots-out\da --screenshot-language da
```

The `--screenshots` switch, the fake service and its test data exist only in
that build (`NOVER_SCREENSHOTS`); `build.ps1` and the installer never include
them. CI runs it on every push and uploads the pictures as the
`nover-windows-screenshots` artifact.

Each capture is also checked for elements that reach past the window's
right edge. Any it finds are listed in `screenshots.log` (with the
horizontal size of every visible scroll area), and the run exits with code 2
after saving all screens; CI then marks the screenshot step as failed.

## Command line

| Switch | Used by | Effect |
| --- | --- | --- |
| `--autostart` | the Run key | Starts hidden in the tray if "start minimised" is on. Does nothing if NOVER is already running. |
| `--enable-startup` | installer | Turns on "Start with Windows" for the current user, then exits. |
| `--uninstall-cleanup` | uninstaller | Removes the Run value and the notification registration, then exits. |
| `--restart-after <pid>` | language change | Waits for the old instance to exit. |

A second launch brings the running window to the front. Closing the window keeps
NOVER in the tray. Quit (from the tray menu) closes the app only; the connection
is owned by the service and stays as it is.

## Strings

All UI text is in `src/Nover.Core/Localization/Strings/{en-US,da-DK}/Resources.resw`.
XAML uses `{l:Loc Key=...}`; code uses the constants in `S.cs`. The tests check that:
- both languages have the same keys;
- every key used in XAML or code exists;
- no string makes claims the product cannot back up.
