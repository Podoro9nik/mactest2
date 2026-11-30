Unicode true
ManifestDPIAware true
RequestExecutionLevel user
SetCompressor /SOLID lzma
SetCompressorDictSize 64
!include "MUI2.nsh"
!include "LogicLib.nsh"
!include "x64.nsh"
!ifndef APP_ROOT
  !error "APP_ROOT must name the shared assets directory."
!endif
!ifndef EXE_PATH
  !error "EXE_PATH must name the built executable."
!endif
!ifndef OUTPUT_PATH
  !error "OUTPUT_PATH must name the installer output."
!endif
!ifndef APP_VERSION
  !error "APP_VERSION must match the application package version."
!endif

!define APP_NAME "Chiikawizator"
; Keep the 4.0 registry identity so upgrades replace the existing installation.
!define APP_REG "Software\ChiikawizatorRune"
!define UNINSTALL_REG "Software\Microsoft\Windows\CurrentVersion\Uninstall\ChiikawizatorRune"
Name "${APP_NAME}"
OutFile "${OUTPUT_PATH}"
InstallDir "$LOCALAPPDATA\Programs\Chiikawizator"
InstallDirRegKey HKCU "${APP_REG}" "InstallDir"
Icon "${APP_ROOT}\assets\icons\icon.ico"
UninstallIcon "${APP_ROOT}\assets\icons\icon.ico"
VIProductVersion "${APP_VERSION}.0"
VIAddVersionKey /LANG=1033 "ProductName" "${APP_NAME}"
VIAddVersionKey /LANG=1033 "FileDescription" "Chiikawizator installer"
VIAddVersionKey /LANG=1033 "FileVersion" "${APP_VERSION}"
VIAddVersionKey /LANG=1033 "ProductVersion" "${APP_VERSION}"
VIAddVersionKey /LANG=1033 "LegalCopyright" "Chiikawizator contributors"

!define MUI_ICON "${APP_ROOT}\assets\icons\icon.ico"
!define MUI_UNICON "${APP_ROOT}\assets\icons\icon.ico"
!define MUI_ABORTWARNING
!define MUI_FINISHPAGE_RUN "$INSTDIR\chiikawizator.exe"
!define MUI_FINISHPAGE_RUN_NOTCHECKED
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_UNPAGE_FINISH
!insertmacro MUI_LANGUAGE "English"
SetFont /LANG=${LANG_ENGLISH} "Chiikawa Kawaii" 10
LangString X64Required ${LANG_ENGLISH} "This application requires 64-bit Windows."

Function .onInit
    SetShellVarContext current
    InitPluginsDir
    File /oname=$PLUGINSDIR\Chiikawa.ttf "${APP_ROOT}\assets\fonts\ChiikawaKawaii-Regular.ttf"
    File /oname=$PLUGINSDIR\ChiikawaJP.ttf "${APP_ROOT}\assets\fonts\ChiikawaKawaiiJP-Regular.ttf"
    System::Call 'gdi32::AddFontResourceExW(w "$PLUGINSDIR\Chiikawa.ttf", i 0x10, p 0) i .r0'
    System::Call 'gdi32::AddFontResourceExW(w "$PLUGINSDIR\ChiikawaJP.ttf", i 0x10, p 0) i .r0'
    StrCpy $LANGUAGE ${LANG_ENGLISH}
    ${IfNot} ${RunningX64}
        Abort "$(X64Required)"
    ${EndIf}
FunctionEnd

Section "WebView2 runtime"
    SetRegView 64
    ReadRegStr $0 HKLM "SOFTWARE\WOW6432Node\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}" "pv"
    ${If} $0 == ""
        ReadRegStr $0 HKCU "SOFTWARE\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}" "pv"
    ${EndIf}
    ${If} $0 == ""
    ${OrIf} $0 == "0.0.0.0"
        DetailPrint "Installing Microsoft Edge WebView2 Runtime..."
        File /oname=$PLUGINSDIR\WebView2Setup.exe "${WEBVIEW2_BOOTSTRAPPER}"
        ExecWait '"$PLUGINSDIR\WebView2Setup.exe" /silent /install' $1
        ${If} $1 != 0
        ${AndIf} $1 != 3010
            MessageBox MB_ICONSTOP "WebView2 installation failed. Connect to the internet and run this installer again."
            Abort
        ${EndIf}
    ${EndIf}
    SetRegView 32
