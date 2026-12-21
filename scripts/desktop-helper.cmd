@echo off
rem Desktop helper CLI for agents and people: screenshot, crop, find, click, type, key, info.
rem Usage: scripts\desktop-helper.cmd <command> [options]    (run "scripts\desktop-helper.cmd help")
setlocal
cd /d "%~dp0.."

if exist target\lib if exist target\classes goto run
call mvnw.cmd -q -B -DskipTests test-compile 1>&2
if errorlevel 1 exit /b %errorlevel%

:run
set "JAVA_BIN=java"
if defined JAVA_HOME set "JAVA_BIN=%JAVA_HOME%\bin\java"
"%JAVA_BIN%" -cp "target\classes;target\test-classes;target\lib\*" com.centroid.testautomation.core.forms.DesktopAgentHelper %*
exit /b %errorlevel%
