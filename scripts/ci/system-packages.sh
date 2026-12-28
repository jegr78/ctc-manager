#!/usr/bin/env bash
# list REPORT_FILE                prints ffmpeg and the packages a Playwright "install-deps --dry-run" reports as missing
# download CLASSPATH_FILE FOLDER  loads them and everything they need into FOLDER
# install FOLDER                  installs the packages of FOLDER without the network
set -euo pipefail
case ${1:-} in
  list)
    names=$(sed -nE 's/^  ([a-z0-9][a-z0-9.+-]+)$/\1/p' "$2")
    [ -n "$names" ] || grep -q '^All system dependencies are installed' "$2" || { echo "Unknown Playwright report:" >&2; cat "$2" >&2; exit 1; }
    printf 'ffmpeg\n%s\n' "$names" | grep . | LC_ALL=C sort -u ;;
  download)
    folder=$3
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
    sudo chown -R "$(id -u):$(id -g)" "$folder" ;;
  install)
    # Without its sources apt cannot load a package again that the folder already holds.
    sudo apt-get -o Dir::Etc::sourcelist=/dev/null -o Dir::Etc::sourceparts=/dev/null install -y --no-install-recommends "$2"/*.deb ;;
  *) echo "Usage: $0 list REPORT_FILE | download CLASSPATH_FILE FOLDER | install FOLDER" >&2; exit 2 ;;
esac
