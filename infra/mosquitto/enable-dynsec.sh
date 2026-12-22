#!/usr/bin/env bash
# One time per broker: moves the accounts of infra/mosquitto/passwd into the Dynamic Security plugin, so an administrator manages machine
# accounts on the web. Every account keeps its password. The broker restarts once (machines reconnect by themselves); when it does not come
# back with the plugin, the previous configuration is started again.
# Usage: sudo ./infra/mosquitto/enable-dynsec.sh staging|local
set -euo pipefail
cd "$(dirname "$0")/.."
case "${1:-}" in
    staging) before=(-f docker-compose.yml -f docker-compose.staging.yml); after=("${before[@]}" -f docker-compose.staging-dynsec.yml) ;;
    local) before=(-f docker-compose.yml); after=("${before[@]}" -f docker-compose.dynsec.yml) ;;
    *) echo "usage: enable-dynsec.sh staging|local" >&2; exit 1 ;;
esac
image=eclipse-mosquitto:2.0.20
container=fruit-vending-mosquitto
[ -s mosquitto/passwd ] || { echo "infra/mosquitto/passwd is missing or empty: create the backend account with add-user first" >&2; exit 1; }
mkdir -p mosquitto/dynsec
store=mosquitto/dynsec/dynamic-security.json
created=no; [ -e "$store" ] || created=yes
# As root in a throwaway container: the passwd file belongs to the broker's user (1883). Nothing secret is printed.
docker run --rm -u 0 -v "$PWD/mosquitto:/work" "$image" \
    sh -c "sh /work/dynsec-init.sh /work/passwd /work/dynsec/dynamic-security.json && chown -R 1883:1883 /work/dynsec && chmod 0755 /work/dynsec"

running() { [ "$(docker inspect -f '{{.State.Running}} {{.State.Restarting}}' "$container" 2>/dev/null)" = "true false" ]; }
docker compose "${after[@]}" up -d mosquitto || true
sleep 5
restarts="$(docker inspect -f '{{.RestartCount}}' "$container" 2>/dev/null || echo 1)"
if ! running || [ "$restarts" != 0 ]; then
    docker logs --tail 20 "$container" 2>&1 || true
    echo "The broker did not start with the plugin: starting the previous configuration again" >&2
    docker compose "${before[@]}" up -d mosquitto
    # Built by this run only: a later try converts the passwd file as it is then, and add-user keeps working meanwhile.
    [ "$created" = no ] || docker run --rm -u 0 -v "$PWD/mosquitto:/work" "$image" rm -f /work/dynsec/dynamic-security.json
    exit 1
fi
echo "Done. Machine accounts are now managed on the web. From now on start the broker with:"
echo "  docker compose $(printf '%s ' "${after[@]/#docker-compose/infra/docker-compose}")up -d"
