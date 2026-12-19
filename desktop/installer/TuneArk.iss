; TuneArk Windows x64 Setup Script (Inno Setup 6)
; Features: Russian/English wizard, auto-close running TuneArk (no reboot),
; clean migration from legacy MSI, Desktop shortcut checkbox, Clean Install checkbox,
; and Launch TuneArk checkbox on Finish page.

#ifndef MyAppVersion
  #define MyAppVersion "1.7.1"
#endif

#ifndef SourceDir
  #define SourceDir "..\build\compose\binaries\main\app\TuneArk"
#endif

#ifndef OutputDir
  #define OutputDir "..\build\installer"
#endif

[Setup]
AppId={{8D3E4F1A-6A12-49D0-94C3-5F20B7C21090}
AppName=TuneArk
AppVersion={#MyAppVersion}
AppVerName=TuneArk {#MyAppVersion}
AppPublisher=TuneArk
AppPublisherURL=https://github.com/xardlin/TuneArk
AppSupportURL=https://github.com/xardlin/TuneArk/issues
DefaultDirName={autopf}\TuneArk
DefaultGroupName=TuneArk
DisableProgramGroupPage=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=admin
OutputDir={#OutputDir}
OutputBaseFilename=TuneArk-Windows-x64-Setup
Compression=lzma2/normal
SolidCompression=yes
WizardStyle=modern
CloseApplications=force
CloseApplicationsFilter=*.exe,*.dll
RestartApplications=no
RestartIfNeededByRun=no
SetupIconFile=..\src\main\resources\icons\tuneark.ico
UninstallDisplayIcon={app}\TuneArk.exe

[Languages]
Name: "russian"; MessagesFile: "compiler:Languages\Russian.isl"
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"; Flags: checkedonce
Name: "cleaninstall"; Description: "Чистая установка (сбросить старые настройки, кеш и базу TuneArk)"; GroupDescription: "Дополнительные параметры:"; Flags: unchecked

[Files]
Source: "{#SourceDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\TuneArk"; Filename: "{app}\TuneArk.exe"
Name: "{group}\Удалить TuneArk"; Filename: "{uninstallexe}"
Name: "{autodesktop}\TuneArk"; Filename: "{app}\TuneArk.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\TuneArk.exe"; Description: "{cm:LaunchProgram,TuneArk}"; Flags: nowait postinstall skipifsilent

[Code]
procedure CloseRunningTuneArk();
var
  ResultCode: Integer;
begin
  // Force-close running TuneArk and child helpers (e.g. SMTC) so DLLs/JARs are unlocked before MSI uninstall or file copy
  Exec('taskkill.exe', '/IM TuneArk.exe /T /F', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Sleep(1000);
end;

function UninstallLegacyMsiIfPresent(): String;
var
  Names: TArrayOfString;
  I: Integer;
  SubKey, DispName: String;
  IsMsi: Cardinal;
  ResultCode: Integer;
begin
  Result := '';
  if RegGetSubkeyNames(HKLM, 'SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall', Names) then
  begin
    for I := 0 to GetArrayLength(Names) - 1 do
    begin
      SubKey := 'SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\' + Names[I];
      if RegQueryStringValue(HKLM, SubKey, 'DisplayName', DispName) and (DispName = 'TuneArk') then
      begin
        if RegQueryDWordValue(HKLM, SubKey, 'WindowsInstaller', IsMsi) and (IsMsi = 1) then
        begin
          if (not Exec('msiexec.exe', '/x ' + Names[I] + ' /qn /norestart REBOOT=ReallySuppress', '', SW_HIDE, ewWaitUntilTerminated, ResultCode)) or
             ((ResultCode <> 0) and (ResultCode <> 1605) and (ResultCode <> 3010)) then
          begin
            Result := 'Не удалось удалить старую MSI-версию TuneArk (код ' + IntToStr(ResultCode) + '). Закройте другие установщики Windows и повторите попытку.';
            Exit;
          end;
          if ResultCode = 3010 then
            Log('Legacy MSI uninstall returned 3010 (reboot suppressed); continuing in-place install.');
        end;
      end;
    end;
  end;
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  ResultCode: Integer;
  MsiErr: String;
begin
  Result := '';
  NeedsRestart := False;
  CloseRunningTuneArk();
  MsiErr := UninstallLegacyMsiIfPresent();
  if MsiErr <> '' then
  begin
    Result := MsiErr;
    Exit;
  end;
  if WizardIsTaskSelected('cleaninstall') then
  begin
    // Run as the initiating (non-elevated) user so %APPDATA%\TuneArk always targets their own profile
    if (not ExecAsOriginalUser(
      ExpandConstant('{cmd}'),
      '/C if exist "%APPDATA%\TuneArk" rmdir /S /Q "%APPDATA%\TuneArk"',
      '',
      SW_HIDE,
      ewWaitUntilTerminated,
      ResultCode
    )) or (ResultCode <> 0) then
    begin
      Result := 'Не удалось очистить папку данных %APPDATA%\TuneArk (код ' + IntToStr(ResultCode) + '). Закройте файлы в этой папке и повторите установку.';
      Exit;
    end;
  end;
end;

function InitializeUninstall(): Boolean;
begin
  CloseRunningTuneArk();
  Result := True;
end;
