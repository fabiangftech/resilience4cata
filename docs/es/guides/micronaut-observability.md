# Micronaut: métricas y salud

Lo que Micronaut obtiene del registro: métricas, salud y una vista de cada instancia.

## Métricas, salud y el endpoint :id=management

- **Métricas**: con `resilience4cata-micrometer` en el class path y un bean `MeterRegistry` (de
  `micronaut-micrometer-core`), los [medidores de Micrometer](micrometer.md) se registran automáticamente. Las
  llamadas exitosas no publican eventos, así que no cuestan nada.
- **Salud**: con `micronaut-management`, el indicador de salud `resilience4cata` informa de cada circuit breaker
  (estado, tasas de fallos y de llamadas lentas, llamadas en la ventana). Se mantiene **UP** con breakers abiertos:
  un breaker abierto es la aplicación protegiéndose de una dependencia que falla, no un motivo para reiniciarla ni
  sacarla del balanceo de carga. Lista los breakers que deben ponerlo en DOWN (UNKNOWN mientras están semiabiertos)
  en `resilience4cata.micronaut.health.down-when-open` (`*` para todos). No es `@Liveness` ni `@Readiness`, así
  que solo cuenta en `/health`.
- **Endpoint**: `GET /resilience4cata` devuelve `registry.snapshot()` como JSON ([su forma](observability.md#snapshots)), y
  `GET /resilience4cata/{instance}` las políticas de un id de instancia. Los últimos eventos son un endpoint aparte ([historial de eventos](#events)). Como los
  endpoints del propio Micronaut, es sensible por defecto: configúralo con `endpoints.resilience4cata.enabled` y
  `endpoints.resilience4cata.sensitive`.
- **Forzar la apertura de un breaker, o reiniciarlo**: `POST /resilience4cata/{instance}` con
  `{"circuitBreaker": "force-open"}` llama a `forceOpen()` del breaker, que rechaza todas las llamadas hasta un
  reinicio, y `{"circuitBreaker": "reset"}` a su `reset()`, que lo devuelve a cerrado con la ventana vacía. La
  respuesta es el snapshot de la instancia tras el cambio: 404 si ningún circuit breaker tiene ese id, 400 con otro
  valor. Como la operación de escritura del endpoint `loggers` de Micronaut, sigue siendo sensible aunque las
  lecturas no lo sean, hasta que `endpoints.resilience4cata.write-sensitive` sea `false`.

### Historial de eventos :id=events

Desde 1.4.0, `resilience4cata.micronaut.events.buffer-size` mayor que 0 guarda los últimos eventos de cada id de
instancia en un bean [`EventHistory`](observability.md#history) y agrega el endpoint `resilience4cataevents`:
`GET /resilience4cataevents` devuelve los eventos de todas las instancias y `GET /resilience4cataevents/{instance}`
los de una, del más antiguo al más reciente (404 si ninguna política tiene ese id). Como el endpoint
`resilience4cata`, es sensible por defecto.

```yaml
resilience4cata:
  micronaut:
    events:
      buffer-size: 50
endpoints:
  resilience4cataevents:
    sensitive: false
```

Cada evento tiene su `id`, `type` (`Retry.Retrying`, `CircuitBreaker.StateTransition`, …), `time` y sus campos
([el JSON](observability.md#history)). El valor por defecto, 0, no guarda nada y no tiene endpoint, porque el
historial hace que cada rechazo, retry y fallback asigne su evento y conserva las fallas que contiene
([costo y memoria](observability.md#history)). Un valor que no es un número de 0 o más hace fallar el arranque
([`R4C-MN-006`](../errors.md#r4c-mn-006)). El historial usa el bean `Ticker` de la aplicación cuando hay uno. Un
registro propio (`@Replaces(ResilienceRegistry.class)`) construido a partir del `ResilienceRegistry.Builder` inyectado
lo llama; uno construido con `ResilienceRegistry.builder()` debe registrarlo
(`.listen(ResilienceEvent.class, history)`), si no, el endpoint queda vacío, y el arranque registra una advertencia.

### OpenTelemetry :id=opentelemetry

El módulo solo vincula Micrometer. Para exportar en su lugar las [métricas de OpenTelemetry](opentelemetry.md),
añade `dev.resilience4cata:resilience4cata-opentelemetry` y estos beans a una `@Factory`, junto a tu bean
`OpenTelemetry`:

<!-- snippet: micronaut-opentelemetry -->
```java
@Singleton
@Bean(preDestroy = "close")
OpenTelemetryMetrics resilienceMetrics(OpenTelemetry openTelemetry) {
    return OpenTelemetryMetrics.create(openTelemetry);
}

@Singleton
BeanCreatedEventListener<ResilienceRegistry.Builder> resilienceCounters(OpenTelemetryMetrics metrics) {
    return event -> metrics.register(event.getBean()); // the counters' listener, before the registry is built
}

@Singleton
BeanCreatedEventListener<ResilienceRegistry> resilienceGauges(OpenTelemetryMetrics metrics) {
    return event -> {
        metrics.bindTo(event.getBean()); // the gauges, read at each collection
        return event.getBean();
    };
}
```

El primer listener registra el listener de los contadores en el builder antes de construir el registry, el segundo
vincula los gauges cuando se crea el registry, y `preDestroy = "close"` elimina los gauges cuando el contexto se
detiene. Si Micrometer también está en el class path, pon `resilience4cata.micronaut.metrics.enabled=false` para
que los eventos no se cuenten dos veces.
