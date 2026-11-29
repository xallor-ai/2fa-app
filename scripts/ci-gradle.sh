#!/usr/bin/env bash
# Retry only transient plugin/dependency resolve failures under parallel CI matrix load.
# Real compile/test failures still fail immediately.
set -uo pipefail
attempts="${CI_GRADLE_ATTEMPTS:-3}"
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
status=1
for attempt in $(seq 1 "$attempts"); do
  set +e
  ./gradlew "$@" >"$log" 2>&1
  status=$?
  set -e
  cat "$log"
  if [ "$status" -eq 0 ]; then
    exit 0
  fi
  if [ "$attempt" -lt "$attempts" ] && grep -Eqi \
    'could not resolve plugin artifact|Plugin \[.*\] was not found|Could not resolve |Received status code 429|Connection reset|Gateway Time-out|Temporary failure in name resolution|Remote host terminated the handshake' \
    "$log"; then
    echo "ci-gradle: attempt ${attempt}/${attempts} hit transient resolve failure; retrying" >&2
    sleep $((attempt * 20))
    continue
  fi
  exit "$status"
done
exit "$status"
