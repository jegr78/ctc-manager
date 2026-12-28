#!/usr/bin/env bash
# list DRY_RUN_FILE            prints ffmpeg and the packages of a Playwright "install-deps --dry-run", one per line
# install LIST_FILE FOLDER     installs them from FOLDER and fills it first when it is empty
set -euo pipefail
case ${1:-} in
  list)
    names=$({ grep -o -- '--no-install-recommends .*' "$2" || true; } | tr -d "\"'" | cut -d' ' -f2- | tr ' ' '\n' | { grep -E '^[a-z0-9][a-z0-9.+-]+$' || true; })
    [ -n "$names" ] || { echo "Playwright named no packages" >&2; exit 1; }
    printf 'ffmpeg\n%s\n' "$names" | LC_ALL=C sort -u ;;
  install)
    folder=$3
    if [ ! -f "$folder/complete" ]; then
      mkdir -p "$folder/partial"
      options=(-o Acquire::Retries=3 -o Acquire::http::Timeout=20 -o Acquire::https::Timeout=20)
      sudo apt-get "${options[@]}" update
      # shellcheck disable=SC2046
      sudo apt-get "${options[@]}" -o Dir::Cache::archives="$folder" install -y --no-install-recommends --download-only $(cat "$2")
      sudo rm -rf "$folder/partial" "$folder/lock"
      sudo chown -R "$(id -u):$(id -g)" "$folder"
      touch "$folder/complete"
    fi
    if compgen -G "$folder/*.deb" > /dev/null; then sudo dpkg -i "$folder"/*.deb; fi ;;
  *) echo "Usage: $0 list DRY_RUN_FILE | install LIST_FILE FOLDER" >&2; exit 2 ;;
esac
