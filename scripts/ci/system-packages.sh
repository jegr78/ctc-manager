#!/usr/bin/env bash
# list REPORT_FILE                prints ffmpeg and the packages a Playwright "install-deps --dry-run" reports as missing
# install CLASSPATH_FILE FOLDER   installs them from FOLDER and fills it first when it is not complete
set -euo pipefail
case ${1:-} in
  list)
    names=$(sed -nE 's/^  ([a-z0-9][a-z0-9.+-]+)$/\1/p' "$2")
    [ -n "$names" ] || grep -q '^All system dependencies are installed' "$2" || { echo "Unknown Playwright report:" >&2; cat "$2" >&2; exit 1; }
    printf 'ffmpeg\n%s\n' "$names" | grep . | LC_ALL=C sort -u ;;
  install)
    folder=$3
    if [ ! -f "$folder/complete" ]; then
      report=$(mktemp)
      options=(-o Acquire::Retries=3 -o Acquire::http::Timeout=20 -o Acquire::https::Timeout=20)
      sudo apt-get "${options[@]}" update
      # The dry run ends with 1 when packages are missing.
      java -cp "$(cat "$2")" com.microsoft.playwright.CLI install-deps --dry-run chromium > "$report" 2>&1 || true
      packages=$("$0" list "$report")
      mkdir -p "$folder/partial"
      # shellcheck disable=SC2086
      sudo apt-get "${options[@]}" -o Dir::Cache::archives="$folder" install -y --no-install-recommends --download-only $packages
      sudo rm -rf "$folder/partial" "$folder/lock"
      sudo chown -R "$(id -u):$(id -g)" "$folder"
      touch "$folder/complete"
    fi
    if compgen -G "$folder/*.deb" > /dev/null; then sudo apt-get install -y --no-install-recommends "$folder"/*.deb; fi ;;
  *) echo "Usage: $0 list REPORT_FILE | install CLASSPATH_FILE FOLDER" >&2; exit 2 ;;
esac
