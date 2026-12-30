@echo off
rem Test Automation Assistant web page. "gui.cmd" starts it (close this window to stop it); "gui.cmd stop" ends one
rem started by the control panel. Options after the name go to AgentGui, for example: gui.cmd --port 8766
cd /d "%~dp0\..\.."
if /i "%~1"=="stop" (
    powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { $_.CommandLine -match 'AgentGui\.java' } | ForEach-Object { Stop-Process -Id $_.ProcessId }"
    exit /b
)
if not exist target\lib (
    echo target\classes or target\lib is missing. Build the project first.
    exit /b 1
)
set JAVA_BIN=java
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set JAVA_BIN=%JAVA_HOME%\bin\java
"%JAVA_BIN%" -cp "target\classes;src\test\resources;target\lib\*" tools\assistant\AgentGui.java --open %*
