# Spring Boot: métricas y salud

Lo que Spring Boot obtiene del registro: métricas, salud y una vista de cada instancia.

## Métricas, salud y el endpoint :id=actuator

- **Métricas**: con `resilience4cata-micrometer` en el class path y un bean `MeterRegistry` (el de Spring Boot
  Actuator), los [medidores de Micrometer](micrometer.md) se registran solos. Las llamadas exitosas no publican
  eventos, así que no cuestan nada. No hay observaciones por llamada (`ObservationRegistry`): una por llamada
  reservaría memoria y leería el reloj en cada éxito.
- **Salud**: el indicador de salud `resilience4cata` informa de cada circuit breaker (estado, tasas de fallos y
  de llamadas lentas, llamadas en la ventana). Sigue **UP** con breakers abiertos: un breaker abierto es la
  aplicación protegiéndose de una dependencia que falla, no un motivo para reiniciarla ni sacarla del balanceo.
  Lista los breakers que deben ponerlo DOWN (UNKNOWN mientras están semiabiertos) en
  `resilience4cata.spring.health.down-when-open` (`*` para todos). No forma parte de los grupos liveness ni
  readiness salvo que lo añadas.
- **Endpoint**: `GET /actuator/resilience4cata` devuelve `registry.snapshot()` como JSON ([su forma](observability.md#snapshots)), y
  `GET /actuator/resilience4cata/{instance}` las políticas de un id de instancia. Los últimos eventos son un endpoint
  aparte ([historial de eventos](#events)). Exponlo como cualquier endpoint: `management.endpoints.web.exposure.include=health,resilience4cata`.
- **Forzar la apertura de un breaker, o reiniciarlo**: `POST /actuator/resilience4cata/{instance}` con
  `{"circuitBreaker": "force-open"}` llama a `forceOpen()` del breaker, que rechaza todas las llamadas hasta un
  reinicio, y `{"circuitBreaker": "reset"}` a su `reset()`, que lo devuelve a cerrado con la ventana vacía. La
  respuesta es el snapshot de la instancia tras el cambio: 404 si ningún circuit breaker tiene ese id, 400 con otro
  valor. El acceso al endpoint es de solo lectura por defecto, así que la operación solo responde con
  `management.endpoint.resilience4cata.access=unrestricted`. Mantenla detrás de la seguridad del actuator.

### Historial de eventos :id=events

Desde 1.4.0, `resilience4cata.spring.events.buffer-size` mayor que 0 guarda los últimos eventos de cada id de
instancia en un bean [`EventHistory`](observability.md#history) y agrega el endpoint `resilience4cataevents`, de solo
lectura: `GET /actuator/resilience4cataevents` devuelve los eventos de todas las instancias y
`GET /actuator/resilience4cataevents/{instance}` los de una, del más antiguo al más reciente (404 si ninguna política
tiene ese id).

```properties
resilience4cata.spring.events.buffer-size=50
management.endpoints.web.exposure.include=health,resilience4cata,resilience4cataevents
```

```json
{"events": [
  {"id": "payments", "type": "Retry.Retrying", "time": "2027-01-12T09:30:01.204Z", "attempt": 1, "delay": "PT0.2S",
   "failure": {"type": "java.net.ConnectException", "message": "Connection refused"}},
  {"id": "payments", "type": "CircuitBreaker.StateTransition", "time": "2027-01-12T09:30:01.731Z", "from": "CLOSED", "to": "OPEN"}
]}
```

El valor por defecto, 0, no guarda nada y no tiene endpoint: los endpoints de eventos de Resilience4j están encendidos
por defecto, estos no, porque el historial hace que cada rechazo, retry y fallback asigne su evento y conserva las
fallas que contiene ([costo y memoria](observability.md#history)). Un tamaño negativo hace fallar el arranque
([`R4C-SPR-007`](../errors.md#r4c-spr-007)). El historial usa el bean `Ticker` de la aplicación cuando hay uno, así
que sigue a un reloj manual en los tests; un bean `EventHistory` propio lo reemplaza. Con un bean `ResilienceRegistry`
propio, registra el historial en él (`.listen(ResilienceEvent.class, history)`): si no, el endpoint queda vacío, y el
arranque registra una advertencia.

### OpenTelemetry :id=opentelemetry

La autoconfiguración solo vincula Micrometer. Para exportar en su lugar las [métricas de OpenTelemetry](opentelemetry.md),
añade `dev.resilience4cata:resilience4cata-opentelemetry` y tres beans junto a tu bean `OpenTelemetry`:

<!-- snippet: spring-opentelemetry -->
```java
@Bean
OpenTelemetryMetrics resilienceMetrics(OpenTelemetry openTelemetry) {
    return OpenTelemetryMetrics.create(openTelemetry); // closed with the context
}

@Bean
ResilienceRegistryCustomizer resilienceCounters(OpenTelemetryMetrics metrics) {
    return metrics::register; // the counters' listener, before the registry is built
}

@Bean
SmartInitializingSingleton resilienceGauges(OpenTelemetryMetrics metrics, ResilienceRegistry registry) {
    return () -> metrics.bindTo(registry); // the gauges, read at each collection
}
```

El customizer registra el listener de los contadores antes de construir el registry, los gauges se vinculan cuando
ya existen todos los singletons, y el bean de métricas se cierra con el contexto, lo que elimina los gauges. Si
Micrometer también está en el class path, pon `resilience4cata.spring.metrics.enabled=false` para que los eventos
no se cuenten dos veces.
