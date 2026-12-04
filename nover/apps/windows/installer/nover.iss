; NOVER for Windows: installer (Inno Setup 6.3 or later).
;
; Build the app and the service first (see ..\build.ps1 and ..\README.md), so that
;   ..\out\app\                 contains the published app (Nover.exe and its files)
;   ..\out\service\noverd.exe   the NOVER service
;   ..\out\service\wintun.dll   the Wintun driver library noverd loads from its own folder
; then compile:  iscc installer\nover.iss  [/DAppVersion=1.2.3]
;
; What it does:
;   * installs the app, noverd.exe and wintun.dll into {autopf}\NOVER (admin rights required);
;   * on an upgrade, closes the app and removes the old service first, so the files are not in use;
;   * runs "noverd.exe install" (registers NoverService and starts it);
;   * optionally turns on "Start with Windows" for the user who started setup;
;   * on uninstall runs "Nover.exe --uninstall-cleanup" and "noverd.exe uninstall".

#define AppName "NOVER"
#define AppExeName "Nover.exe"
#define ServiceExeName "noverd.exe"
#define OutDir AddBackslash(SourcePath) + "..\out"

#if !FileExists(OutDir + "\app\" + AppExeName)
  #error ..\out\app\Nover.exe is missing. Run ..\build.ps1 first.
#endif
#if !FileExists(OutDir + "\service\" + ServiceExeName)
  #error ..\out\service\noverd.exe is missing. Build noverd for Windows (amd64) and copy it there.
#endif
#if !FileExists(OutDir + "\service\wintun.dll")
  #error ..\out\service\wintun.dll is missing. Copy the amd64 wintun.dll from the official Wintun release there.
#endif

#ifndef AppVersion
  #define AppVersion GetVersionNumbersString(OutDir + "\app\" + AppExeName)
#endif

[Setup]
AppId={{12CAE706-4326-4799-A386-E616B18DCBAB}
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppName} {#AppVersion}
AppPublisher={#AppName}
VersionInfoVersion={#AppVersion}
VersionInfoProductName={#AppName}
VersionInfoDescription={#AppName} Setup
DefaultDirName={autopf}\{#AppName}
DisableProgramGroupPage=yes
DisableDirPage=auto
PrivilegesRequired=admin
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.17763
SetupIconFile=..\src\Nover.App\Assets\nover.ico
UninstallDisplayIcon={app}\{#AppExeName}
UninstallDisplayName={#AppName}
WizardStyle=modern
OutputDir=..\out\installer
OutputBaseFilename=NOVER-Setup-{#AppVersion}-x64
Compression=lzma2/max
SolidCompression=yes
CloseApplications=yes
RestartApplications=no
UsedUserAreasWarning=no
ShowLanguageDialog=auto

[Languages]
Name: "en"; MessagesFile: "compiler:Default.isl"
Name: "da"; MessagesFile: "compiler:Languages\Danish.isl"

[CustomMessages]
en.StartWithWindows=Start NOVER when I sign in to Windows
da.StartWithWindows=Start NOVER, når jeg logger på Windows
en.LaunchApp=Open NOVER
da.LaunchApp=Åbn NOVER
en.ServiceInstallFailed=The NOVER service could not be installed (exit code %1).%n%nThe app shows "NOVER service is not running" until it is. Run setup again, or run "noverd.exe install" from an Administrator prompt in the NOVER folder.
da.ServiceInstallFailed=NOVER-tjenesten kunne ikke installeres (afslutningskode %1).%n%nAppen viser "NOVER-tjenesten kører ikke", indtil den er installeret. Kør installationen igen, eller kør "noverd.exe install" fra en administratorprompt i NOVER-mappen.

[Tasks]
Name: "startup"; Description: "{cm:StartWithWindows}"; Flags: unchecked

[Files]
Source: "..\out\app\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "..\out\service\{#ServiceExeName}"; DestDir: "{app}"; Flags: ignoreversion
Source: "..\out\service\wintun.dll"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\{#AppName}"; Filename: "{app}\{#AppExeName}"; WorkingDir: "{app}"

[Run]
; HKCU Run value for the user who started setup (not the elevated account).
Filename: "{app}\{#AppExeName}"; Parameters: "--enable-startup"; Tasks: startup; Flags: runasoriginaluser waituntilterminated
Filename: "{app}\{#AppExeName}"; Description: "{cm:LaunchApp}"; Flags: postinstall nowait skipifsilent runasoriginaluser

[UninstallRun]
; Removes the Run value and the notification registration (for the user running the uninstaller).
Filename: "{app}\{#AppExeName}"; Parameters: "--uninstall-cleanup"; Flags: runhidden waituntilterminated; RunOnceId: "AppCleanup"
; Close the app in every session so its files can be removed.
Filename: "{sys}\taskkill.exe"; Parameters: "/F /T /IM {#AppExeName}"; Flags: runhidden waituntilterminated; RunOnceId: "CloseApp"
; Stops and removes NoverService.
Filename: "{app}\{#ServiceExeName}"; Parameters: "uninstall"; Flags: runhidden waituntilterminated; RunOnceId: "RemoveService"

[UninstallDelete]
; noverd's state and log (%ProgramData%\NOVER). Per-user app settings and logs in
; %LOCALAPPDATA%\NOVER are left alone (the uninstaller may run as another account).
Type: filesandordirs; Name: "{commonappdata}\NOVER"

[Code]
// Before files are copied: close the app and remove an existing service, so that
// Nover.exe, noverd.exe and wintun.dll are not in use. "noverd.exe install" refuses
// to run while NoverService exists, so an upgrade must remove it first. The service
// is removed with the new noverd.exe (extracted to {tmp}); it only talks to the
// service manager, so this works wherever an older version was installed.
function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  ResultCode: Integer;
begin
  Result := '';
  Exec(ExpandConstant('{sys}\taskkill.exe'), '/F /T /IM {#AppExeName}', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  ExtractTemporaryFile('{#ServiceExeName}');
  // Exit code 1 ("not installed") is expected on a first install.
  Exec(ExpandConstant('{tmp}\{#ServiceExeName}'), 'uninstall', ExpandConstant('{tmp}'), SW_HIDE, ewWaitUntilTerminated, ResultCode);
end;

// After files are copied: register and start NoverService from {app}.
procedure CurStepChanged(CurStep: TSetupStep);
var
  ResultCode: Integer;
begin
  if CurStep = ssPostInstall then
  begin
    if not Exec(ExpandConstant('{app}\{#ServiceExeName}'), 'install', ExpandConstant('{app}'), SW_HIDE, ewWaitUntilTerminated, ResultCode) then
      ResultCode := -1;
    if ResultCode <> 0 then
      SuppressibleMsgBox(FmtMessage(CustomMessage('ServiceInstallFailed'), [IntToStr(ResultCode)]), mbError, MB_OK, IDOK);
  end;
end;
