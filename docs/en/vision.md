# Toward 2.0 and 3.0: a compiler of resilience policies :id=vision

resilience4cata started as a resilience library with no proxies: an annotation processor writes the code that a
framework would otherwise build at run time. Because the processor sees every policy of a method before the code
runs, it can do more than a library: check the policies, explain what they add up to, and tie each one to what is
observed in production. This page plans that direction over the next two major versions.

The [roadmap](roadmap.md) covers what Resilience4j has and the work of the 1.x line; this page covers what comes after.
Each decision here is a proposal until its pull request starts: the owner confirms or changes it there. A task built is
marked done here, with its pull request's number.

## The idea :id=idea

A protected method goes through six steps: **declare → validate → plan → generate → prove → observe**. Most of them
exist today, but the plan stays inside the processor and the telemetry does not know about it.

| Step | Today (1.4.0) | State |
|---|---|---|
| Declare | Policy annotations, [bundles](guides/bundles.md), `@PolicyOrder` | Released |
| Validate | `R4C-*` errors at compile time ([error codes](errors.md)) | Released |
| Plan | The order of the layers, the worst case of a [time budget](policies/README.md#time-budget), the [manifest](guides/configuration.md#manifest) | Opt-in, attributes as written only |
| Generate | Straight-line code per method, `<Type>$Resilient` | Released |
| Prove | End-to-end tests with a `ManualClock` | Inside this repository only |
| Observe | [Micrometer](guides/micrometer.md) and [OpenTelemetry](guides/opentelemetry.md) metrics | Not linked to the plan |

Being more than a library means making **the compiled plan the product**: something a team reads, compares between
versions, reasons about and checks against what runs. The runtime in `core` stays, as the engine that executes the plan.

## The rules :id=rules

- **Real major versions.** 2.0 and 3.0 are majors in the sense of [compatibility](reference/compatibility.md): each may
  break what the previous line kept. A break is listed in the major's section below before its work starts, and comes
  with a migration guide.
- **Opt-in first, default in the major.** What a major turns on by default ships first as an opt-in in a minor version
  of the line before (marked `@Experimental` while it settles), so that it is used before it becomes the default.
- **The hot path stays as it is.** No allocation on success, no lock, no clock read that a feature does not need, JMH
  numbers before and after for any change to a policy. Analysis happens at compile time and when an instance is
  created, never on a call.
- **Measured, not promised.** No cost or speed is claimed before it is measured ([benchmarks](benchmarks.md)).
- **The library ends at telemetry.** It emits metrics; dashboards and alerts belong to Grafana and the like.
- **What an annotation processor can see.** A processor that runs on javac and on ecj, as this one is tested to, sees
  signatures, not method bodies. Analysis across methods therefore comes from combining plans and from deadlines at
  run time, never from reading the call graph.

## 1.x: the execution engine :id=line-1

Done: the eight policies, sync, async and Reactor ([policies](policies/README.md)); their semantics pinned by tests
(what an attempt is, what is retried, a timeout per attempt or around the retry, what is cancelled, what a breaker
records); bundles and `@PolicyOrder` (1.3.0); time budgets and the manifest (1.4.0).

What is left for 1.x, compatible with it:

| ID | Task | Done when |
|---|---|---|
| R1-TEST-1 | The docs say what the tests prove: cancelling an async call reaches the delegate (`design.md`), the timeout's layer number and the timeout around the whole retry (`policies/timeout.md`) | The pages match the tests, in every language |
| R1-TEST-2 | One test runs the same failing operation with the breaker inside and outside the retry | It records three failures inside, one outside |
| R2-METRICS-1 | The acceptance test in both metrics modules: an operation fails twice and succeeds on the third attempt | One logical call, three attempts and a success can be read from the metrics |
| R2-METRICS-2 | Attempts are a metric of their own, apart from logical calls, added beside the existing metrics | The acceptance test reads three attempts without a formula; no metric changes |
| R2-METRICS-3 | The metrics contract lists every transition and every reason a retry or a hedge gives up | `contract/metrics.txt` has them |
| R2-POLICY-1 | A timeout per attempt and a bound on the whole operation on one method, through the [deadlines](roadmap.md#deadlines) planned for 1.5.0 | Tests with a `ManualClock`, and the time budget's worst case knows it |
| R2-POLICY-2 | `Pipeline` takes an order, like `@PolicyOrder` | `Pipeline` and generated code behave the same in every order |
| R2-COMPILER-1 | Every compile error says how to fix it, or links to its section of the error reference | A test checks every code |

## 2.0: the plan as the product :id=line-2

The plan stops being an opt-in JSON file and becomes the contract between the code, the build and the telemetry.

| ID | Task | Done when |
|---|---|---|
| R2-PLAN-1 | The plan is written for every protected type, with the effective order, every value (written, default, or resolved when the instance is created, each marked as such) and the instance id of each policy | The plan's format is documented and checked by a contract test |
| R2-PLAN-2 | A plan check for any build: a `testkit` assertion compares the plans on the class path with a committed baseline and names each change ("`search`: worst case 3.6s → 7.2s"; "the breaker now records once per operation") | A policy change cannot reach a release without showing up in its pull request |
| R2-METRICS-4 | Every metric's `name` tag is an instance id found in the plan | A test joins the metrics of a running example to its plan |

What 2.0 breaks, the only change incompatible with 1.x:

- The manifest becomes the plan: written by default, still JSON, with a new `format`. `-Ar4c.manifest=false` still turns
  it off, and the migration guide lists what changes between formats 1 and 2.

What 2.0 keeps, by decision:

- Code generated by a 1.x processor runs on a 2.x runtime, which tells it apart by its ABI level. Those classes run
  without a plan and are left out of the analysis of 3.0 until their library is compiled again.
- Metric names and tags. New metrics, such as attempts, are added in 1.x; 2.0 removes none, so dashboards and alerts
  keep working.
- Everything else [compatibility](reference/compatibility.md) lists: the annotations, the configuration keys, the Java
  API, the error codes, the endpoints' JSON, the integrations' properties, and Java 21 as the minimum.

## 3.0: reasoning about the system :id=line-3

The compiler explains consequences, not only errors.

| ID | Task | Done when |
|---|---|---|
| R3-ANALYSIS-1 | **Time.** When an outer bound cuts what the inner policies could take, the build says so, with the sum and the cut, instead of failing or keeping quiet | The example below reports 700 ms possible and a cut at 500 ms |
| R3-ANALYSIS-2 | **Load.** The plan says how many calls the service behind a method can receive for one logical call, attempts and hedges included | Known cases give known numbers in the plan's tests |
| R3-ANALYSIS-3 | **Semantics.** The plan says what each policy observes given its place: a breaker that records each attempt or the whole operation, a fallback that hides a rejection | The values change with `@PolicyOrder` |
| R3-ANALYSIS-4 | **Across methods.** Combining the plans of an application and its libraries shows protected calls that nest, such as a retry of three calling a retry of three: nine calls | An example across two modules reports it |
| R3-SIM-1 | **Simulation.** From a plan, `testkit` plays a scenario with a `ManualClock` ("the service is down for 30 s") and reports the calls made, when the breaker opens and when it recovers | The simulation and the real generated code agree, by test |
| R3-TRACE-1 | **Traceability.** For one operation of `examples`: the declared policy, what the compiler checked, the plan, the generated code, the test and the metrics, joined by its instance id | One test crosses the six steps |
| R3-TRACE-2 | **Conformance.** A `testkit` assertion that observed attempts and latency stay within what the plan allows | A bound exceeded fails the test with the plan's numbers |

What 3.0 may break, each to be confirmed in its pull request:

- The findings of the analysis become errors by default where 2.x reported them as notes.
- Combining plans needs plans of the 2.0 format from every library that has protected methods.

## One operation through the three lines :id=example

`quotePrice()` makes three attempts, gives each 200 ms, waits 50 ms between them, and the whole operation must end
within 500 ms.

- **1.x.** The two timeouts cannot be declared together. With `@TimeBudget("500ms")` instead, the build fails with
  [R4C-BUD-001](errors.md#r4c-bud-001) and shows the sum: 3 × 200 ms + 50 ms + 50 ms = 700 ms. With
  `@PolicyOrder({TIMEOUT, RETRY})` the worst case is the outer timeout, and the 700 ms are not shown.
- **2.0.** The policy can be declared as meant. The plan shows the 700 ms and the cut at 500 ms, and the plan check
  flags the pull request that raises the attempts to five.
- **3.0.** The build explains that the third attempt never starts (200 + 50 + 200 + 50 = 500 ms), that the service behind receives at
  most three calls per quote, and that a caller with its own retry of three would make it nine. A simulation shows it,
  and the metrics confirm it in production.

## Out of scope :id=out-of-scope

- Dashboards and alerts.
- Changing configuration at run time ([not planned](roadmap.md#not-planned)).
- Proxies, agents, bytecode weaving or reflection.
- Reading method bodies or building a call graph.
