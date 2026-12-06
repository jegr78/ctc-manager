#!/usr/bin/env bash
# Starts and stops the matchday simulation instance (Compose project ctc-sim) on this machine.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
PROJECT=ctc-sim
HOME_DIR=${CTC_SIM_HOME:-$HOME/.ctc-sim}
SECRETS=$HOME_DIR/secrets
APP_URL=http://127.0.0.1:9096
READY_TIMEOUT=${CTC_SIM_READY_TIMEOUT:-300}

unset COMPOSE_PROJECT_NAME COMPOSE_FILE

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
    local waited=0
    until curl -fsS "$APP_URL/readyz" >/dev/null 2>&1; do
        if [ "$waited" -ge "$READY_TIMEOUT" ]; then
            echo "CTC did not become ready within ${READY_TIMEOUT}s; see: docker compose -p $PROJECT logs app" >&2
            exit 1
        fi
        sleep 2
        waited=$((waited + 2))
    done
}

admin_credentials() {
    printf 'user = "admin:%s"\n' "$CTC_SIM_ADMIN_PASSWORD"
}

seed_catalog() {
    ensure_password
    curl -fsS "$APP_URL/readyz" >/dev/null || { echo "Start the instance first: $0 up" >&2; exit 1; }
    cat <<TEXT
One-time catalog seed (needs GT7 access):
  1. Sign in at $APP_URL/admin as admin with the password from: $0 password
  2. Run the GT7 Sync for cars and tracks with images and apply the previews.
Press Enter when both syncs are applied; the backup is then exported to $HOME_DIR/catalog-seed.zip.
TEXT
    read -r _
    local jar csrf
    jar=$(mktemp)
    trap 'rm -f "$jar"' RETURN
    csrf=$(admin_credentials | curl -fsS -K - -c "$jar" -b "$jar" "$APP_URL/admin/backup" \
        | sed -n 's/.*name="_csrf"[^>]*value="\([^"]*\)".*/\1/p' | head -n 1)
    [ -n "$csrf" ] || { echo "No CSRF token on the backup page" >&2; exit 1; }
    admin_credentials | curl -fsS -K - -c "$jar" -b "$jar" -X POST --data-urlencode "_csrf=$csrf" \
        -o "$HOME_DIR/catalog-seed.zip" "$APP_URL/admin/backup/export"
    echo "Catalog seed written to $HOME_DIR/catalog-seed.zip"
}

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
