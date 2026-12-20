// The k6 script of the HTTP load test (infra/loadtest.sh, docs/en/benchmarks.md#http-load-test).
//
// One run is six stages, each its own scenario, chained with startTime. At the start of each stage a one-iteration
// scenario switches the downstream stub's mode through its admin port:
//
//   warmup    healthy stub (2 ms, no failures), RATE requests/s
//   healthy   same
//   degraded  20% of downstream calls fail: the services retry
//   incident  every downstream call fails: the circuit breakers open and reject at once
//   slow      the stub answers in 300 ms, beyond the 100 ms timeout
//   ramp      healthy stub, ramping-arrival-rate: RAMP_LEAD seconds at RATE (the breakers that the slow stage left
//             open close again; not counted), then the RAMP steps, to find the highest sustainable rate
//
// PROFILE=cheap is the short profile of the cheap protected call (docs/en/benchmarks.md#http-cheap-call): the stub at
// 0 ms added latency, no failures; warmup 45 s, healthy 90 s at RATE, ramp 90 s. The service then calls either the
// stub or nothing at all (DOWNSTREAM_URL=local), so the stub's mode only matters in the first case.
//
// Environment: PROFILE (full or cheap), TARGET (service base URL), STUB_ADMIN (stub admin base URL), RATE (requests/s of the first five stages),
// RAMP (comma-separated rates of the ramp's steps), SCALE (multiplies every duration; 1 is the full 10 minutes),
// SUMMARY (where handleSummary writes its JSON).
import http from 'k6/http';
import exec from 'k6/execution';
import { sleep } from 'k6';

const TARGET = __ENV.TARGET || 'http://localhost:8080';
const STUB_ADMIN = __ENV.STUB_ADMIN || 'http://localhost:9081';
const RATE = parseInt(__ENV.RATE || '1000', 10);
const RAMP = (__ENV.RAMP || '1000,2000,3000,4000,5000,6000,7000,8000').split(',').map((r) => parseInt(r, 10));
const SCALE = parseFloat(__ENV.SCALE || '1');
const SUMMARY = __ENV.SUMMARY || 'summary.json';
// Longer than the breakers' 5 s open state, whatever SCALE is.
const RAMP_LEAD = parseInt(__ENV.RAMP_LEAD || '10', 10);
const PROFILE = __ENV.PROFILE || 'full';

// Stage name, full duration in seconds, the stub's mode.
const FULL = [
  { name: 'warmup', seconds: 60, latencyMs: 2, failureRatio: 0 },
  { name: 'healthy', seconds: 120, latencyMs: 2, failureRatio: 0 },
  { name: 'degraded', seconds: 120, latencyMs: 2, failureRatio: 0.2 },
  { name: 'incident', seconds: 90, latencyMs: 2, failureRatio: 1 },
  { name: 'slow', seconds: 90, latencyMs: 300, failureRatio: 0 },
  { name: 'ramp', seconds: 120, latencyMs: 2, failureRatio: 0 },
];
const CHEAP = [
  { name: 'warmup', seconds: 45, latencyMs: 0, failureRatio: 0 },
  { name: 'healthy', seconds: 90, latencyMs: 0, failureRatio: 0 },
  { name: 'ramp', seconds: 90, latencyMs: 0, failureRatio: 0 },
];
const STAGES = PROFILE === 'cheap' ? CHEAP : FULL;
const STATUSES = [200, 500, 502, 503, 504, 0];

