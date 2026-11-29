#!/usr/bin/env bash
# Publish the pinned Android CLI and SDK tool bins to later GitHub Actions steps.
# GITHUB_PATH only affects subsequent steps; also export PATH for the current step.
set -euo pipefail
sdk="${ANDROID_HOME:?ANDROID_HOME must be set}"
workspace="${GITHUB_WORKSPACE:?GITHUB_WORKSPACE must be set}"
cli="$workspace/.tools/android-cli-23/cmdline-tools/bin"
test -x "$cli/avdmanager"
test -x "$cli/android"
mkdir -p "$sdk"
{
  echo "$cli"
  echo "$sdk/platform-tools"
  echo "$sdk/emulator"
} >> "${GITHUB_PATH:?}"
export PATH="$cli:$sdk/platform-tools:$sdk/emulator:$PATH"
