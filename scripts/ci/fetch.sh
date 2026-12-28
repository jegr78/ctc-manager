#!/usr/bin/env bash
# Usage: fetch.sh SECONDS COMMAND...   Stops a stalled download and starts it again, three times at most. Never use it for tests.
set -u
limit=$1; shift
for attempt in 1 2 3; do
  timeout --kill-after=10 "$limit" "$@" && exit 0
  code=$?
  echo "Attempt $attempt ended with $code (124 is the limit of ${limit}s): $*" >&2
  [ "$attempt" = 3 ] || sleep 3
done
exit 1