const scenarios = {};
const rampShape = { lead: 0, step: 0 };
const thresholds = {};
let start = 0;
const timing = [];
for (const stage of STAGES) {
  const seconds = Math.max(1, Math.round(stage.seconds * SCALE));
  timing.push({ name: stage.name, start, seconds });
  scenarios[`mode_${stage.name}`] = {
    executor: 'shared-iterations',
    vus: 1,
    iterations: 1,
    startTime: `${start}s`,
    exec: 'setMode',
    env: { LATENCY_MS: String(stage.latencyMs), FAILURE_RATIO: String(stage.failureRatio) },
    tags: { stage: 'mode' },
  };
  if (stage.name === 'ramp') {
    // Whole seconds, so that the tags of rampWork and the executor's stages agree.
    const step = Math.max(2, Math.floor((seconds - RAMP_LEAD) / RAMP.length));
    const stages = [{ target: RATE, duration: `${RAMP_LEAD}s` }];
    for (const rate of RAMP) {
      stages.push({ target: rate, duration: '1s' });
      stages.push({ target: rate, duration: `${step - 1}s` });
    }
    rampShape.lead = RAMP_LEAD;
    rampShape.step = step;
    scenarios.ramp = {
      executor: 'ramping-arrival-rate',
      startRate: RATE,
      timeUnit: '1s',
      stages,
      preAllocatedVUs: 200,
      maxVUs: 4000,
      startTime: `${start}s`,
      exec: 'rampWork',
      tags: { stage: 'ramp' },
    };
    for (let i = 0; i < RAMP.length; i++) {
      thresholds[`http_req_duration{step:${i}}`] = ['max>=0'];
      for (const status of STATUSES) {
        thresholds[`http_reqs{step:${i},status:${status}}`] = ['count>=0'];
      }
    }
  } else {
    scenarios[stage.name] = {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: `${seconds}s`,
      preAllocatedVUs: 50,
      maxVUs: Math.max(100, RATE),
      startTime: `${start}s`,
      exec: 'work',
      tags: { stage: stage.name },
    };
  }
  thresholds[`http_req_duration{stage:${stage.name}}`] = ['max>=0'];
  thresholds[`dropped_iterations{scenario:${stage.name}}`] = ['count>=0'];
  for (const status of STATUSES) {
    thresholds[`http_reqs{stage:${stage.name},status:${status}}`] = ['count>=0'];
  }
  start += seconds;
}

export const options = {
  scenarios,
  thresholds,
  discardResponseBodies: true,
  summaryTrendStats: ['min', 'med', 'avg', 'p(95)', 'p(99)', 'p(99.9)', 'max', 'count'],
  setupTimeout: '180s',
};

// Waits until the service and the stub answer, and puts the stub in its healthy mode.
export function setup() {
  const deadline = Date.now() + 170 * 1000;
  for (const url of [`${STUB_ADMIN}/health`, `${TARGET}/health`]) {
    for (;;) {
      const res = http.get(url, { timeout: '2s' });
      if (res.status === 200) {
        break;
      }
      if (Date.now() > deadline) {
        throw new Error(`${url} never answered`);
      }
      sleep(1);
    }
  }
  http.get(`${STUB_ADMIN}/mode?latencyMs=${STAGES[0].latencyMs}&failureRatio=0`);
  return { t0: Date.now(), profile: PROFILE, rate: RATE, ramp: RAMP, rampLead: rampShape.lead, rampStep: rampShape.step, timing };
}

export function setMode() {
  const res = http.get(`${STUB_ADMIN}/mode?latencyMs=${__ENV.LATENCY_MS}&failureRatio=${__ENV.FAILURE_RATIO}`);
  if (res.status !== 200) {
    console.error(`switching the stub's mode failed: ${res.status}`);
  }
}

const params = { timeout: '10s' };

export function work() {
  http.get(`${TARGET}/work`, params);
}

export function rampWork() {
  const elapsed = (Date.now() - exec.scenario.startTime) / 1000 - rampShape.lead;
  const step = elapsed < 0 ? 'lead' : String(Math.min(RAMP.length - 1, Math.floor(elapsed / rampShape.step)));
  http.get(`${TARGET}/work`, { timeout: '10s', tags: { step } });
}

export function handleSummary(data) {
  return {
    [SUMMARY]: JSON.stringify(data),
    stdout: `k6 finished: ${data.metrics.http_reqs ? data.metrics.http_reqs.values.count : 0} requests\n`,
  };
}
