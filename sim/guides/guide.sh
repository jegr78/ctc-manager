#!/usr/bin/env bash
# Records and renders the video guides of the bot commands with a simulation of its own.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
SIM=${CTC_SIM_SCRIPT:-$HERE/../ctc-sim.sh}
HOME_DIR=${CTC_SIM_HOME:-$HOME/.ctc-sim}
WORK=$HOME_DIR/guides
PYTHON=$WORK/venv/bin/python
GUIDES="picks lineup roster incidents"
export CTC_SIM_GUILD=guild-guides.json CTC_SIM_HOME=$HOME_DIR PLAYWRIGHT_BROWSERS_PATH=$WORK/browsers

usage() {
    echo "Usage: $0 setup | record <name>|all | render <name>|all   (names: $GUIDES)" >&2
    exit 2
}

setup() {
    mkdir -p "$WORK"
    [ -x "$PYTHON" ] || python3 -m venv "$WORK/venv"
    "$PYTHON" -m pip install -q -r "$HERE/requirements.txt"
    "$PYTHON" -m playwright install chromium
}

guides() { (cd "$HERE/.." && "$PYTHON" -B -m guides.command "$@"); }

record() {
    if [ -n "$(docker ps -q --filter label=com.docker.compose.project=ctc-sim)" ]; then
        echo "A simulation is already running. Stop it with sim/ctc-sim.sh down first. A recording then deletes its data." >&2
        exit 1
    fi
    if [ ! -f "$HOME_DIR/catalog-seed.zip" ]; then
        echo "Build the catalog first: sim/ctc-sim.sh seed-catalog" >&2
        exit 1
    fi
    if [ ! -f "$WORK/real-names.txt" ]; then
        echo "List the real teams and drivers in $WORK/real-names.txt, one name a line, so that no invented name is a real one." >&2
        exit 1
    fi
    trap '"$SIM" reset' EXIT
    "$SIM" reset
    "$SIM" up
    guides record "$1"
    trap - EXIT
    "$SIM" reset
}

[ $# -ge 1 ] || usage
action=$1 names=${2:-}
case "$action" in
    setup) setup; exit ;;
    record|render) ;;
    *) usage ;;
esac
[ "$names" != all ] || names=$GUIDES
[ -n "$names" ] || usage
for name in $names; do
    case " $GUIDES " in *" $name "*) ;; *) usage ;; esac
done
command -v ffmpeg >/dev/null || { echo "ffmpeg is missing." >&2; exit 1; }
[ -x "$PYTHON" ] || setup
for name in $names; do
    if [ "$action" = record ]; then record "$name"; fi
    guides render "$name"
done
