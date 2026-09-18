@echo off
setlocal

rem Starts the OCBP Auto Mixer Windows desktop client (Compose Multiplatform).
rem Usage: double-click this file, or run it from a terminal:
rem   run-windows-client.bat

cd /d "%~dp0"

rem Uses the current user's own JDK install (no hardcoded username) - only falls
rem back to this default if JAVA_HOME isn't already set in the environment.
if "%JAVA_HOME%"=="" set "JAVA_HOME=%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"

if not exist "%JAVA_HOME%\bin\java.exe" (
    echo ERROR: JAVA_HOME is not set and no JDK was found at "%JAVA_HOME%".
    echo Set the JAVA_HOME environment variable to a valid JDK 17+ install and re-run this script.
    pause
    exit /b 1
)

echo ============================================
echo  OCBP Auto Mixer - Windows desktop client
echo ============================================
echo JAVA_HOME = %JAVA_HOME%
echo.
echo Building and launching - this window stays open while the app runs.
echo Closing the app window ends this script normally.
echo.

call gradlew.bat :composeApp:run

if errorlevel 1 (
    echo.
    echo Build or run failed - see the Gradle output above.
    pause
)

endlocal
