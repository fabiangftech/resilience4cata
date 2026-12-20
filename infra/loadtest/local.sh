#!/usr/bin/env bash
# A local dry run of the HTTP load test: the stub, one or more services and k6 on this machine, one cell after the
# other, with the stage durations scaled down. It checks the endpoints, the k6 script and the summary before
# infra/loadtest.sh spends money; its numbers share one machine with k6 and mean little.
#
#   infra/loadtest/local.sh [variant...]       (default: every variant)
#
# Environment: RATE (default 200), RAMP (default 500,1000,2000,3000), SCALE (default 0.1: one minute per cell),
# PROFILE (full or cheap, see loadtest.js), DOWNSTREAM (default the local stub; local: no downstream call),
# JAVA_HOME (a JDK 21), HEAP (default 1g), K6 (the k6 binary, default k6 on the PATH). Results: loadtest/build/local/<run-id>/ (summary.md).
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
HERE="$ROOT/infra/loadtest"
RATE=${RATE:-200}
RAMP=${RAMP:-500,1000,2000,3000}
SCALE=${SCALE:-0.1}
HEAP=${HEAP:-1g}
JAVA=${JAVA_HOME:+$JAVA_HOME/bin/}java
K6=${K6:-k6}
PROFILE=${PROFILE:-full}
DOWNSTREAM=${DOWNSTREAM:-http://localhost:9080/data}
VARIANTS=${*:-$(python3 "$HERE/summary.py" --variants)}
RUN_ID=$(date +%Y%m%d-%H%M%S)
WORK="$ROOT/loadtest/build/local/$RUN_ID"
mkdir -p "$WORK"

(cd "$ROOT" && ./gradlew -q :loadtest:bundles)
BUNDLES="$ROOT/loadtest/build/bundles"

pids=()
cleanup() { for p in "${pids[@]:-}"; do [ -n "$p" ] && kill "$p" 2>/dev/null || true; done; }
trap cleanup EXIT

launch() { # <bundle> <dir> <log> [env...]: starts the application with the load test's JVM flags, prints its pid
  local bundle=$1 dir=$2 log=$3; shift 3
  mkdir -p "$dir" && tar xzf "$BUNDLES/$bundle.tar.gz" -C "$dir"
  (cd "$dir" && set -f && exec env "$@" "$JAVA" -Xms$HEAP -Xmx$HEAP -XX:+UseG1GC \
      -XX:StartFlightRecording=filename="$dir/app.jfr",settings=default,dumponexit=true \
      $(cat launch.args) > "$log" 2>&1) &
  echo $!
}

stub=$(launch stub "$WORK/stub" "$WORK/stub.log" DATA_PORT=9080 ADMIN_PORT=9081)
pids+=("$stub")
for variant in $VARIANTS; do
  cell="$WORK/results/$variant"
  mkdir -p "$cell"
  echo "== $(date +%T) $variant"
  app=$(launch "$variant" "$WORK/app-$variant" "$cell/app.log" PORT=8080 DOWNSTREAM_URL="$DOWNSTREAM")
  pids+=("$app")
  # The JVM is the launched shell's child: sample it, not the shell.
  sleep 1
  jvm=$(pgrep -P "$app" java || echo "$app")
  "$HERE/cpu-sampler.sh" "$jvm" "$cell/cpu.csv" &
  "$K6" run --quiet -e TARGET=http://localhost:8080 -e STUB_ADMIN=http://localhost:9081 -e RATE="$RATE" -e RAMP="$RAMP" \
      -e SCALE="$SCALE" -e PROFILE="$PROFILE" -e SUMMARY="$cell/summary.json" "$HERE/loadtest.js" > "$cell/k6.txt" 2>&1 || echo "k6 failed for $variant (see $cell/k6.txt)" >&2
  kill "$jvm" 2>/dev/null || true
  for _ in $(seq 1 30); do kill -0 "$jvm" 2>/dev/null || break; sleep 1; done
  cp "$WORK/app-$variant/app.jfr" "$cell/app.jfr" 2>/dev/null || echo "no JFR file for $variant" >&2
done
python3 "$HERE/summary.py" "$WORK/results" | tee "$WORK/summary.md"
echo "results in $WORK"
