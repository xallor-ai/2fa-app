#!/usr/bin/env bash
# Create a dedicated CI AVD under an explicit AVD home and fail if emulator
# cannot see it. Uses absolute CLI paths so PATH alone cannot hide failures.
set -euo pipefail
name="${1:?avd name}"
package="${2:?system image package id}"
device="${3:-}"
sdk="${ANDROID_HOME:?ANDROID_HOME must be set}"
export ANDROID_USER_HOME="${ANDROID_USER_HOME:-$HOME/.android}"
export ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-$ANDROID_USER_HOME/avd}"
mkdir -p "$ANDROID_AVD_HOME"
cli="$sdk/cmdline-tools/latest/bin/avdmanager"
emu="$sdk/emulator/emulator"
test -x "$cli"
test -x "$emu"
echo "avdmanager=$(readlink -f "$cli")"
echo "emulator=$(readlink -f "$emu")"
echo "ANDROID_USER_HOME=$ANDROID_USER_HOME"
echo "ANDROID_AVD_HOME=$ANDROID_AVD_HOME"
create=( "$cli" create avd --force --name "$name" --package "$package" )
if [[ -n "$device" ]]; then
  create+=( --device "$device" )
fi
# Decline custom hardware profile when no --device is supplied.
printf 'no\n' | "${create[@]}"
test -f "$ANDROID_AVD_HOME/${name}.ini"
test -d "$ANDROID_AVD_HOME/${name}.avd"
# Keep image.sysdir under the workspace SDK (classic avdmanager can emit a
# realpath that escapes ANDROID_HOME when cmdline-tools were linked wrongly).
config="$ANDROID_AVD_HOME/${name}.avd/config.ini"
image_key='image.sysdir.1'
if grep -q "^${image_key}=" "$config"; then
  raw="$(sed -n "s/^${image_key}=//p" "$config" | tr -d '\r')"
  case "$raw" in
    /*)
      case "$raw" in
        "$sdk"/*)
          rel="${raw#"$sdk"/}"
          sed -i "s|^${image_key}=.*|${image_key}=${rel}|" "$config"
          ;;
        *)
          echo "image.sysdir.1 escapes ANDROID_HOME: $raw" >&2
          exit 1
          ;;
      esac
      ;;
  esac
fi
# New device profiles default to a 10G data partition; GH runners often cannot
# allocate that. Cap at 2G (matches prior CI evidence) and repair placeholder ids.
sed -i \
  -e "s|^disk.dataPartition.size=.*|disk.dataPartition.size=2G|" \
  -e "s|^avd.name=.*|avd.name=${name}|" \
  -e "s|^avd.id=.*|avd.id=${name}|" \
  -e "s|^hw.keyboard=.*|hw.keyboard=yes|" \
  "$config"
echo "---- config.ini ----"
cat "$config"
listed="$("$emu" -list-avds 2>&1 | tr -d '\r')"
echo "---- emulator -list-avds ----"
printf '%s\n' "$listed"
printf '%s\n' "$listed" | grep -Fx "$name"
