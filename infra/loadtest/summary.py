#!/usr/bin/env python3
"""Summarises an HTTP load test run (infra/loadtest.sh, infra/loadtest/local.sh) as Markdown.

    summary.py <results-dir>     one directory per variant, with summary.json (k6's handleSummary), cpu.csv
                                 (cpu-sampler.sh) and app.jfr (the service's flight recording)
    summary.py --variants        prints the variants, in the order of the tables

Per stage: latency percentiles of every request (any status), the achieved rate, the outcomes, the dropped
iterations, the service's CPU time per request, its allocation rate and its GC pauses. The allocation is the sum of
the weights of JFR's allocation samples (JfrStats.java), which estimates every allocation; CPU time comes from the
samples of the service's user + system time. Max sustainable throughput: the highest ramp step that the service served at
95% of its target rate or more, with at most 1% of non-200 answers and a p99 of at most 100 ms.
"""
import csv
import json
import os
import shutil
import subprocess
import sys

VARIANTS = [
    'java-baseline', 'java-cata', 'java-r4j',
    'spring-baseline', 'spring-cata', 'spring-r4j',
    'micronaut-baseline', 'micronaut-cata', 'micronaut-r4j', 'micronaut-builtin',
    'quarkus-baseline', 'quarkus-cata', 'quarkus-r4j', 'quarkus-smallrye',
]
REPORTED = ['healthy', 'degraded', 'incident', 'slow']
SUSTAINED_SHARE = 0.95
MAX_ERROR_SHARE = 0.01
MAX_P99_MS = 100.0
HERE = os.path.dirname(os.path.abspath(__file__))


def java_binary():
    home = os.environ.get('JAVA_HOME')
    if home and os.path.exists(os.path.join(home, 'bin', 'java')):
        return os.path.join(home, 'bin', 'java')
    return shutil.which('java')


def jfr_events(cell):
    """(allocations, gcs) from the cell's app.jfr, read by JfrStats.java: [(epoch ms, bytes)], [(epoch ms, pause s)];
    None if there is no recording."""
    path = os.path.join(cell, 'app.jfr')
    java = java_binary()
    if not os.path.exists(path) or not java:
        return None
    out = subprocess.run([java, os.path.join(HERE, 'JfrStats.java'), path],
                         capture_output=True, text=True, check=True).stdout
    allocations, gcs = [], []
    for line in out.splitlines():
        kind, ms, value = line.split(',')
        if kind == 'alloc':
            allocations.append((int(ms), int(value)))
        else:
            gcs.append((int(ms), int(value) / 1e9))
    return allocations, gcs


def cpu_samples(cell):
    path = os.path.join(cell, 'cpu.csv')
    if not os.path.exists(path):
        return []
    with open(path) as f:
        return [(int(r['epoch_ms']), int(r['cpu_ms'])) for r in csv.DictReader(f)]


def cpu_between(samples, start, end):
    """CPU ms used between two instants, interpolating between the samples around them."""
    def at(t):
        if not samples or t <= samples[0][0]:
            return samples[0][1] if samples else 0
        for (t0, c0), (t1, c1) in zip(samples, samples[1:]):
            if t0 <= t <= t1:
                return c0 + (c1 - c0) * (t - t0) / max(1, t1 - t0)
        return samples[-1][1]
    return at(end) - at(start) if samples else None


def metric(summary, name):
    m = summary['metrics'].get(name)
    return m['values'] if m else {}


def count(summary, name):
    return metric(summary, name).get('count', 0)


def stage_row(variant, summary, timing, jfr, cpu):
    t0 = summary['setup_data']['t0']
    rows = {}
    for t in timing:
        name, seconds = t['name'], t['seconds']
        start, end = t0 + t['start'] * 1000, t0 + (t['start'] + seconds) * 1000
        d = metric(summary, f'http_req_duration{{stage:{name}}}')
        statuses = {s: count(summary, f'http_reqs{{stage:{name},status:{s}}}') for s in (200, 500, 502, 503, 504, 0)}
        total = sum(statuses.values())
        cpu_ms = cpu_between(cpu, start, end)
        alloc = pause = None
        if jfr is not None:
            alloc = sum(b for t, b in jfr[0] if start <= t < end) / seconds / 1e6
            pause = sum(p for t, p in jfr[1] if start <= t < end) * 1000
        rows[name] = {
            'p50': d.get('med'), 'p95': d.get('p(95)'), 'p99': d.get('p(99)'), 'p999': d.get('p(99.9)'),
            'rps': total / seconds, 'statuses': statuses, 'total': total,
            'dropped': count(summary, f'dropped_iterations{{scenario:{name}}}'),
            'cpu_per_req': cpu_ms / total if cpu_ms is not None and total else None,
            'alloc_mb_s': alloc, 'gc_ms': pause,
        }
    return rows


