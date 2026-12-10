# Toward 2.0 and 3.0: a compiler of resilience policies :id=vision

resilience4cata started as a resilience library with no proxies: an annotation processor writes the code that a
framework would otherwise build at run time. Because the processor sees every policy of a method before the code
runs, it can do more than a library: check the policies, explain what they add up to, and tie each one to what is
observed in production. This page plans that direction over the next two major versions.

The [roadmap](roadmap.md) covers what Resilience4j has and the work of the 1.x line; this page covers what comes after.
Each decision here is a proposal until its pull request starts: the owner confirms or changes it there. A task built is
marked done here, with its pull request's number. The checks are ordered by the evidence that they prevent real
incidents ([sources](#sources)).

## The idea :id=idea

A protected method goes through six steps: **declare → validate → plan → generate → prove → observe**. Most of them
exist today, but the plan stays inside the processor and the telemetry does not know about it.

| Step | Today (1.4.0) | State |
|---|---|---|
| Declare | Policy annotations, [bundles](guides/bundles.md), `@PolicyOrder`; one expectation, [`@TimeBudget`](policies/README.md#time-budget) | Released; time is the only expectation that can be declared |
| Validate | `R4C-*` errors at compile time ([error codes](errors.md)) | Released |
| Plan | The order of the layers, the worst case of a [time budget](policies/README.md#time-budget), the [manifest](guides/configuration.md#manifest) | Opt-in: the attributes as written, and the worst case |
| Generate | Straight-line code per method, `<Type>$Resilient` | Released |
| Prove | `testkit` and its `ManualClock` ([testing](guides/testing.md)) | Released; scenarios over generated code exist only in this repository's tests |
| Observe | [Micrometer](guides/micrometer.md) and [OpenTelemetry](guides/opentelemetry.md) metrics | Not linked to the plan |

Being more than a library means making **the compiled plan the product**: something a team reads, compares between
versions, reasons about and checks against what runs. No other library or proxy publishes such a plan from the code:
.NET's HTTP resilience handler checks at startup that its timeouts and its breaker's window agree, and service meshes
bound retries with budgets at run time without analysing them first. The runtime in `core` stays, as the engine that
executes the plan.

A team declares two things: what it applies, the policies, and what it expects of them, a **contract**: how long the
operation may take, how many calls it may send to the service behind, how many may run at once, and whether repeating
it is safe. `@TimeBudget` is the first clause of that contract, and the compiler already checks it against the
policies. The contract is the architect's tool: a limit reviewed in a pull request and held by every build.

## The rules :id=rules

- **Real major versions, started by conditions, not by a date.** 2.0 and 3.0 are majors in the sense of
  [compatibility](reference/compatibility.md): each may break what the previous line kept. A break is listed in the
  major's section below before its work starts, and comes with a migration guide. A major starts only when
  [its conditions](#gate-2) are met, and is not made without a break that needs it.
- **Opt-in first, default in the major.** What a major turns on by default ships first as an opt-in in a minor version
  of the line before (marked `@Experimental` while it settles), so that it is used before it becomes the default.
- **Evidence first.** Checks are built in the order of the evidence that they prevent incidents, and report a finding
  as a note: a build fails on a finding only when the project asks for it, as a contract does.
- **The hot path stays as it is.** No allocation on success, no lock, no clock read that a feature does not need, JMH
  numbers before and after for any change to a policy. Analysis happens at compile time and when an instance is
  created, never on a call.
- **Checked, not synthesized.** The team picks the policies and their numbers; the compiler checks them against the
  contract, and derives only what follows from it by arithmetic, printed in the plan as if written. It never picks a
  number that needs data it does not have: the latency, error rate or capacity of the service behind.
- **Adaptation stays inside the plan.** At run time a policy may lower a limit and raise it back up to the contract's
  ceiling, or give up work the plan allows, such as an attempt that cannot finish before the deadline, but never goes
  beyond the plan's worst case. Each such decision is an event and a metric, and can be watched before it is enforced.
- **Measured, not promised.** No cost or speed is claimed before it is measured ([benchmarks](benchmarks.md)).
- **The library ends at telemetry.** It emits metrics; dashboards and alerts belong to Grafana and the like.
- **What an annotation processor can see.** A processor that runs on javac and on ecj, as this one is tested to, sees
  signatures, not method bodies, and cannot list the resources of its dependencies. Which protected method calls which
  is therefore found at run time, never at compile time.

## 1.x: the execution engine :id=line-1

Done: the eight policies, sync, async and Reactor ([policies](policies/README.md)); their semantics pinned by tests
(what an attempt is, what is retried, a timeout per attempt or around the retry, what is cancelled, what a breaker
records); bundles and `@PolicyOrder` (1.3.0); time budgets and the manifest (1.4.0).

What is left for 1.x, compatible with it. The tasks of 2.0 and 3.0 also ship here first, as opt-ins: their *Ships*
column says when.

| ID | Task | Done when |
|---|---|---|
| R1-TEST-1 | The docs say what the tests prove: cancelling an async call reaches the delegate (`design.md`), the timeout's layer number and the timeout around the whole retry (`policies/timeout.md`) | The pages match the tests, in every language |
| R1-TEST-2 | One test runs the same failing operation with the breaker inside and outside the retry | It records three failures inside, one outside |
| R2-METRICS-1 | The acceptance test in both metrics modules: an operation fails twice and succeeds on the third attempt | One logical call, three attempts and a success can be read from the metrics |
| R2-METRICS-2 | Attempts are a metric of their own, added beside the existing metrics: the duration of each attempt with its number, apart from the logical call, as Polly reports them (OpenTelemetry has no convention for this beyond HTTP's `http.request.resend_count`). Code generated before 1.4.0 reports no attempts | The acceptance test reads three attempts without a formula; no metric changes |
| R2-METRICS-3 | The metrics contract lists every transition and every reason a retry or a hedge gives up | `contract/metrics.txt` has them |
| R2-POLICY-1 | A timeout per attempt and a bound on the whole operation on one method, through the [deadlines](roadmap.md#deadlines) planned for 1.5.0; an attempt that cannot finish before the deadline does not start | Tests with a `ManualClock`, and the time budget's worst case knows it |
| R2-POLICY-2 | `Pipeline` takes an order, like `@PolicyOrder` | `Pipeline` and generated code behave the same in every order |
| R2-COMPILER-1 | Every compile error says how to fix it, or links to its section of the error reference | A test checks every code |
| R2-COMPILER-2 | **Notes.** The processor reports a finding the project did not ask to enforce as a note, not as an error; today it reports only errors. An option, named in its pull request, turns notes into errors | A test shows a note that leaves the build passing, and the option making it fail |
| R2-CONTRACT-1 | **The contract.** `@ResilienceContract(maxLatency, maxAttempts, maxConcurrency, sideEffects)` states what a method expects of its policies. It is checked against them at compile time, with the values as written and the defaults, and again when an instance is created, with its resolved configuration, as time budgets are ([R4C-REG-010](errors.md#r4c-reg-010)). `@TimeBudget` stays as its short form for `maxLatency`. `maxAttempts` counts the attempts that can start: those of the method's retry or hedge, fewer when its deadline cuts them (R2-POLICY-1); `maxConcurrency` is met only by a bulkhead or an adaptive limit no larger. Breaking a clause fails the build: the team asked for it | Tests: three attempts break `maxAttempts = 2` even when the time fits; a named `config` that raises the attempts fails when the instance is created |
| R2-CONTRACT-2 | **Side effects.** `sideEffects` is `NONE`, `IDEMPOTENT`, `NON_IDEMPOTENT` or, by default, `UNKNOWN`, like protobuf's `idempotency_level`. A retry or a hedge on a `NON_IDEMPOTENT` method fails the build; a retry on a method whose contract leaves it `UNKNOWN` gets a note (R2-COMPILER-2). A hedge already declares its method idempotent | A hedge on a `NON_IDEMPOTENT` method fails; a retry on an `UNKNOWN` one passes with a note |

## 2.0: the plan as the product :id=line-2

The plan stops being an opt-in JSON file and becomes the contract between the code, the build and the telemetry. There
are two plans: the one the compiler writes, with what the annotations say, and the one an instance has once its
configuration is resolved, which only exists at run time.

| ID | Task | Ships | Done when |
|---|---|---|---|
| R2-PLAN-1 | **The compiled plan**, written for every protected type: the effective order, the values as written, the worst case, the contract and the margin of each clause, each policy's key (its kind and its registry key), and whether configuration can still change each policy (a named `config`, configuration keys). No defaults: a default that changes would rewrite every plan on an upgrade ([design](design.md#manifest)) | 1.x opt-in, 2.0 default | The plan's format is documented and checked by a contract test |
| R2-PLAN-2 | **A plan check** for any build: a `testkit` assertion compares a project's plans with a committed baseline and names each change ("`search`: worst case 3.6s → 7.2s"). How it finds the plans is decided in its pull request, since listing resources on a class path is not portable | 1.x opt-in, on the current manifest | A policy change cannot reach a release without showing up in its pull request |
| R2-PLAN-3 | **The resolved plan**: the values an instance has once created, from its snapshot, readable from the registry and the endpoints, next to the compiled plan | 1.x opt-in | A test shows a configured value that differs from the annotation in both plans |
| R2-METRICS-4 | Every metric's `name` tag is a registry key found in the plan, joined by kind and key | 1.x | A test joins the metrics of a running example to its plan |

What 2.0 breaks, the only change incompatible with 1.x:

- The manifest becomes the compiled plan: written by default, still JSON, with a new `format`. `-Ar4c.manifest=false`
  still turns it off, and the migration guide lists what changes between formats 1 and 2.

What 2.0 keeps, by decision:

- Code generated by a 1.x processor runs on a 2.x runtime. This keeps, for the whole 2.x line, the members of
  `dev.resilience4cata.generated` and the configuration builders that generated code calls. Classes generated before
  1.4.0 report no call or attempt counts, and a library with no plan is left out of the analysis of 3.0.
- Metric names and tags. New metrics, such as attempts, are added in 1.x; 2.0 removes none, so dashboards and alerts
  keep working.
- Everything else [compatibility](reference/compatibility.md) lists: the annotations, the configuration keys, the Java
  API, the error codes, the endpoints' JSON, the integrations' properties, and Java 21 as the minimum.

### When 2.0 starts :id=gate-2

2.0 makes the compiled plan the default once its opt-in has been used. The owner reviews these signals about six months
after 1.4.0 (mid-2027); until most are met, the plan stays an opt-in in 1.x:

- Three or more organisations outside the project run resilience4cata in a pilot or in production.
- Ten or more issues or discussions opened by people other than the owner, some about plans or analysis.
- A second person with merge or release rights.
- Projects that use the plan check (R2-PLAN-2), counted from issues or code search.
- At least one reported bug or incident that the plan or its analysis would have caught.

## 3.0: reasoning about the system :id=line-3

The compiler explains consequences, not only errors. The checks are listed in the order of their evidence; each ships
first as an opt-in note in 1.x or 2.x. When a method has a contract, a check measures against its clause and a breach
fails the build; without one, the check is a note.

| ID | Task | Evidence | Done when |
|---|---|---|---|
| R3-ANALYSIS-2 | **Load.** The plan says how many calls the service behind a method can receive for one logical call: the attempts of its retry or of its hedge (never both on one method), and fewer when an outer bound cuts them | Retries at several layers multiply: the SRE book and AWS show 64× and 243×, and retry storms are in more than half of the metastable incidents studied | Known cases give known numbers in the plan's tests |
| R3-ANALYSIS-5 | **Budgets.** A retry or a hedge without a load budget is reported, ahead of a missing jitter: backoff spreads retries but does not bound their load | Most retry bugs found in open-source systems are missing caps and delays (WASABI); backoff does not limit load under overload (Brooker); gRPC throttles retries with a token bucket | A retry with no budget gets a note; one with a budget does not |
| R3-ANALYSIS-1 | **Time.** Every remote call has a timeout; a timeout per attempt fits inside the bound of the whole operation; a breaker's window is at least twice the attempt timeout, as .NET's HTTP resilience handler checks; when an outer bound cuts what the inner policies could take, the build says so, with the sum and the cut | 81% of the timeout bugs studied in cloud systems are missing or misused timeouts (TFix) | The example below reports 700 ms possible and a cut at 500 ms |
| R3-ANALYSIS-3 | **Semantics.** The plan says what each policy observes given its place: a breaker that records each attempt or the whole operation, a fallback that hides a rejection | Library documentation, no incident study: a lint, not a headline | The values change with `@PolicyOrder` |
| R3-ANALYSIS-4 | **Across methods, at run time.** With the deadlines of 1.5.0, a protected call made inside another one is seen when it happens: its depth and the calls it multiplies are reported as a metric. The plan can also be exported as a call graph for tools that see the network and the mesh, which the plan does not | Retries layered across services are the costliest case above; the processor cannot see which method calls which | An example with two protected types reports a nested retry at run time |
| R3-DERIVE-1 | **Derived values.** With a contract, a value left unwritten that follows from it by arithmetic is derived and printed in the plan as if written: under `maxLatency = "300ms"`, two attempts with one wait of 50 ms give a `@Timeout` with no value (300 − 50) / 2 = 125 ms each. A value that needs data, such as a hedge delay from the latency or attempts from an availability target, is not derived | Good timeouts come from measured percentiles, such as the service's p99.9 (Brooker), which a compiler does not see; arithmetic it can do | The plan shows a derived value, and a change to the contract changes it |
| R3-ADAPT-1 | **Adaptation within the contract.** At run time a policy moves only inside what the plan allows: it skips an attempt that cannot finish before the deadline, stops retrying when its budget is spent, and an adaptive limit moves between its `minLimit` and the contract's ceiling with the algorithms it already has (Gradient2, with its exponential average, and AIMD). Each decision is an event and a metric | gRPC stops attempts at the deadline and throttles retries with tokens, as Finagle and the AWS SDKs do; the adaptive modes that reshape work are marked experimental (the AWS SDKs' adaptive mode, Envoy's adaptive concurrency), and breakers can oscillate (Brooker) | The plan's worst case bounds every run of R3-SIM-1 |
| R3-ADAPT-2 | **Shadow mode.** An adaptive limit computes its limit and reports it without enforcing it: "would have lowered the limit to 60" is an event and a metric, while the calls keep the active policy | Adaptive concurrency is marked experimental where it is offered (Envoy); a team sees what a controller would do before it rejects a call | A test shows the shadow limit falling under load while no call is rejected |
| R3-ADAPT-3 | **Replay.** `testkit` plays a limit algorithm over a recorded series of window observations (average latency, calls in flight, drops), with a `ManualClock`, and lists each decision and whether it stayed within the contract. Recording takes one event per window, opt-in. What a change would do to latency still needs a controlled test | A controller's reaction depends on the sequence it sees; a recorded sequence makes it reproducible | A replay reproduces the decisions of a recorded run, one by one |
| R3-ADAPT-4 | **Algorithms of a team's own.** A public interface for limit algorithms (`ResilienceAlgorithm`; the name is decided in its pull request), `@Experimental`, called once per window and never on a call. The library still clamps its result between `minLimit` and the contract's ceiling, so a team can try a PID or another controller without the library promising it | Netflix's concurrency-limits exposes its algorithms through a `Limit` interface | An algorithm written in a test runs in shadow mode and in a replay, and a result above the ceiling is clamped |
| R3-SIM-1 | **Worst case, played.** `testkit` runs the generated code of a type against a failing implementation the test writes, with a `ManualClock`, and lists the timeline: each attempt, wait and cut. It enumerates the worst case; it does not simulate load or outages, which depend on traffic the plan does not have | Metastable failures depend on load, the number of clients and cycles between services | The timeline matches the plan's worst case, by test |
| R3-TRACE-1 | **Traceability.** For one operation of `examples`: the declared policy, what the compiler checked, the plan, the generated code, the test and the metrics, joined by its registry key | — | One test crosses the six steps |
| R3-TRACE-2 | **Conformance.** A `testkit` assertion that observed attempts and latency stay within what the plan allows; in production, the same comparison finds amplification that no budget bounds | — | A bound exceeded fails the test with the plan's numbers |

What 3.0 breaks: nothing planned yet. Its work ships in 2.x minor versions, and 3.0 is made only if one of them needs a
break.

## One operation through the three lines :id=example

`quotePrice()` makes three attempts, gives each 200 ms, waits 50 ms between them, and the whole operation must end
within 500 ms.

- **Today (1.4.0).** The two timeouts cannot be declared together. With `@TimeBudget("500ms")` instead, the build fails
  with [R4C-BUD-001](errors.md#r4c-bud-001) and shows the sum: 3 × 200 ms + 50 ms + 50 ms = 700 ms. With
  `@PolicyOrder({TIMEOUT, RETRY})` the worst case is the outer timeout, and the 700 ms are not shown.
- **Later 1.x minors, opt-in.** The deadline makes the policy declarable as meant. A note explains that the attempts
  could take 700 ms, that the deadline cuts them at 500 ms, and that the third attempt never starts
  (200 + 50 + 200 + 50 = 500 ms): the service behind receives at most two calls per quote. If the retry has no budget,
  another note says so. With `@ResilienceContract(maxLatency = "500ms", maxAttempts = 2)` the build passes, and a
  later pull request that lowers the time per attempt to 100 ms fails it: 100 + 50 + 100 + 50 + 100 = 400 ms, so the
  third attempt fits and the service could receive three calls, though the time still fits.
- **2.0.** The plan is written by default, with the contract and the margin of each clause, so a reviewer sees in the
  pull request how close a change brings the operation to its limits.
- **3.0.** When a caller with its own retry of three calls `quotePrice()`, the run-time check reports the nesting: up to
  six calls to the service for one call of the caller, three times what the method's contract allows on its own. The
  metrics confirm it in production.

## Out of scope :id=out-of-scope

- Dashboards and alerts.
- Changing configuration at run time ([not planned](roadmap.md#not-planned)).
- Proxies, agents, bytecode weaving or reflection.
- Reading method bodies or building a call graph at compile time.
- Simulating load or outages: chaos and load-testing tools do that with real traffic.
- Policies synthesized from objectives, such as an availability target: when failures are correlated, retries add load
  and no availability, and good values need the latency, error rate and capacity of the service behind. A team's own
  numbers go in [bundles](guides/bundles.md).
- Adaptation that adds work or tunes itself toward an objective, such as the estimated chance that an attempt succeeds.
- Choosing a set of policies at run time: the layers are compiled, and configuration changes only their values.
- Built-in controllers without published evidence for concurrency limits, such as PID or model-predictive control: MPC
  needs a model of the system that the library does not have. A team can plug in its own (R3-ADAPT-4).
- A constraint solver: the contract's clauses are checked with arithmetic.
- Monte Carlo over latency and failure distributions: its results are the distributions someone assumed. R3-SIM-1
  enumerates the worst case instead.

## Sources :id=sources

- Google, *Site Reliability Engineering*, "Addressing Cascading Failures":
  https://sre.google/sre-book/addressing-cascading-failures/
- M. Brooker, "Timeouts, retries and backoff with jitter", Amazon Builders' Library:
  https://builder.aws.com/content/3EumjoZascWd1oZiEgL8ORlv3qE/timeouts-retries-and-backoff-with-jitter
- M. Brooker, "Fixing retries with token buckets and circuit breakers" and "What is backoff for?":
  https://brooker.co.za/blog/2022/02/28/retries.html and https://brooker.co.za/blog/2022/08/11/backoff.html
- L. Huang et al., "Metastable Failures in the Wild", OSDI 2022:
  https://www.usenix.org/conference/osdi22/presentation/huang-lexiang
- B. Stoica et al., retry bugs and the WASABI tool, SOSP 2024: https://github.com/bastoica/wasabi
- T. Dai et al., TFix+ and the study of timeout bugs in cloud systems: https://arxiv.org/abs/2110.04101
- gRPC A6, client retries and retry throttling: https://github.com/grpc/proposal/blob/master/A6-client-retries.md
- Polly telemetry, and the checks of .NET's HTTP resilience handler: https://www.pollydocs.org/advanced/telemetry.html
  and https://learn.microsoft.com/en-us/dotnet/core/resilience/http-resilience
- The checks of .NET's HTTP resilience handler, in its source:
  https://source.dot.net/Microsoft.Extensions.Http.Resilience/Resilience/Internal/Validators/HttpStandardResilienceOptionsCustomValidator.cs.html
- protobuf, `MethodOptions.idempotency_level`:
  https://protobuf.dev/reference/java/api-docs/com/google/protobuf/DescriptorProtos.MethodOptions.IdempotencyLevel.html
- Retry modes of the AWS SDKs, and the adaptive one marked experimental:
  https://docs.aws.amazon.com/sdkref/latest/guide/feature-retry-behavior.html and
  https://docs.aws.amazon.com/general/latest/gr/api-retries.html
- Envoy's adaptive concurrency filter:
  https://www.envoyproxy.io/docs/envoy/latest/configuration/http/http_filters/adaptive_concurrency_filter
- Netflix concurrency-limits, Gradient2, AIMD and the `Limit` interface: https://github.com/Netflix/concurrency-limits
- Finagle, retry budgets and timeouts: https://twitter.github.io/finagle/guide/Clients.html
- OpenTelemetry HTTP semantic conventions (`http.request.resend_count`):
  https://opentelemetry.io/docs/specs/semconv/http/http-spans/
