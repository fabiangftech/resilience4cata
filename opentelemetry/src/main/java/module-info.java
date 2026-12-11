/**
 * OpenTelemetry for resilience4cata: {@link dev.resilience4cata.opentelemetry.OpenTelemetryMetrics}
 * turns the registry's events into counters and reads its snapshots into asynchronous gauges, and
 * {@link dev.resilience4cata.opentelemetry.OpenTelemetryContextPropagator} carries the current context into the work
 * the policies start on another thread. Depends on {@code core} and the OpenTelemetry API only; bring your own SDK.
 */
@SuppressWarnings({"requires-automatic", "requires-transitive-automatic"}) // the OpenTelemetry API has no module-info
@org.jspecify.annotations.NullMarked
module dev.resilience4cata.opentelemetry {
    requires transitive dev.resilience4cata.core;
    requires transitive io.opentelemetry.api;
    requires io.opentelemetry.context; // OpenTelemetryContextPropagator: Context, which the API depends on

    exports dev.resilience4cata.opentelemetry;
}
