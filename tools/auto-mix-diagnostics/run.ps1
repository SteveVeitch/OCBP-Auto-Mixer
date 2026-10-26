param([string]$Serial = "RFCY71NTX8Y", [switch]$DeviceOnly)
$ErrorActionPreference = "Stop"
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
$env:OCBP_TIMING_DIAGNOSTIC = "1"
$runId = (Get-Date -Format 'yyyyMMddTHHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0,8)
$env:OCBP_TIMING_RUN_ID = $runId
$out = "_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25/executions/$runId"
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$apkanalyzer = "$env:LOCALAPPDATA\Android\Sdk\cmdline-tools\latest\bin\apkanalyzer.bat"
uv run --no-project python "tools/auto-mix-diagnostics/prepare_real.py"
if ($LASTEXITCODE -ne 0) { throw "Preserved analysis export failed" }
if (!$DeviceOnly) {
    & .\gradlew.bat :platformAudio:desktopTest --tests "*TimingMetricsTest" --tests "*AutoMixTimingDiagnosticTest" --rerun --console=plain
    $desktopFailed = $LASTEXITCODE -ne 0
    # A measurement failure must not suppress the other target's evidence.
}
& .\gradlew.bat :platformAudio:assembleDebugAndroidTest --console=plain
if ($LASTEXITCODE -ne 0) { throw "Build/test failed" }
$apk = "platformAudio\build\outputs\apk\androidTest\debug\platformAudio-debug-androidTest.apk"
$id = (& $apkanalyzer manifest application-id $apk).Trim()
$manifest = & $apkanalyzer manifest print $apk
if ($LASTEXITCODE -ne 0 -or $id -ne "com.ocbpautomixer.audio.test" -or ($manifest -join "`n") -notmatch 'android:targetPackage="com.ocbpautomixer.audio.test"') {
    throw "Refusing install: application-id/targetPackage isolation not established"
}
& $adb -s $Serial install --bypass-low-target-sdk-block -r $apk
if ($LASTEXITCODE -ne 0) { throw "Isolated install failed" }
uv run --no-project python "tools/auto-mix-diagnostics/prepare_real.py"
if ($LASTEXITCODE -ne 0) { throw "Analysis export failed" }
uv run --no-project python "tools/auto-mix-diagnostics/device_inputs.py" --serial $Serial --manifest "platformAudio/build/diagnostic-real/inputs-$runId.json"
if ($LASTEXITCODE -ne 0) { throw "Device input verification failed" }
$partialArgs = @()
if ($DeviceOnly) { $partialArgs += '--partial' }
uv run --no-project python "tools/auto-mix-diagnostics/execute.py" --serial $Serial --run-id $runId --out $out @partialArgs
if ($LASTEXITCODE -ne 0) { throw 'Instrumentation deadline wrapper failed' }
uv run --no-project --with numpy python "tools/auto-mix-diagnostics/collect.py" --serial $Serial --run-id $runId --desktop-exit ([int]$desktopFailed) --out $out
if ($LASTEXITCODE -ne 0) { throw "Artifact collection failed" }
if ($desktopFailed) { throw "Desktop diagnostic had invalid runs; measurements retained" }
