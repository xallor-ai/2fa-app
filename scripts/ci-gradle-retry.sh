#!/usr/bin/env bash
# Retry Gradle under matrix Maven 429 / plugin-resolve flakes. Always invoke the
# wrapper through bash so Windows+Linux CI share the same entrypoint.
set -euo pipefail
attempt=1
until bash ./gradlew "$@"; do
  if [ "$attempt" -ge 3 ]; then
    exit 1
  fi
  echo "Gradle attempt ${attempt} failed; retrying after backoff" >&2
  attempt=$((attempt + 1))
  sleep $((attempt * 20))
done
