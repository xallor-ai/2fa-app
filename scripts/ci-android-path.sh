#!/usr/bin/env bash
# Wire the pinned Android CLI into the workspace SDK using the standard
# cmdline-tools/latest layout, then publish bins to later GitHub Actions steps.
# GITHUB_PATH only affects subsequent steps; also export PATH for the current step.
set -euo pipefail
sdk="${ANDROID_HOME:?ANDROID_HOME must be set}"
workspace="${GITHUB_WORKSPACE:?GITHUB_WORKSPACE must be set}"
cli_src="$workspace/.tools/android-cli-23/cmdline-tools"
test -x "$cli_src/bin/avdmanager"
test -x "$cli_src/bin/android"
mkdir -p "$sdk/cmdline-tools"
# avdmanager infers the SDK root from its own path; keep CLI under $ANDROID_HOME.
ln -sfn "$cli_src" "$sdk/cmdline-tools/latest"
cli="$sdk/cmdline-tools/latest/bin"
test -x "$cli/avdmanager"
{
  echo "$cli"
  echo "$sdk/platform-tools"
  echo "$sdk/emulator"
} >> "${GITHUB_PATH:?}"
export PATH="$cli:$sdk/platform-tools:$sdk/emulator:$PATH"
