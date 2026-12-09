; Melody desktop client — Windows installer.
;
; Built with NSIS 3 from Linux or Windows:
;   makensis -DVERSION=1.0.0 -DPRODUCT_VERSION=1.0.0.0 \
;            -DAPP_DIR=build/app -DOUT_FILE=out/Melody-Setup-1.0.0.exe installer.nsi
;
; The payload is a plain Electron runtime directory with resources/app inside
; it, i.e. exactly what build.sh produces. Installing over an older build is
; supported: the previous Melody.exe is terminated before the files are
; replaced, and the user's profile in %APPDATA%\Melody is left untouched.

Unicode true
!include "MUI2.nsh"
!include "LogicLib.nsh"
!include "FileFunc.nsh"

!ifndef VERSION
  !define VERSION "1.0.0"
!endif
!ifndef PRODUCT_VERSION
  !define PRODUCT_VERSION "1.0.0.0"
!endif
!ifndef APP_DIR
  !define APP_DIR "build/app"
!endif
!ifndef OUT_FILE
  !define OUT_FILE "out/Melody-Setup-${VERSION}.exe"
!endif

!define APP_KEY "Software\Melody"
!define UNINST_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\Melody"

Name "Melody"
Caption "Melody ${VERSION} 安装程序"
OutFile "${OUT_FILE}"
InstallDir "$PROGRAMFILES32\Melody"
InstallDirRegKey HKLM "${APP_KEY}" "InstallDir"
RequestExecutionLevel admin
SetCompressor /SOLID lzma
SetCompressorDictSize 64
BrandingText "Melody ${VERSION}"
ShowInstDetails show
ShowUninstDetails show

VIProductVersion "${PRODUCT_VERSION}"
VIAddVersionKey /LANG=2052 "ProductName" "Melody"
VIAddVersionKey /LANG=2052 "FileDescription" "Melody 桌面客户端安装程序"
VIAddVersionKey /LANG=2052 "CompanyName" "zengsiyuan"
VIAddVersionKey /LANG=2052 "LegalCopyright" "MIT License"
VIAddVersionKey /LANG=2052 "FileVersion" "${PRODUCT_VERSION}"
VIAddVersionKey /LANG=2052 "ProductVersion" "${VERSION}"

!define MUI_ABORTWARNING
!define MUI_ICON "${APP_DIR}/resources/app/ui/icon.ico"
!define MUI_UNICON "${APP_DIR}/resources/app/ui/icon.ico"
!define MUI_WELCOMEPAGE_TITLE "安装 Melody ${VERSION}"
!define MUI_WELCOMEPAGE_TEXT "Melody 是一个自建音乐云盘的桌面客户端。$\r$\n$\r$\n安装到本机后，可以播放服务器上的曲库、上传本地音乐、兑换卡密。$\r$\n$\r$\n点「下一步」继续。"
!define MUI_FINISHPAGE_RUN "$INSTDIR\Melody.exe"
!define MUI_FINISHPAGE_RUN_TEXT "立即运行 Melody"
!define MUI_FINISHPAGE_LINK "项目主页"
!define MUI_FINISHPAGE_LINK_LOCATION "https://github.com/zengsiyuan1027/melody-cloud"

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH

!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES

!insertmacro MUI_LANGUAGE "SimpChinese"

Function .onInit
  ; A silent install is what the in-app updater would use; it must never show
  ; a modal box, so nothing here prompts.
  ${IfNot} ${Silent}
    ReadRegStr $0 HKLM "${APP_KEY}" "InstallDir"
    ${If} $0 != ""
      ; Upgrading: default to where the previous build lives.
      StrCpy $INSTDIR $0
    ${EndIf}
  ${EndIf}
FunctionEnd

Section "Melody" SecMain
  SectionIn RO

  ; Replacing a running exe fails with a sharing violation. This is a no-op
  ; when the app is already closed, which is the normal upgrade path.
  nsExec::Exec 'taskkill /IM Melody.exe /F'
  Pop $0
  Sleep 700

  SetOutPath "$INSTDIR"
  File /r "${APP_DIR}/*.*"

  WriteUninstaller "$INSTDIR\Uninstall.exe"

  ; Shortcuts. The desktop one is skipped when the user unticks it on the
  ; finish page of a future build; today it is always created.
  CreateDirectory "$SMPROGRAMS"
  CreateShortcut "$SMPROGRAMS\Melody.lnk" "$INSTDIR\Melody.exe" "" \
                 "$INSTDIR\Melody.exe" 0
  CreateShortcut "$DESKTOP\Melody.lnk" "$INSTDIR\Melody.exe" "" \
                 "$INSTDIR\Melody.exe" 0

  WriteRegStr HKLM "${APP_KEY}" "InstallDir" "$INSTDIR"
  WriteRegStr HKLM "${APP_KEY}" "Version" "${VERSION}"

  WriteRegStr HKLM "${UNINST_KEY}" "DisplayName" "Melody"
  WriteRegStr HKLM "${UNINST_KEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKLM "${UNINST_KEY}" "Publisher" "zengsiyuan"
  WriteRegStr HKLM "${UNINST_KEY}" "DisplayIcon" "$INSTDIR\Melody.exe"
  WriteRegStr HKLM "${UNINST_KEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKLM "${UNINST_KEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegStr HKLM "${UNINST_KEY}" "QuietUninstallString" '"$INSTDIR\Uninstall.exe" /S'
  WriteRegDWORD HKLM "${UNINST_KEY}" "NoModify" 1
  WriteRegDWORD HKLM "${UNINST_KEY}" "NoRepair" 1

  ${GetSize} "$INSTDIR" "/S=0K" $0 $1 $2
  IntFmt $0 "0x%08X" $0
  WriteRegDWORD HKLM "${UNINST_KEY}" "EstimatedSize" "$0"
SectionEnd

Section "Uninstall"
  nsExec::Exec 'taskkill /IM Melody.exe /F'
  Pop $0
  Sleep 700

  Delete "$SMPROGRAMS\Melody.lnk"
  Delete "$DESKTOP\Melody.lnk"
  RMDir /r "$INSTDIR"

  DeleteRegKey HKLM "${UNINST_KEY}"
  DeleteRegKey HKLM "${APP_KEY}"

  ; The profile holds the saved server address and session token. Ask before
  ; deleting it, but never block a silent uninstall.
  ${IfNot} ${Silent}
    MessageBox MB_YESNO|MB_ICONQUESTION \
      "是否同时删除本机保存的账号与缓存（%APPDATA%\Melody）？$\r$\n$\r$\n选「否」则保留，下次安装可直接登录。" \
      IDNO keep
    RMDir /r "$APPDATA\Melody"
    keep:
  ${EndIf}
SectionEnd
