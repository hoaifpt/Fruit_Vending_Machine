#!/usr/bin/env sh
# Runs one JMeter scenario of issue #47 in non-GUI mode against the isolated perf environment.
#   ./performance/scripts/run-perf.sh -s S1
#   ./performance/scripts/run-perf.sh -s S3 -p full -t 100
#   ./performance/scripts/run-perf.sh --reset
# Options: -s scenario (S1..S8), -p profile (baseline|full), -H host, -P port, -t threads, -d duration seconds,
#          -J key=value (extra JMeter property, repeatable), -n (no DB reset), -j path/to/jmeter
set -eu
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
PY=${PYTHON:-python3}
if [ "${1:-}" = "--reset" ]; then exec "$PY" "$ROOT/performance/scripts/perfctl.py" reset; fi
SCENARIO=""; PROFILE=baseline; HOST=127.0.0.1; set --  "$@"
EXTRA=""
while getopts "s:p:H:P:t:d:J:nj:" opt; do
    case "$opt" in
        s) SCENARIO=$OPTARG ;;
        p) PROFILE=$OPTARG ;;
        H) HOST=$OPTARG ;;
        P) EXTRA="$EXTRA --port $OPTARG" ;;
        t) EXTRA="$EXTRA --threads $OPTARG" ;;
        d) EXTRA="$EXTRA --duration $OPTARG" ;;
        J) EXTRA="$EXTRA --prop $OPTARG" ;;
        n) EXTRA="$EXTRA --no-reset" ;;
        j) EXTRA="$EXTRA --jmeter $OPTARG" ;;
        *) exit 2 ;;
    esac
done
[ -n "$SCENARIO" ] || { echo "pass -s S1..S8" >&2; exit 2; }
# shellcheck disable=SC2086
exec "$PY" "$ROOT/performance/scripts/perfctl.py" run --scenario "$SCENARIO" --profile "$PROFILE" --host "$HOST" $EXTRA
