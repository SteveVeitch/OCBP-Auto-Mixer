@echo off
setlocal
if not defined JAVA_HOME set "JAVA_HOME=C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
call gradlew.bat :composeApp:createDistributable :composeApp:assembleDebug %*
if errorlevel 1 (
    echo.
    echo Build failed. If :composeApp:createDistributable failed to delete files, close the running
    echo OCBP Auto Mixer app first ^(it locks the distributable^) and re-run.
    exit /b 1
)
echo.
echo Windows app: composeApp\build\compose\binaries\main\app\OCBPAutoMixer (OCBPAutoMixer.exe)
echo Android APK: composeApp\build\outputs\apk\debug\composeApp-debug.apk
echo Release builds: make-release.bat (dist\ artifacts + draft GitHub release)
endlocal