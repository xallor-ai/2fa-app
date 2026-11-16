# Dot-source to configure this shell only: . ./scripts/dev.ps1
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$jdk = Get-ChildItem -LiteralPath (Join-Path $projectRoot '.tools/jdk') -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'bin/java.exe') } | Select-Object -First 1
if (-not $jdk) { throw 'Run python scripts/bootstrap-tools.py first, or use your own JDK 17 and Gradle Wrapper.' }
$env:JAVA_HOME = $jdk.FullName
$env:ANDROID_HOME = Join-Path $projectRoot '.tools/android-sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:PATH = "$env:JAVA_HOME/bin;$env:ANDROID_HOME/platform-tools;$env:PATH"
# Windows AF_UNIX cannot reliably connect through the inherited 8.3 TEMP alias.
# Use an ordinary project-local path for this shell and its child JVMs. The
# worktree's .tools directory may be a junction to a shared SDK checkout;
# server maintenance tests deliberately reject linked ancestors.
$taskTemp = Join-Path $projectRoot '.task-temp'
New-Item -ItemType Directory -Force -Path $taskTemp | Out-Null
$env:TEMP = $taskTemp
$env:TMP = $taskTemp

