#!/usr/bin/env bash
# Writes "<epoch ms>,<CPU ms>" of one process every second until it exits: user + system time from /proc on Linux,
# from ps elsewhere (macOS, for local dry runs). Used by the load test's server machine and by local.sh.
#
#   cpu-sampler.sh <pid> <out.csv>
set -u
pid=$1 out=$2
ticks=$(getconf CLK_TCK 2>/dev/null || echo 100)
# GNU date prints milliseconds without starting a process per sample; macOS's date cannot.
if [ "$(date +%3N)" != "3N" ]; then now_ms() { date +%s%3N; }; else now_ms() { python3 -c 'import time; print(int(time.time() * 1000))'; }; fi
cpu_ms() {
  if [ -r "/proc/$pid/stat" ]; then
    # Fields 14 and 15 (utime, stime) after the command name, which may contain spaces: cut at the last ')'.
    awk -v t="$ticks" '{ sub(/^.*\) /, ""); print int(($12 + $13) * 1000 / t) }' "/proc/$pid/stat"
  else
    # [[dd-]hh:]mm:ss.cc
    ps -o time= -p "$pid" | awk '{ n = split($1, a, /[-:]/); s = 0; m = 1;
      for (i = n; i >= 1; i--) { s += a[i] * m; m = (i == n) ? 60 : (i == n - 1 ? 60 : 24) * m }
      print int(s * 1000) }'
  fi
}
echo "epoch_ms,cpu_ms" > "$out"
while kill -0 "$pid" 2>/dev/null; do
  c=$(cpu_ms) || break
  [ -n "$c" ] && echo "$(now_ms),$c" >> "$out"
  sleep 1
done
