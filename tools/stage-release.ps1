# Stages the two release artifacts under gitignored dist\ (called by make-release.bat).
param(
    [Parameter(Mandatory = $true)]
    [string]$Version
)
$ErrorActionPreference = 'Stop'

if ($Version -notmatch '^[0-9]+\.[0-9]+\.[0-9]+$') {
    throw "Version '$Version' must be plain X.Y.z semver (jpackage-compatible), e.g. 1.0.0"
}

$appImage = 'composeApp\build\compose\binaries\main\app\OCBPAutoMixer'
$apk = (Get-ChildItem 'composeApp\build\outputs\apk\release\*.apk' | Select-Object -First 1).FullName

if (-not (Test-Path $appImage)) { throw "Windows app image missing: $appImage (run :composeApp:createDistributable)" }
if (-not $apk) { throw 'Android release APK missing (run :composeApp:assembleRelease)' }

New-Item -ItemType Directory -Force 'dist' | Out-Null
Compress-Archive -Path (Join-Path $appImage '*') `
    -DestinationPath "dist\OCBP-Auto-Mixer-$Version-windows-x64.zip" -Force
Copy-Item $apk "dist\OCBP-Auto-Mixer-$Version-android.apk" -Force

Get-ChildItem 'dist' | ForEach-Object {
    "STAGED $($_.Name) $([math]::Round($_.Length / 1MB, 1))MB"
}