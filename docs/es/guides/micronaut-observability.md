# Micronaut: métricas y salud

Lo que Micronaut obtiene del registro: métricas, salud y una vista de cada instancia.

## Qué añadir :id=dependencies

Cada función necesita un módulo de Micronaut, y las métricas además un módulo de resilience4cata. Las versiones vienen de la plataforma de Micronaut y del BOM de resilience4cata ([instalación](micronaut.md#install)). Cada registry de Micrometer trae `micronaut-micrometer-core`, que da el bean `MeterRegistry`.

| Para tener | Añade |
| --- | --- |
| Salud y el endpoint `resilience4cata` | `io.micronaut:micronaut-management` |
| Métricas en `/prometheus` | `dev.resilience4cata:resilience4cata-micrometer`, `io.micronaut.micrometer:micronaut-micrometer-registry-prometheus` y management ([ejemplo](#prometheus)) |
| Métricas enviadas por OTLP | `dev.resilience4cata:resilience4cata-micrometer` y `io.micronaut.micrometer:micronaut-micrometer-registry-otlp` ([OTLP](#otlp)) |
| Métricas en un SDK de OpenTelemetry que construyes tú | `dev.resilience4cata:resilience4cata-opentelemetry` y tu bean `OpenTelemetry` ([OpenTelemetry](#opentelemetry)) |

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

### Prometheus :id=prometheus

Un ejemplo completo, de las dependencias al scrape. Añade el registry de Prometheus de Micronaut, management (para el
endpoint) y el módulo:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.micronaut.micrometer:micronaut-micrometer-registry-prometheus'
    implementation 'io.micronaut:micronaut-management'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.micronaut.micrometer:micronaut-micrometer-registry-prometheus")
    implementation("io.micronaut:micronaut-management")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.micronaut.micrometer</groupId>
  <artifactId>micronaut-micrometer-registry-prometheus</artifactId>
</dependency>
<dependency>
  <groupId>io.micronaut</groupId>
  <artifactId>micronaut-management</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

Activa la exportación y abre el endpoint, que es sensible por defecto:

<!-- snippet: micronaut-prometheus-yaml -->
```yaml
micronaut:
  metrics:
    export:
      prometheus:
        enabled: true
endpoints:
  prometheus:
    sensitive: false
```

Toma un bean delante de un servicio de inventario que está caído:

<!-- snippet: micronaut-prometheus-bean -->
```java
@Singleton
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
```

Tras dos llamadas que fallan dos veces cada una y una tercera que el breaker abierto rechaza, `GET /prometheus`
contiene estas líneas. Salen de un scrape real en los tests del proyecto, sin las líneas `# HELP` y `# TYPE` ni los
demás meters de la aplicación:

<!-- snippet: micronaut-prometheus -->
```text
r4c_calls_rejected_total{kind="circuitbreaker",name="inventory"} 1.0
r4c_circuitbreaker_failure_rate_percent{name="inventory"} NaN
r4c_circuitbreaker_slow_call_rate_percent{name="inventory"} NaN
r4c_circuitbreaker_state{name="inventory",state="closed"} 0.0
r4c_circuitbreaker_state{name="inventory",state="disabled"} 0.0
r4c_circuitbreaker_state{name="inventory",state="forced_open"} 0.0
r4c_circuitbreaker_state{name="inventory",state="half_open"} 0.0
r4c_circuitbreaker_state{name="inventory",state="open"} 1.0
r4c_circuitbreaker_transitions_total{from="closed",name="inventory",to="open"} 1.0
r4c_retry_gave_up_total{name="inventory",reason="max_attempts"} 2.0
r4c_retry_gave_up_total{name="inventory",reason="not_retryable"} 1.0
r4c_retry_retries_total{name="inventory"} 2.0
```

Cada llamada reintentó una vez (`r4c_retry_retries_total`) y se rindió tras sus dos intentos (`max_attempts`). El
cuarto fallo abrió el breaker, que rechazó la tercera llamada (`r4c_calls_rejected_total`); el retry no reintenta un
rechazo, así que se rindió enseguida (`not_retryable`). La tasa de fallos es NaN mientras el breaker está abierto.
Todos los meters y sus tags están en [Micrometer](micrometer.md#metrics), y el PromQL para un dashboard en [Paneles de
Grafana](micrometer.md#grafana).

### OTLP :id=otlp

Para enviar las métricas a un collector de OpenTelemetry, añade el registry OTLP de Micronaut junto al módulo de Micrometer. Exporta los meters de Micrometer por OTLP, y con ellos los de resilience4cata, sin código:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.micronaut.micrometer:micronaut-micrometer-registry-otlp'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.micronaut.micrometer:micronaut-micrometer-registry-otlp")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.micronaut.micrometer</groupId>
  <artifactId>micronaut-micrometer-registry-otlp</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

Activa la exportación y apúntala a tu collector (la dirección por defecto de Micrometer es `http://localhost:4318/v1/metrics`):

```yaml
micronaut:
  metrics:
    export:
      otlp:
        enabled: true
        url: http://collector:4318/v1/metrics
```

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

El módulo solo conecta Micrometer, y el camino más simple a OpenTelemetry es la exportación [OTLP](#otlp) de esos meters. Las [métricas de OpenTelemetry](opentelemetry.md) son para una aplicación que registra sus métricas en un SDK de OpenTelemetry que construye ella misma, con un meter provider, su reader y su exporter. Añade el módulo:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'dev.resilience4cata:resilience4cata-opentelemetry'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("dev.resilience4cata:resilience4cata-opentelemetry")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-opentelemetry</artifactId>
</dependency>
```

<!-- tabs:end -->

y estos beans a una `@Factory`, junto a tu bean `OpenTelemetry`:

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
