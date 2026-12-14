# Spring Boot: métricas y salud

Lo que Spring Boot obtiene del registro: métricas, salud y una vista de cada instancia.

## Qué añadir :id=dependencies

Cada función necesita una parte de Spring Boot, y las métricas además un módulo de resilience4cata. Las versiones vienen de Spring Boot y del BOM de resilience4cata ([instalación](spring.md#install)).

| Para tener | Añade |
| --- | --- |
| Salud y el endpoint `resilience4cata` | `org.springframework.boot:spring-boot-starter-actuator` |
| Métricas en `/actuator/prometheus` | `dev.resilience4cata:resilience4cata-micrometer`, el starter de Actuator y `io.micrometer:micrometer-registry-prometheus` ([ejemplo](#prometheus)) |
| Métricas enviadas por OTLP | `dev.resilience4cata:resilience4cata-micrometer` y `org.springframework.boot:spring-boot-starter-opentelemetry` ([OTLP](#otlp)) |
| Métricas en un SDK de OpenTelemetry que construyes tú | `dev.resilience4cata:resilience4cata-opentelemetry` y un bean `SdkMeterProvider` ([OpenTelemetry](#opentelemetry)) |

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

### Prometheus :id=prometheus

Un ejemplo completo, de las dependencias al scrape. Añade Actuator, el registry de Prometheus de Micrometer y el
módulo:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'org.springframework.boot:spring-boot-starter-actuator'
    implementation 'io.micrometer:micrometer-registry-prometheus'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("io.micrometer:micrometer-registry-prometheus")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
<dependency>
  <groupId>io.micrometer</groupId>
  <artifactId>micrometer-registry-prometheus</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

Expón el endpoint del scrape:

<!-- snippet: spring-prometheus-properties -->
```properties
management.endpoints.web.exposure.include=health,prometheus
```

Toma un bean delante de un servicio de inventario que está caído:

<!-- snippet: spring-prometheus-bean -->
```java
@Service
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
```

Tras dos llamadas que fallan dos veces cada una y una tercera que el breaker abierto rechaza, `GET
/actuator/prometheus` contiene estas líneas. Salen de un scrape real en los tests del proyecto, sin las líneas `#
HELP` y `# TYPE` ni los demás meters de la aplicación:

<!-- snippet: spring-prometheus -->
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

Para enviar las métricas a un collector de OpenTelemetry, añade el starter de OpenTelemetry de Spring Boot junto al módulo de Micrometer. El starter exporta los meters de Micrometer por OTLP, y con ellos los de resilience4cata, sin código:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'org.springframework.boot:spring-boot-starter-opentelemetry'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-opentelemetry</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

Van a la dirección por defecto de Micrometer, `http://localhost:4318/v1/metrics`. Apunta `management.otlp.metrics.export.url` a tu collector. En Spring Boot 3.5, que no tiene starter de OpenTelemetry, añade `io.micrometer:micrometer-registry-otlp` en su lugar: vale la misma propiedad.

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

La auto-configuración solo conecta Micrometer, y el camino más simple a OpenTelemetry es la exportación [OTLP](#otlp) de esos meters. Las [métricas de OpenTelemetry](opentelemetry.md) son para una aplicación que registra sus métricas en un SDK de OpenTelemetry que construye ella misma: el bean `OpenTelemetry` de Spring Boot solo registra métricas cuando declaras un bean `SdkMeterProvider`, con su reader y su exporter. Añade el módulo:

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

y tres beans junto a tu bean `OpenTelemetry`:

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
