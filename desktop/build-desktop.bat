@echo off
setlocal
cd /d "%~dp0.."
call android\gradlew.bat -p desktop installDist --no-daemon
if errorlevel 1 (
    echo Build failed.
    pause
    exit /b 1
)
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0shell\build-shell.ps1"
if errorlevel 1 (
    echo Shell build failed.
    pause
    exit /b 1
)
echo Build succeeded! Run desktop\launch-xmpro.vbs to start XMPro silently.
