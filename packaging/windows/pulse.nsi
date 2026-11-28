; Pulse — Windows installer, built with NSIS.
;
; packaging/windows/build-exe.sh stages the payload (pulse.jar, pulse.cmd, the
; bundled Temurin runtime, this script) into one directory, writes
; pulse-flags.nsh (HAVE_ICON / HAVE_JAVAW — NSIS 3.10 has no !ifexist, so the
; build decides what exists), and runs makensis there, so every relative path
; below resolves against the staging folder. makensis runs on Linux, macOS and
; Windows — no Windows host needed.
;
; Per-user install (no admin), Modern UI, optional desktop shortcut, registered
; in Installed Apps, with an uninstaller. Unsigned in v1.1.0: SmartScreen shows
; "More info -> Run anyway" until a code-signing certificate exists.

!ifndef PULSE_VERSION
  !define PULSE_VERSION "1.1.0"
!endif

!include "pulse-flags.nsh"

; MUI reads MUI_ICON when MUI2.nsh is included, so it must be set first.
!ifdef HAVE_ICON
  !define MUI_ICON "pulse.ico"
  !define MUI_UNICON "pulse.ico"
!endif

!include "MUI2.nsh"

Unicode true
SetCompressor zlib
ManifestDPIAware true

Name "Pulse ${PULSE_VERSION}"
OutFile "Pulse-${PULSE_VERSION}-windows-x64.exe"
InstallDir "$LOCALAPPDATA\Pulse"
InstallDirRegKey HKCU "Software\Pulse" "InstallDir"
RequestExecutionLevel user
ShowInstDetails nevershow

VIProductVersion "${PULSE_VERSION}.0"
VIAddVersionKey /LANG=0 "ProductName" "Pulse"
VIAddVersionKey /LANG=0 "FileDescription" "Pulse — hardware inspector and real-time system monitor"
VIAddVersionKey /LANG=0 "ProductVersion" "${PULSE_VERSION}"
VIAddVersionKey /LANG=0 "FileVersion" "${PULSE_VERSION}.0"
VIAddVersionKey /LANG=0 "CompanyName" "Pulse maintainers"
VIAddVersionKey /LANG=0 "LegalCopyright" "MIT licensed — Pulse maintainers"

!define MUI_WELCOMEPAGE_TITLE "Install Pulse ${PULSE_VERSION}"
!define MUI_WELCOMEPAGE_TEXT "Pulse inspects this machine's hardware and monitors CPU, memory, disk, network and GPU in real time, with local history.$\r$\n$\r$\nThis build is unsigned, so Windows SmartScreen will offer 'More info' and then 'Run anyway' on first launch.$\r$\n$\r$\nInstalled per user — no administrator rights required."
!define MUI_FINISHPAGE_TEXT "Pulse was installed to:$\r$\n$INSTDIR$\r$\n$\r$\nPulse stores its history locally in .local\share\pulse under your home folder by default."
!define MUI_ABORTWARNING

!ifdef HAVE_JAVAW
  !define MUI_FINISHPAGE_RUN "$INSTDIR\runtime\bin\javaw.exe"
  ; MUI splices this into Exec "$\"…$\" ${PARAMS}", so quotes inside must be
  ; $\" escapes — raw " would terminate NSIS's own string literal.
  !define MUI_FINISHPAGE_RUN_PARAMETERS '-Xmx512m -Dfile.encoding=UTF-8 -jar $\"$INSTDIR\pulse.jar$\"'
!else
  !define MUI_FINISHPAGE_RUN "$INSTDIR\pulse.cmd"
!endif

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

; Where an icon lives once installed, or "" to let the shell pick its own.
!ifdef HAVE_ICON
  !define ICON_FILE "$INSTDIR\pulse.ico"
!else
  !define ICON_FILE ""
!endif

; Start-menu entries, with the console variant only when a bundled runtime
; provides java.exe (javaw.exe runs without a console window).
!macro PulseStartMenuShortcuts
  CreateDirectory "$SMPROGRAMS\Pulse"
  !ifdef HAVE_JAVAW
    CreateShortCut "$SMPROGRAMS\Pulse\Pulse.lnk" "$INSTDIR\runtime\bin\javaw.exe" '-Xmx512m -Dfile.encoding=UTF-8 -jar "$INSTDIR\pulse.jar"' "${ICON_FILE}" 0
    CreateShortCut "$SMPROGRAMS\Pulse\Pulse (console).lnk" "$INSTDIR\runtime\bin\java.exe" '-Xmx512m -Dfile.encoding=UTF-8 -jar "$INSTDIR\pulse.jar"' "${ICON_FILE}" 0
  !else
    CreateShortCut "$SMPROGRAMS\Pulse\Pulse.lnk" "$INSTDIR\pulse.cmd" "" "${ICON_FILE}" 0
  !endif
!macroend

Section "Pulse (required)" SecMain
  SectionIn RO
  SetOutPath $INSTDIR
  File pulse.jar
  File pulse.cmd
  File LICENSE
  File README.md
  !ifdef HAVE_ICON
    File pulse.ico
  !endif
  !ifdef HAVE_JAVAW
    SetOutPath $INSTDIR\runtime
    File /r "runtime\*.*"
    SetOutPath $INSTDIR
  !endif

  WriteUninstaller "$INSTDIR\Uninstall.exe"
  WriteRegStr HKCU "Software\Pulse" "InstallDir" "$INSTDIR"
  !insertmacro PulseStartMenuShortcuts

  ; Appears in Settings > Installed apps (per-user uninstall hive).
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\Pulse" "DisplayName" "Pulse ${PULSE_VERSION}"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\Pulse" "DisplayVersion" "${PULSE_VERSION}"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\Pulse" "Publisher" "Pulse maintainers"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\Pulse" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\Pulse" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  !ifdef HAVE_ICON
    WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\Pulse" "DisplayIcon" "$INSTDIR\pulse.ico"
  !else
    WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\Pulse" "DisplayIcon" "$INSTDIR\pulse.jar"
  !endif
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\Pulse" "NoModify" 1
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\Pulse" "NoRepair" 1
SectionEnd

Section "Desktop shortcut" SecDesktop
  !ifdef HAVE_JAVAW
    CreateShortCut "$DESKTOP\Pulse.lnk" "$INSTDIR\runtime\bin\javaw.exe" '-Xmx512m -Dfile.encoding=UTF-8 -jar "$INSTDIR\pulse.jar"' "${ICON_FILE}" 0
  !else
    CreateShortCut "$DESKTOP\Pulse.lnk" "$INSTDIR\pulse.cmd" "" "${ICON_FILE}" 0
  !endif
SectionEnd

Section "Uninstall"
  Delete "$INSTDIR\pulse.jar"
  Delete "$INSTDIR\pulse.cmd"
  Delete "$INSTDIR\LICENSE"
  Delete "$INSTDIR\README.md"
  Delete "$INSTDIR\pulse.ico"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir /r "$INSTDIR\runtime"
  RMDir "$INSTDIR" ; only removes it when empty — user files are never deleted
  Delete "$SMPROGRAMS\Pulse\Pulse.lnk"
  Delete "$SMPROGRAMS\Pulse\Pulse (console).lnk"
  RMDir "$SMPROGRAMS\Pulse"
  Delete "$DESKTOP\Pulse.lnk"
  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\Pulse"
  DeleteRegKey HKCU "Software\Pulse"
SectionEnd
