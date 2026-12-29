#!/usr/bin/env bash
# Starts the app with its dev data, which generates the website, and measures it. Arguments go to run.mjs.
set -euo pipefail
cd "$(dirname "$0")/.."
log=target/lighthouse/app.log
mkdir -p target/lighthouse
if curl -s -o /dev/null -m 3 http://localhost:9090/; then echo "Port 9090 is in use, stop the other app first" >&2; exit 1; fi
[ -d lighthouse/node_modules ] || npm ci --prefix lighthouse
./mvnw -q -B compile
: > "$log"
# The addresses let the signup form reach this app, as it reaches the real one on the public website.
CTC_SITE_INCLUDE_TEST_SEASONS=true CTC_SITE_PUBLIC_BASE_URL=http://127.0.0.1:9444/ CTC_SIGNUP_PUBLIC_BASE_URL=http://localhost:9090 \
  ./mvnw -B spring-boot:run -Dspring-boot.run.profiles=dev > "$log" 2>&1 &
app=$!
trap 'pkill -TERM -P "$app" 2>/dev/null || true; kill "$app" 2>/dev/null || true; wait "$app" 2>/dev/null || true' EXIT
# The app answers before its dev data is complete, and generates the website once it is.
for _ in $(seq 1 120); do
  grep -q 'main\] .*Site generation complete' "$log" && break
  kill -0 "$app" 2>/dev/null || { tail -30 "$log" >&2; exit 1; }
  sleep 2
done
grep -q 'main\] .*Site generation complete' "$log" || { echo "The website was not generated in time" >&2; exit 1; }
node lighthouse/run.mjs --site target/site "$@"
