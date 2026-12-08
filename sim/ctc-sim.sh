#!/usr/bin/env bash
# Starts and stops the matchday simulation instance (Compose project ctc-sim) on this machine.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
PROJECT=ctc-sim
HOME_DIR=${CTC_SIM_HOME:-$HOME/.ctc-sim}
SECRETS=$HOME_DIR/secrets
APP_URL=http://127.0.0.1:9096
READY_TIMEOUT=${CTC_SIM_READY_TIMEOUT:-300}
SEED_TIMEOUT=${CTC_SIM_SEED_TIMEOUT:-1800}
CTC_SIM_PROFILES=docker,sim
export CTC_SIM_PROFILES

unset COMPOSE_PROJECT_NAME COMPOSE_FILE

check_local_docker() {
    local host=${DOCKER_HOST:-}
    if [ -z "$host" ]; then
        host=$(docker context inspect --format '{{.Endpoints.docker.Host}}' 2>/dev/null || true)
    fi
    case "$host" in
        unix://*|npipe://*) ;;
        *)
            echo "Docker points to ${host:-nothing}, not to this machine; ctc-sim runs only on a local Docker socket." >&2
            exit 1
            ;;
    esac
}

compose() {
    ensure_password
    docker compose -p "$PROJECT" -f "$HERE/compose.yaml" "$@"
}

port_owner() {
    local port=$1 project
    project=$(docker ps --filter "publish=$port" --format '{{.Label "com.docker.compose.project"}}' | head -n 1)
    if [ -n "$project" ]; then
        echo "$project"
    elif lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then
        echo "another process"
    fi
}

check_ports() {
    local port owner
    for port in 9096 8790; do
        owner=$(port_owner "$port")
        if [ -n "$owner" ] && [ "$owner" != "$PROJECT" ]; then
            echo "Port $port is used by $owner; ctc-sim does not start next to it." >&2
            exit 1
        fi
    done
}

ensure_password() {
    mkdir -p "$SECRETS"
    chmod 700 "$SECRETS"
    if [ ! -s "$SECRETS/admin-password" ]; then
        (umask 077 && python3 -c 'import secrets; print(secrets.token_urlsafe(24))' > "$SECRETS/admin-password")
    fi
    CTC_SIM_ADMIN_PASSWORD=$(cat "$SECRETS/admin-password")
    export CTC_SIM_ADMIN_PASSWORD
}

wait_ready() {
    local waited=0 limit=${1:-$READY_TIMEOUT}
    until curl -fsS "$APP_URL/readyz" >/dev/null 2>&1; do
        if [ "$waited" -ge "$limit" ]; then
            echo "CTC did not become ready within ${limit}s; see: docker compose -p $PROJECT logs app" >&2
            exit 1
        fi
        sleep 2
        waited=$((waited + 2))
    done
}

admin_credentials() {
    printf 'user = "admin:%s"\n' "$CTC_SIM_ADMIN_PASSWORD"
}

check_seed() {
    python3 -I - "$1" <<'PY'
import json, sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as archive:
    counts = json.loads(archive.read("manifest.json")).get("table_counts", {})
    names = archive.namelist()
problems = [f"no {table} in the export" for table in ("cars", "tracks") if not counts.get(table)]
problems += [f"no {kind} image in the export" for kind in ("cars", "tracks")
             if not any(name.startswith(f"uploads/{kind}/") for name in names)]
if problems:
    sys.exit("Catalog seed refused: " + "; ".join(problems) + "; see: docker compose -p ctc-sim logs app")
print(f"{counts['cars']} cars, {counts['tracks']} tracks")
PY
}

# Replaces the instance's data: CTC's demo profile imports the GT7 catalog into an empty instance.
seed_catalog() {
    check_ports
    ensure_password
    compose down -v --remove-orphans
    CTC_SIM_PROFILES=docker,sim,demo compose up -d --build
    wait_ready "$SEED_TIMEOUT"
    local jar csrf export
    jar=$(mktemp)
    export="$HOME_DIR/catalog-seed.zip.part"
    trap "rm -f $(printf '%q ' "$jar" "$export")" EXIT
    csrf=$(admin_credentials | curl -fsS -K - -c "$jar" -b "$jar" "$APP_URL/admin/backup" \
        | sed -n 's/.*name="_csrf"[^>]*value="\([^"]*\)".*/\1/p' | head -n 1)
    [ -n "$csrf" ] || { echo "No CSRF token on the backup page" >&2; exit 1; }
    admin_credentials | curl -fsS -K - -c "$jar" -b "$jar" -X POST --data-urlencode "_csrf=$csrf" \
        -o "$export" "$APP_URL/admin/backup/export"
    check_seed "$export"
    mv "$export" "$HOME_DIR/catalog-seed.zip"
    compose down -v --remove-orphans
    echo "Catalog seed written to $HOME_DIR/catalog-seed.zip"
}

check_local_docker

case "${1:-}" in
    up)
        check_ports
        ensure_password
        compose up -d --build
        wait_ready
        echo "CTC simulation: $APP_URL (admin, password: $0 password), Discord view: http://127.0.0.1:8790/view?as=<member id>"
        ;;
    down) compose down ;;
    reset) compose down -v --remove-orphans ;;
    status)
        compose ps
        if curl -fsS "$APP_URL/readyz" >/dev/null 2>&1; then echo "CTC ready"; else echo "CTC not ready"; fi
        ;;
    password) ensure_password; echo "$CTC_SIM_ADMIN_PASSWORD" ;;
    seed-catalog) seed_catalog ;;
    *)
        echo "Usage: $0 up|down|reset|status|password|seed-catalog" >&2
        exit 2
        ;;
esac
