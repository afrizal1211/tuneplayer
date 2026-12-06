#!/usr/bin/env bash
# Runs a Gradle command, retrying only when plugin resolution fails.
#
# The runners occasionally fail to fetch a plugin marker from the plugin portal
# ("Plugin [id: ...] was not found in any of the following sources"). It fails
# at configuration, before any compilation, and passes on rerun. A blanket retry
# would also re-run genuine test failures and hide flakiness in the tests
# themselves, so this retries that one error and nothing else.
set -uo pipefail

attempts=3
log="$(mktemp)"

for attempt in $(seq 1 "$attempts"); do
  "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  if [ "$status" -eq 0 ]; then
    exit 0
  fi
  if ! grep -q "UnknownPluginException" "$log"; then
    # A real failure: compilation, a test, or anything else. Do not retry.
    exit "$status"
  fi
  if [ "$attempt" -lt "$attempts" ]; then
    echo "::warning::Gradle plugin resolution failed (attempt $attempt/$attempts); retrying in 20s"
    sleep 20
  fi
done

echo "::error::Gradle plugin resolution failed $attempts times"
exit 1
