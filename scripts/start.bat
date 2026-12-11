@echo off
rem Starts Beacon from the folder this script is in.
rem
rem   start.bat              start (the first start runs the setup wizard)
rem   start.bat --setup      run the setup wizard again
rem
rem BEACON_MEMORY  heap size, 1G by default: enough for a few hundred players.
rem JAVA           the java command, "java" by default.
rem JAVA_OPTS      extra JVM options.

setlocal
cd /d "%~dp0"

if not defined JAVA set "JAVA=java"
if not defined BEACON_MEMORY set "BEACON_MEMORY=1G"

where "%JAVA%" >nul 2>nul
if errorlevel 1 if not exist "%JAVA%" (
    echo Java is not installed ^(or not on the PATH^). Beacon needs Java 25 or newer:
    echo   https://adoptium.net/temurin/releases/?version=25
    pause
    exit /b 1
)

set "JAVA_MAJOR="
for /f "tokens=3" %%v in ('call "%JAVA%" -version 2^>^&1 ^| findstr /i "version"') do (
    for /f "delims=." %%m in (%%v) do set "JAVA_MAJOR=%%m"
)
if defined JAVA_MAJOR if %JAVA_MAJOR% LSS 25 (
    echo Beacon needs Java 25 or newer, this is Java %JAVA_MAJOR%.
    echo Install Java 25 ^(https://adoptium.net/temurin/releases/?version=25^) or set JAVA to its java.exe.
    pause
    exit /b 1
)

if not exist Beacon.jar (
    echo Beacon.jar is not in %CD%. Put this script next to it.
    pause
    exit /b 1
)

"%JAVA%" -Xms%BEACON_MEMORY% -Xmx%BEACON_MEMORY% -XX:+UseG1GC -XX:MaxGCPauseMillis=50 -XX:+AlwaysPreTouch -XX:+ExitOnOutOfMemoryError %JAVA_OPTS% -jar Beacon.jar %*
if errorlevel 1 pause
endlocal
