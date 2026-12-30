@echo off
rem Run a task with nobody at the keyboard. Options and exit codes: see run-unattended.sh.
set "START_DIR=%CD%"
cd /d "%~dp0\..\.."
if not exist target\lib (
    echo NOT READY: target\classes or target\lib is missing. Build the project first. 1>&2
    exit /b 4
)
set JAVA_BIN=java
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set JAVA_BIN=%JAVA_HOME%\bin\java
"%JAVA_BIN%" -cp "target\classes;src\test\resources;target\lib\*" tools\assistant\Unattended.java %*
