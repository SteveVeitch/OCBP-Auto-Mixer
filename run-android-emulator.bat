@echo off
setlocal

rem Starts the OCBP Auto Mixer Android client on the "ocbp_fold" emulator:
rem boots the AVD if it isn't already running, waits for boot to complete,
rem builds + installs the debug APK, then launches the app.
rem Usage: double-click this file, or run it from a terminal:
rem   run-android-emulator.bat

cd /d "%~dp0"

rem Uses the current user's own JDK/SDK installs (no hardcoded username) - only
rem falls back to these defaults if the variables aren't already set in the
rem environment.
if "%JAVA_HOME%"=="" set "JAVA_HOME=%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
if "%ANDROID_HOME%"=="" set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"

if not exist "%JAVA_HOME%\bin\java.exe" (
    echo ERROR: JAVA_HOME is not set and no JDK was found at "%JAVA_HOME%".
    echo Set the JAVA_HOME environment variable to a valid JDK 17+ install and re-run this script.
    pause
    exit /b 1
)

set "AVD_NAME=ocbp_fold"
set "ADB=%ANDROID_HOME%\platform-tools\adb.exe"
set "EMULATOR=%ANDROID_HOME%\emulator\emulator.exe"
set "LAUNCH_ACTIVITY=com.ocbpautomixer.app/.MainActivity"

rem Optional: local test-music folder mirrored onto the emulator's shared storage
rem on every run, so it survives an AVD wipe/recreate. Safe to delete this block
rem (or edit MUSIC_SRC) if this folder doesn't apply to you - it's skipped
rem cleanly if not found.
set "MUSIC_SRC=C:\Users\steve\Music\Turno - BONUS LEVELS FINALS\MP3\OCBP Auto Mixer Files"
set "MUSIC_DEST=/sdcard/Music/OCBP Auto Mixer Files/"

echo ============================================
echo  OCBP Auto Mixer - Android client (%AVD_NAME%)
echo ============================================
echo ANDROID_HOME = %ANDROID_HOME%
echo.

if not exist "%ADB%" (
    echo ERROR: adb.exe not found at "%ADB%" - check ANDROID_HOME.
    pause
    exit /b 1
)
if not exist "%EMULATOR%" (
    echo ERROR: emulator.exe not found at "%EMULATOR%" - check ANDROID_HOME.
    pause
    exit /b 1
)

echo Checking for a running emulator...
"%ADB%" devices | findstr /R "^emulator-" >nul
if not errorlevel 1 goto emulatorready

echo No emulator detected - starting %AVD_NAME% ...
start "OCBP Fold Emulator" "%EMULATOR%" -avd %AVD_NAME%

echo Waiting for the emulator to be visible to adb...
"%ADB%" wait-for-device

echo Waiting for boot to complete - this can take a minute or two on first boot...
:waitboot
"%ADB%" shell getprop sys.boot_completed 2>nul | findstr /X "1" >nul
if errorlevel 1 (
    timeout /t 3 /nobreak >nul
    goto waitboot
)
echo Emulator booted.
goto buildandinstall

:emulatorready
echo An emulator is already running - skipping boot.

:buildandinstall
echo.
if exist "%MUSIC_SRC%" (
    echo Syncing test MP3s to the emulator's shared storage...
    "%ADB%" push "%MUSIC_SRC%\." "%MUSIC_DEST%"
) else (
    echo Note: test MP3 folder not found, skipping music sync:
    echo   %MUSIC_SRC%
)

echo.
echo Building and installing the debug APK...
call gradlew.bat :composeApp:installDebug
if errorlevel 1 (
    echo.
    echo Build or install failed - see the Gradle output above.
    pause
    exit /b 1
)

echo.
echo Launching OCBP Auto Mixer on the emulator...
"%ADB%" shell am start -n %LAUNCH_ACTIVITY%

echo.
echo Done. The app should now be running on %AVD_NAME%.
endlocal
