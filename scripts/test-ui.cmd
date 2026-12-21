@echo off
rem Starts the local GUI (opens in your browser). Close this window to stop it.
cd /d "%~dp0\.."
call mvnw.cmd -q test-compile dependency:build-classpath -Dmdep.outputFile=target\ui.cp || exit /b 1
set /p CP=<target\ui.cp
set JAVA_BIN=java
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set JAVA_BIN=%JAVA_HOME%\bin\java
"%JAVA_BIN%" -Dlogback.configurationFile=src/main/resources/ui/logback-ui.xml -cp "target\classes;target\test-classes;%CP%" com.centroid.testautomation.ui.UiMain %*