def ramp_steps(summary, timing):
    setup = summary['setup_data']
    ramp = setup['ramp']
    step_seconds = setup['rampStep']
    steps = []
    previous = setup['rate']
    for i, rate in enumerate(ramp):
        statuses = {s: count(summary, f'http_reqs{{step:{i},status:{s}}}') for s in (200, 500, 502, 503, 504, 0)}
        total = sum(statuses.values())
        # One second ramping from the previous rate, then the rest of the step at the rate.
        expected = (previous + rate) / 2 + rate * (step_seconds - 1)
        p99 = metric(summary, f'http_req_duration{{step:{i}}}').get('p(99)')
        ok = (total >= SUSTAINED_SHARE * expected and total > 0
              and (total - statuses[200]) <= MAX_ERROR_SHARE * total
              and p99 is not None and p99 <= MAX_P99_MS)
        steps.append({'rate': rate, 'achieved': total / step_seconds, 'p99': p99, 'ok': ok,
                      'errors': total - statuses[200]})
        previous = rate
    return steps


def fmt(value, digits=2):
    if value is None:
        return 'n/a'
    if isinstance(value, float):
        return f'{value:.{digits}f}'
    return str(value)


def main():
    if sys.argv[1:] == ['--variants']:
        print(' '.join(VARIANTS))
        return
    results = sys.argv[1]
    cells = {}
    for variant in VARIANTS + sorted(set(os.listdir(results)) - set(VARIANTS)):
        cell = os.path.join(results, variant)
        path = os.path.join(cell, 'summary.json')
        if not os.path.exists(path):
            continue
        with open(path) as f:
            summary = json.load(f)
        if 'setup_data' not in summary:
            print(f'<!-- {variant}: k6 never got past its setup (the service did not answer) -->')
            continue
        timing = summary['setup_data']['timing']
        try:
            jfr = jfr_events(cell)
        except (subprocess.CalledProcessError, ValueError) as e:
            print(f'<!-- {variant}: JFR not read: {e} -->')
            jfr = None
        cells[variant] = (stage_row(variant, summary, timing, jfr, cpu_samples(cell)), ramp_steps(summary, timing),
                          summary['setup_data'])
    if not cells:
        print('no results')
        return
    any_setup = next(iter(cells.values()))[2]
    print(f'Rate of the fixed stages: {any_setup["rate"]} requests/s; ramp steps: '
          f'{", ".join(str(r) for r in any_setup["ramp"])} requests/s.\n')
    print('Latency of every request, whatever its status. Outcomes: 200 ok, 502 failed, 503 rejected, 504 timed out, '
          '500 error, 0 no answer. CPU: the service process, user + system. Allocation: MB (10^6 bytes) per second, '
          'from JFR. GC: total pause time in the stage.\n')
    # The cheap profile has only the healthy stage and the ramp.
    for stage in [s for s in REPORTED if all(s in rows for rows, _, _ in cells.values())]:
        print(f'### {stage}\n')
        print('| Variant | p50 ms | p99 ms | p99.9 ms | rps | 200 / 502 / 503 / 504 / other | dropped | CPU ms/req '
              '| MB/s | GC pause ms |')
        print('|---|---:|---:|---:|---:|---|---:|---:|---:|---:|')
        for variant, (rows, _, _) in cells.items():
            r = rows[stage]
            s = r['statuses']
            other = s[500] + s[0]
            print(f'| {variant} | {fmt(r["p50"])} | {fmt(r["p99"])} | {fmt(r["p999"])} | {fmt(r["rps"], 0)} '
                  f'| {s[200]} / {s[502]} / {s[503]} / {s[504]} / {other} | {r["dropped"]} '
                  f'| {fmt(r["cpu_per_req"], 3)} | {fmt(r["alloc_mb_s"], 1)} | {fmt(r["gc_ms"], 1)} |')
        print()
    print('### Max sustainable throughput\n')
    print(f'Highest ramp step served at {int(SUSTAINED_SHARE * 100)}% of its rate or more, with at most '
          f'{int(MAX_ERROR_SHARE * 100)}% non-200 answers and p99 at most {int(MAX_P99_MS)} ms; the peak is the '
          'highest rate achieved in any step.\n')
    print('| Variant | Sustainable rps | Peak achieved rps | p99 ms at the sustainable step |')
    print('|---|---:|---:|---:|')
    for variant, (_, steps, _) in cells.items():
        good = [s for s in steps if s['ok']]
        best = good[-1] if good else None
        peak = max(s['achieved'] for s in steps)
        print(f'| {variant} | {best["rate"] if best else "below " + str(steps[0]["rate"])} | {fmt(peak, 0)} '
              f'| {fmt(best["p99"]) if best else "n/a"} |')
    print()


if __name__ == '__main__':
    main()
