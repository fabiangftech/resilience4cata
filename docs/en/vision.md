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
| Declare | Policy annotations, [bundles](guides/bundles.md), `@PolicyOrder` | Released |
| Validate | `R4C-*` errors at compile time ([error codes](errors.md)) | Released |
| Plan | The order of the layers, the worst case of a [time budget](policies/README.md#time-budget), the [manifest](guides/configuration.md#manifest) | Opt-in: the attributes as written, and the worst case |
| Generate | Straight-line code per method, `<Type>$Resilient` | Released |
| Prove | `testkit` and its `ManualClock` ([testing](guides/testing.md)) | Released; scenarios over generated code exist only in this repository's tests |
| Observe | [Micrometer](guides/micrometer.md) and [OpenTelemetry](guides/opentelemetry.md) metrics | Not linked to the plan |

Being more than a library means making **the compiled plan the product**: something a team reads, compares between
versions, reasons about and checks against what runs. No other library or proxy publishes such a plan from the code:
.NET's Polly checks that its strategies agree with each other, but at run time and in a fixed pipeline, and service
meshes bound retries with budgets at run time without analysing them first. The runtime in `core` stays, as the engine
that executes the plan.

## The rules :id=rules

- **Real major versions, started by conditions, not by a date.** 2.0 and 3.0 are majors in the sense of
  [compatibility](reference/compatibility.md): each may break what the previous line kept. A break is listed in the
  major's section below before its work starts, and comes with a migration guide. A major starts only when
  [its conditions](#gate-2) are met, and is not made without a break that needs it.
- **Opt-in first, default in the major.** What a major turns on by default ships first as an opt-in in a minor version
  of the line before (marked `@Experimental` while it settles), so that it is used before it becomes the default.
- **Evidence first.** Checks are built in the order of the evidence that they prevent incidents, and report a finding
  as a note: a build fails on a finding only when the project asks for it.
- **The hot path stays as it is.** No allocation on success, no lock, no clock read that a feature does not need, JMH
  numbers before and after for any change to a policy. Analysis happens at compile time and when an instance is
  created, never on a call.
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

## 2.0: the plan as the product :id=line-2

The plan stops being an opt-in JSON file and becomes the contract between the code, the build and the telemetry. There
are two plans: the one the compiler writes, with what the annotations say, and the one an instance has once its
configuration is resolved, which only exists at run time.

| ID | Task | Ships | Done when |
|---|---|---|---|
| R2-PLAN-1 | **The compiled plan**, written for every protected type: the effective order, the values as written, the worst case, each policy's key (its kind and its registry key), and whether configuration can still change each policy (a named `config`, configuration keys). No defaults: a default that changes would rewrite every plan on an upgrade ([design](design.md#manifest)) | 1.x opt-in, 2.0 default | The plan's format is documented and checked by a contract test |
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
first as an opt-in note in 1.x or 2.x.

| ID | Task | Evidence | Done when |
|---|---|---|---|
| R3-ANALYSIS-2 | **Load.** The plan says how many calls the service behind a method can receive for one logical call: the attempts of its retry or of its hedge (never both on one method), and fewer when an outer bound cuts them | Retries at several layers multiply: the SRE book and AWS show 64× and 243×, and retry storms are in more than half of the metastable incidents studied | Known cases give known numbers in the plan's tests |
| R3-ANALYSIS-5 | **Budgets.** A retry or a hedge without a load budget is reported, ahead of a missing jitter: backoff spreads retries but does not bound their load | Most retry bugs found in open-source systems are missing caps and delays (WASABI); backoff does not limit load under overload (Brooker); gRPC throttles retries with a token bucket | A retry with no budget gets a note; one with a budget does not |
| R3-ANALYSIS-1 | **Time.** Every remote call has a timeout; a timeout per attempt fits inside the bound of the whole operation; a breaker's window is at least twice the attempt timeout, as Polly checks; when an outer bound cuts what the inner policies could take, the build says so, with the sum and the cut | 81% of the timeout bugs studied in cloud systems are missing or misused timeouts (TFix) | The example below reports 700 ms possible and a cut at 500 ms |
| R3-ANALYSIS-3 | **Semantics.** The plan says what each policy observes given its place: a breaker that records each attempt or the whole operation, a fallback that hides a rejection | Library documentation, no incident study: a lint, not a headline | The values change with `@PolicyOrder` |
| R3-ANALYSIS-4 | **Across methods, at run time.** With the deadlines of 1.5.0, a protected call made inside another one is seen when it happens: its depth and the calls it multiplies are reported as a metric. The plan can also be exported as a call graph for tools that see the network and the mesh, which the plan does not | Retries layered across services are the costliest case above; the processor cannot see which method calls which | An example with two protected types reports a nested retry at run time |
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
  another note says so.
- **2.0.** The plan is written by default, and the plan check flags the pull request that raises the attempts to five.
- **3.0.** When a caller with its own retry of three calls `quotePrice()`, the run-time check reports the nesting: up to
  six calls to the service for one call of the caller. The metrics confirm it in production.

## Out of scope :id=out-of-scope

- Dashboards and alerts.
- Changing configuration at run time ([not planned](roadmap.md#not-planned)).
- Proxies, agents, bytecode weaving or reflection.
- Reading method bodies or building a call graph at compile time.
- Simulating load or outages: chaos and load-testing tools do that with real traffic.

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
- OpenTelemetry HTTP semantic conventions (`http.request.resend_count`):
  https://opentelemetry.io/docs/specs/semconv/http/http-spans/
