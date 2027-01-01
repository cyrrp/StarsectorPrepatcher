@echo off
setlocal DisableDelayedExpansion
set "GAME=%~dp0.."
set "FIRST=%~1"
if not defined FIRST goto launch
if not "%FIRST:~0,2%"=="--" set "GAME=%~1"
:launch
set "_JAVA_OPTIONS="
set "JAVA_TOOL_OPTIONS="
set "JDK_JAVA_OPTIONS="
set "JDK=%GAME%\jdk-28+29"
if not exist "%JDK%\bin\java.exe" set "JDK=%GAME%\jdk-28+13"
if not exist "%JDK%\bin\java.exe" (
  echo Place Headless next to starsector-core or pass the game directory as the first argument.
  goto error
)
"%JDK%\bin\java.exe" -Xmx128m -cp "%~dp0WindowsHost.jar;%GAME%\starsector-core\json.jar" WindowsHost %*
if errorlevel 1 goto error
exit /b 0
:error
if "%~1"=="" pause
exit /b 1
