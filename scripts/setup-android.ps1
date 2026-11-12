# Installs SDK components only. Existing AVDs, global PATH and signing keys are untouched.
. "$PSScriptRoot/dev.ps1"
$projectRoot = Split-Path $PSScriptRoot -Parent
$androidCli = Join-Path $projectRoot '.tools/android-cli-23/cmdline-tools/bin/android.exe'
& $androidCli --no-metrics "--sdk=$env:ANDROID_HOME" sdk install 'platform-tools' 'platforms/android-37.0' 'build-tools/36.0.0' 'emulator' 'system-images/android-35/google_apis/x86_64'
if ($LASTEXITCODE -ne 0) { throw "SDK installation failed ($LASTEXITCODE)" }
foreach ($required in @('platform-tools/adb.exe', 'platforms/android-37.0/android.jar', 'build-tools/36.0.0/aapt2.exe', 'emulator/emulator.exe', 'system-images/android-35/google_apis/x86_64/system.img')) {
    if (-not (Test-Path -LiteralPath (Join-Path $env:ANDROID_HOME $required) -PathType Leaf)) {
        throw "SDK installation did not produce $required"
    }
}
& $androidCli --no-metrics "--sdk=$env:ANDROID_HOME" sdk list
