@echo off
rem JIDE Windows build entry. All logic lives in build.py; this file only forwards,
rem so the build does not depend on PowerShell (this machine blocks .ps1 scripts).
rem Usage: build.cmd [--clean] [--java-core-jdk PATH] [--java-extras-jdk PATH]
rem
rem Keep this file pure ASCII: cmd.exe reads .cmd with the console code page, not
rem UTF-8, so non-ASCII characters here break the parser.
setlocal
rem build.py and build-apk.py print UTF-8; align the console page with them.
chcp 65001 >nul
python "%~dp0build.py" %*
set "JIDE_STATUS=%ERRORLEVEL%"
rem Explorer double-click starts a temporary console that closes on exit, so the
rem result would vanish. cmdcmdline carries the full script path only in that case;
rem wait for a key press so the output stays readable. Set JIDE_NO_PAUSE=1 to skip.
if not defined JIDE_NO_PAUSE (
    echo "%cmdcmdline%" | findstr /i /c:"%~f0" >nul
    if not errorlevel 1 (
        echo Done. Exit code: %JIDE_STATUS%. Artifact: dist\jide.apk
        pause
    )
)
exit /b %JIDE_STATUS%
