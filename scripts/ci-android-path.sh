#!/usr/bin/env bash
# Install the pinned Android CLI into the workspace SDK using the standard
# cmdline-tools/latest layout (copy, not symlink: avdmanager realpath-walks its
# bin and would otherwise treat .tools/ as the SDK root), then publish PATH.
set -euo pipefail
sdk="${ANDROID_HOME:?ANDROID_HOME must be set}"
workspace="${GITHUB_WORKSPACE:?GITHUB_WORKSPACE must be set}"
cli_src="$workspace/.tools/android-cli-23/cmdline-tools"
test -x "$cli_src/bin/avdmanager"
test -x "$cli_src/bin/android"
mkdir -p "$sdk/cmdline-tools"
rm -rf "$sdk/cmdline-tools/latest"
cp -a "$cli_src" "$sdk/cmdline-tools/latest"
cli="$sdk/cmdline-tools/latest/bin"
test -x "$cli/avdmanager"
resolved="$(readlink -f "$cli/avdmanager")"
case "$resolved" in
  "$sdk"/*) ;;
  *) echo "avdmanager resolved outside ANDROID_HOME: $resolved" >&2; exit 1 ;;
esac
{
  echo "$cli"
  echo "$sdk/platform-tools"
  echo "$sdk/emulator"
} >> "${GITHUB_PATH:?}"
export PATH="$cli:$sdk/platform-tools:$sdk/emulator:$PATH"
