#!/usr/bin/env bash
# Runs a Gradle command, retrying only when plugin resolution fails.
#
# The runners occasionally fail to fetch a plugin marker from the plugin portal
# ("Plugin [id: ...] was not found in any of the following sources"). It fails
# at configuration, before any compilation, and passes on rerun. A blanket retry
# would also re-run genuine test failures and hide flakiness in the tests
# themselves, so this retries that one error and nothing else.
#
# Retries add --refresh-dependencies. A plain retry is not enough: in one run all
# three attempts failed, the first in 19s and the next two in 3s, too fast to
# have reached the network. Gradle had cached the failed lookup, and every retry
# in the same Gradle home reused it. Refreshing forces the plugin marker to be
# fetched again instead of answered from that cache.
set -uo pipefail

attempts=3
log="$(mktemp)"

for attempt in $(seq 1 "$attempts"); do
  if [ "$attempt" -eq 1 ]; then
    "$@" 2>&1 | tee "$log"
  else
    "$@" --refresh-dependencies 2>&1 | tee "$log"
  fi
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
