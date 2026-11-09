@echo off
setlocal
rem OCBP Auto Mixer release builder + GitHub draft-release publisher.
rem Usage:  make-release.bat <version> [--skip-tests]
rem   <version>      e.g. 1.0.0 - must match app.versionName in gradle.properties
rem   --skip-tests   optional; skips the desktop test suites (gradle still compiles everything)
rem
rem For a release X.Y.Z: bump app.versionName/app.versionCode in gradle.properties, commit
rem or stash (the script refuses a dirty tree so the release tag matches the built code),
rem then run this script. It runs the desktop test suites, builds the signed Android release
rem APK and the Windows self-contained app image (jpackage), stages both under dist\, and
rem creates a DRAFT GitHub release v<version> pinned to the built commit. Review the draft,
rem edit its notes, then publish it (web UI or: gh release publish v<version>).

cd /d "%~dp0"

if "%JAVA_HOME%"=="" set "JAVA_HOME=%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
if not exist "%JAVA_HOME%\bin\java.exe" (
    echo ERROR: provisioned JDK 17 not found at "%JAVA_HOME%".
    exit /b 1
)

set "VERSION=%~1"
set "SKIPTESTS=%~2"
if "%VERSION%"=="" (
    echo Usage: make-release.bat ^<version^> [--skip-tests]
    exit /b 1
)

rem --- 1) version consistency with gradle.properties --------------------
findstr /C:"app.versionName=%VERSION%" gradle.properties >nul
if errorlevel 1 (
    echo ERROR: gradle.properties app.versionName does not match "%VERSION%".
    echo        Update app.versionName and bump app.versionCode first, then commit.
    exit /b 1
)

rem --- 2) clean tree: tag must equal the code that was built -------------
set DIRTY=
for /f "delims=" %%i in ('git status --porcelain=v1') do set DIRTY=1
if defined DIRTY (
    echo ERROR: git tree is not clean. Commit or stash first so the release tag
    echo        matches the code that was built.
    exit /b 1
)

rem --- 3) desktop test suites (primary verification surface) ------------
if not "%SKIPTESTS%"=="--skip-tests" (
    call gradlew.bat :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest
    if errorlevel 1 exit /b 1
)

rem --- 4) build both release artifacts ----------------------------------
if exist dist rmdir /s /q dist
call gradlew.bat :composeApp:assembleRelease :composeApp:createDistributable
if errorlevel 1 exit /b 1

rem --- 5) stage both artifacts under dist\ -------------------------------
powershell -NoProfile -ExecutionPolicy Bypass -File "tools\stage-release.ps1" -Version "%VERSION%"
if errorlevel 1 exit /b 1
if not exist "dist\OCBP-Auto-Mixer-%VERSION%-windows-x64.zip" (
    echo ERROR: staged Windows zip not found in dist\.
    exit /b 1
)
if not exist "dist\OCBP-Auto-Mixer-%VERSION%-android.apk" (
    echo ERROR: staged Android apk not found in dist\.
    exit /b 1
)

rem --- 6) draft GitHub release pinned to the built commit ----------------
for /f "delims=" %%s in ('git rev-parse HEAD') do set "SHA=%%s"
set "NOTES=dist\release-notes-v%VERSION%.md"
if not exist "%NOTES%" copy /y "tools\release-notes-template.md" "%NOTES%" >nul

gh release view "v%VERSION%" >nul 2>nul
if errorlevel 1 (
    gh release create "v%VERSION%" --draft --target %SHA% --title "OCBP Auto Mixer %VERSION%" --notes-file "%NOTES%" "dist\OCBP-Auto-Mixer-%VERSION%-windows-x64.zip" "dist\OCBP-Auto-Mixer-%VERSION%-android.apk"
    if errorlevel 1 exit /b 1
) else (
    rem draft release already exists; refresh assets against it
    gh release upload "v%VERSION%" "dist\OCBP-Auto-Mixer-%VERSION%-windows-x64.zip" "dist\OCBP-Auto-Mixer-%VERSION%-android.apk" --clobber
    if errorlevel 1 exit /b 1
)

echo.
echo ============================================================
echo  Draft release v%VERSION% is ready for review.
echo  Notes file: %NOTES%  (edit, then:)
echo    gh release edit v%VERSION% --notes-file "%NOTES%"
echo    gh release publish v%VERSION%
echo ============================================================
endlocal