SectionEnd
Section "Application" SEC_APP
    SetShellVarContext current
    SetOutPath "$INSTDIR"
    File /oname=chiikawizator.exe "${EXE_PATH}"
    ; Remove only known 4.0 executable/shortcuts, retaining the user's drawings.
    Delete "$INSTDIR\chiikawizator-rune.exe"
    Delete "$DESKTOP\Chiikawizator Rune.lnk"
    Delete "$SMPROGRAMS\Chiikawizator Rune\Chiikawizator Rune.lnk"
    Delete "$SMPROGRAMS\Chiikawizator Rune\Uninstall.lnk"
    RMDir "$SMPROGRAMS\Chiikawizator Rune"
    SetOutPath "$INSTDIR\resources"
    File /oname=icon.ico "${APP_ROOT}\assets\icons\icon.ico"
    File /oname=ANIMEJS-LICENSE.txt "${NATIVE_ROOT}\ui\vendor\ANIMEJS-LICENSE.txt"
    File "${NATIVE_ROOT}\desktop\licenses\TAURI-LICENSE.txt"
    File "${APP_ROOT}\assets\fonts\OFL-Yomogi.txt"
    File /oname=FONT-NOTICE.md "${APP_ROOT}\assets\fonts\NOTICE.md"
    File "${APP_ROOT}\assets\fonts\ChiikawaKawaii-Regular.ttf"
    File "${APP_ROOT}\assets\fonts\ChiikawaKawaiiJP-Regular.ttf"
    SetOutPath "$INSTDIR"
    WriteUninstaller "$INSTDIR\Uninstall.exe"
    CreateDirectory "$SMPROGRAMS\${APP_NAME}"
    CreateShortcut "$SMPROGRAMS\${APP_NAME}\${APP_NAME}.lnk" "$INSTDIR\chiikawizator.exe" "" "$INSTDIR\resources\icon.ico"
    CreateShortcut "$SMPROGRAMS\${APP_NAME}\Uninstall.lnk" "$INSTDIR\Uninstall.exe"
    CreateShortcut "$DESKTOP\${APP_NAME}.lnk" "$INSTDIR\chiikawizator.exe" "" "$INSTDIR\resources\icon.ico"
    WriteRegStr HKCU "${APP_REG}" "InstallDir" "$INSTDIR"
    WriteRegStr HKCU "${UNINSTALL_REG}" "DisplayName" "${APP_NAME}"
    WriteRegStr HKCU "${UNINSTALL_REG}" "DisplayVersion" "${APP_VERSION}"
    WriteRegStr HKCU "${UNINSTALL_REG}" "InstallLocation" "$INSTDIR"
    WriteRegStr HKCU "${UNINSTALL_REG}" "DisplayIcon" "$INSTDIR\resources\icon.ico"
    WriteRegStr HKCU "${UNINSTALL_REG}" "UninstallString" '$\"$INSTDIR\Uninstall.exe$\"'
    WriteRegStr HKCU "${UNINSTALL_REG}" "QuietUninstallString" '$\"$INSTDIR\Uninstall.exe$\" /S'
    WriteRegDWORD HKCU "${UNINSTALL_REG}" "NoModify" 1
    WriteRegDWORD HKCU "${UNINSTALL_REG}" "NoRepair" 1
SectionEnd

Function un.onInit
    SetShellVarContext current
    InitPluginsDir
    CopyFiles /SILENT "$INSTDIR\resources\ChiikawaKawaii-Regular.ttf" "$PLUGINSDIR\Chiikawa.ttf"
    CopyFiles /SILENT "$INSTDIR\resources\ChiikawaKawaiiJP-Regular.ttf" "$PLUGINSDIR\ChiikawaJP.ttf"
    System::Call 'gdi32::AddFontResourceExW(w "$PLUGINSDIR\Chiikawa.ttf", i 0x10, p 0) i .r0'
    System::Call 'gdi32::AddFontResourceExW(w "$PLUGINSDIR\ChiikawaJP.ttf", i 0x10, p 0) i .r0'
    StrCpy $LANGUAGE ${LANG_ENGLISH}
FunctionEnd

Section "Uninstall"
    SetShellVarContext current
    Delete "$DESKTOP\${APP_NAME}.lnk"
    Delete "$SMPROGRAMS\${APP_NAME}\${APP_NAME}.lnk"
    Delete "$SMPROGRAMS\${APP_NAME}\Uninstall.lnk"
    RMDir "$SMPROGRAMS\${APP_NAME}"
    Delete "$INSTDIR\chiikawizator.exe"
    Delete "$INSTDIR\resources\icon.ico"
    Delete "$INSTDIR\resources\RUNE-LICENSE.txt"
    Delete "$INSTDIR\resources\ANIMEJS-LICENSE.txt"
    Delete "$INSTDIR\resources\TAURI-LICENSE.txt"
    Delete "$INSTDIR\resources\OFL-Yomogi.txt"
    Delete "$INSTDIR\resources\FONT-NOTICE.md"
    Delete "$INSTDIR\resources\ChiikawaKawaii-Regular.ttf"
    Delete "$INSTDIR\resources\ChiikawaKawaiiJP-Regular.ttf"
    RMDir "$INSTDIR\resources"
    Delete "$INSTDIR\Uninstall.exe"
    RMDir "$INSTDIR"
    DeleteRegKey HKCU "${UNINSTALL_REG}"
    DeleteRegKey HKCU "${APP_REG}"
SectionEnd


