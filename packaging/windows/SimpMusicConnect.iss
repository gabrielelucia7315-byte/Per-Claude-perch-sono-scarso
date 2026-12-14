; Installer for SimpMusic Connect (Windows). Built by .github/workflows/connect-build.yml with Inno Setup:
;   iscc /DAppVersion=2.8.0.123 /DSourceDir=<createDistributable app folder> SimpMusicConnect.iss
; Per-user install (no admin prompt), beside the official SimpMusic, which it never touches.

#ifndef AppVersion
  #define AppVersion "0.0.0"
#endif
#ifndef SourceDir
  #define SourceDir "..\..\desktopApp\build\compose\binaries\main\app\SimpMusicConnect"
#endif

[Setup]
AppId={{6E0B7C1E-5A3F-4C8B-9B2E-3D2C51C0A7F4}
AppName=SimpMusic Connect
AppVersion={#AppVersion}
AppPublisher=SimpMusic Connect (fork)
DefaultDirName={localappdata}\Programs\SimpMusicConnect
DefaultGroupName=SimpMusic Connect
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
OutputBaseFilename=SimpMusicConnect-setup
OutputDir=.
SetupIconFile=..\..\composeApp\icon\circle_app_icon.ico
UninstallDisplayIcon={app}\SimpMusicConnect.exe
Compression=lzma2/max
SolidCompression=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
WizardStyle=modern
CloseApplications=yes

[Languages]
Name: "italian"; MessagesFile: "compiler:Languages\Italian.isl"
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[Files]
Source: "{#SourceDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[InstallDelete]
; An update replaces the whole runtime and app jars, so stale ones never linger.
Type: filesandordirs; Name: "{app}\app"
Type: filesandordirs; Name: "{app}\runtime"

[Icons]
Name: "{group}\SimpMusic Connect"; Filename: "{app}\SimpMusicConnect.exe"
Name: "{group}\{cm:UninstallProgram,SimpMusic Connect}"; Filename: "{uninstallexe}"
Name: "{userdesktop}\SimpMusic Connect"; Filename: "{app}\SimpMusicConnect.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\SimpMusicConnect.exe"; Description: "{cm:LaunchProgram,SimpMusic Connect}"; Flags: nowait postinstall skipifsilent
