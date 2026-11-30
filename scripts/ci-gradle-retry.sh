#!/usr/bin/env bash
# Retry Gradle under matrix Maven 429 / plugin-resolve flakes. Always invoke the
# wrapper through bash so Windows+Linux CI share the same entrypoint.
set -euo pipefail
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
attempt=1
while true; do
  if bash ./gradlew "$@" > "$log" 2>&1; then
    cat "$log"
    exit 0
  else
    status=$?
  fi
  cat "$log"
  # A whole-build retry must never hide a failed test, compiler or integrity gate.
  # Only explicit transport failures qualify; unknown errors fail immediately.
  if grep -Eiq 'There were failing tests|Compilation error|Dependency verification failed|verification failed for configuration|checksum.*(failed|mismatch)' "$log" ||
     ! grep -Eiq 'Received status code (429|502|503|504) from server|Could not (GET|HEAD).*timed out|Connect timed out|Read timed out|Connection reset' "$log" ||
     [ "$attempt" -ge 5 ]; then
    exit "$status"
  fi
  echo "Gradle attempt ${attempt} failed; retrying after backoff" >&2
  attempt=$((attempt + 1))
  sleep $((attempt * 25))
done
