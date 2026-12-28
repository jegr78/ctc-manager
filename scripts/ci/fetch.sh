#!/usr/bin/env bash
# Usage: fetch.sh SECONDS COMMAND...   Stops a stalled download and starts it again, three times at most. Never use it for tests.
set -u
limit=$1; shift
for attempt in 1 2 3; do
  timeout --kill-after=10 "$limit" "$@" && exit 0
  echo "Attempt $attempt failed or took longer than ${limit}s: $*" >&2
done
exit 1
