# Quarkus: métricas y salud

Lo que Quarkus obtiene del registro: métricas, salud y una vista de cada instancia.

## Qué añadir :id=dependencies

Cada función necesita una extensión de Quarkus, y las métricas además un módulo de resilience4cata. Las versiones vienen de la plataforma de Quarkus y del BOM de resilience4cata ([instalación](quarkus.md#install)).

| Para tener | Añade |
| --- | --- |
| Salud en `/q/health/ready` | `io.quarkus:quarkus-smallrye-health` |
| Métricas en `/q/metrics` | `dev.resilience4cata:resilience4cata-micrometer` y `io.quarkus:quarkus-micrometer-registry-prometheus` ([ejemplo](#prometheus)) |
| Métricas enviadas por OTLP | `dev.resilience4cata:resilience4cata-opentelemetry` y `io.quarkus:quarkus-opentelemetry`, con `quarkus.otel.metrics.enabled=true` ([OpenTelemetry](#opentelemetry)) |
| La tarjeta de la Dev UI | nada: está en modo dev ([Dev UI](#dev-ui)) |

## Métricas y salud :id=observability

- **Métricas**: con `quarkus-micrometer` (y un registro como `quarkus-micrometer-registry-prometheus`) y
  `resilience4cata-micrometer`, los [medidores de Micrometer](micrometer.md) se registran solos y aparecen en
  `/q/metrics`. Sin Micrometer pero con `quarkus-opentelemetry` y `resilience4cata-opentelemetry`, se registran en
  su lugar las [métricas de OpenTelemetry](opentelemetry.md) (se prefiere Micrometer cuando están los dos, como hace
  SmallRye Fault Tolerance). Las llamadas exitosas no publican eventos, así que no cuestan nada.
- **Salud**: con `quarkus-smallrye-health`, la comprobación de preparación `resilience4cata` (`/q/health/ready`)
  informa del estado y la tasa de fallos de cada circuit breaker. Se mantiene **UP** con breakers abiertos: un
  breaker abierto es la aplicación protegiéndose de una dependencia que falla, no un motivo para sacarla del
  balanceo de carga. Lista los breakers que deben ponerla en DOWN en
  `quarkus.resilience4cata.health.down-when-open` (`*` para todos).
- No hay endpoint HTTP (en modo dev está la [tarjeta de la Dev UI](#dev-ui)): `registry.snapshot().toMap()` lo tiene todo, si quieres exponerlo, y `ResilienceEvents` el [historial de eventos](#dev-ui).

### Prometheus :id=prometheus

Un ejemplo completo, de las dependencias al scrape. Añade el registry de Prometheus de Quarkus y el módulo; no hay
nada que configurar:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.quarkus:quarkus-micrometer-registry-prometheus'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.quarkus:quarkus-micrometer-registry-prometheus")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.quarkus</groupId>
  <artifactId>quarkus-micrometer-registry-prometheus</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

Toma un bean delante de un servicio de inventario que está caído:

<!-- snippet: quarkus-prometheus-bean -->
```java
@ApplicationScoped
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
```

Tras dos llamadas que fallan dos veces cada una y una tercera que el breaker abierto rechaza, `GET /q/metrics`
contiene estas líneas. Salen de un scrape real en los tests del proyecto, sin las líneas `# HELP` y `# TYPE` ni los
demás meters de la aplicación:

<!-- snippet: quarkus-prometheus -->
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

### OpenTelemetry :id=opentelemetry

Para exportar en su lugar las [métricas de OpenTelemetry](opentelemetry.md), cambia las dependencias de Micrometer por
Quarkus OpenTelemetry y el módulo:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.quarkus:quarkus-opentelemetry'
    implementation 'dev.resilience4cata:resilience4cata-opentelemetry'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.quarkus:quarkus-opentelemetry")
    implementation("dev.resilience4cata:resilience4cata-opentelemetry")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.quarkus</groupId>
  <artifactId>quarkus-opentelemetry</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-opentelemetry</artifactId>
</dependency>
```

<!-- tabs:end -->

Quarkus OpenTelemetry solo exporta trazas por defecto; activa sus métricas:

<!-- snippet: quarkus-opentelemetry-properties -->
```properties
quarkus.otel.metrics.enabled=true
```

La extensión vincula entonces el registry al `OpenTelemetry` de la aplicación, sin código: los contadores y gauges
tienen los mismos nombres y atributos que los meters de Micrometer (`r4c.calls.rejected`, `r4c.circuitbreaker.state`,
…), bajo el instrumentation scope `dev.resilience4cata`, y salen con el exportador de Quarkus, OTLP a
`quarkus.otel.exporter.otlp.endpoint` por defecto. Si Micrometer también está en el class path, la extensión vincula
solo Micrometer; `quarkus.resilience4cata.metrics.enabled=false` no vincula ninguno.

## Dev UI :id=dev-ui

En modo dev (`quarkus dev`, o `./gradlew quarkusDev`), la Dev UI en `/q/dev-ui` tiene una tarjeta de
resilience4cata. Su página *Policies* lista cada instancia de política que el registry creó hasta el momento, y se
actualiza cada dos segundos mientras la página está visible:

| Política | Qué muestra la página |
|---|---|
| Circuit breakers | estado, tasas de fallas y de llamadas lentas, llamadas en la ventana (fallidas, lentas) |
| Bulkheads | llamadas concurrentes contra el máximo, llamadas en espera |
| Rate limiters | permisos disponibles contra los permisos por período |
| Adaptive limits | algoritmo, límite actual y sus cotas, llamadas en curso, latencia de la última ventana y latencia de largo plazo |
| Retries, hedges | intentos máximos (y espera), las llamadas del presupuesto y los reintentos o hedges permitidos, cuando hay presupuesto |
| Timeouts | el timeout |

La mayoría de las instancias se crean en la primera llamada a su método (las de una clase anotada, al crearse el
bean), así que una política aparece una vez que se usó. Un valor que todavía no tiene sentido, como una tasa de fallas
antes de `minimumCalls`, se muestra como un guion.

La página también puede forzar la apertura de un circuit breaker, deshabilitarlo o reiniciarlo, como hace
`registry.circuitBreaker(id)`: útil para ver cómo se comporta la aplicación con una dependencia caída. El enlace
*Guide* de la tarjeta abre esta sección.

Con `quarkus.resilience4cata.events.buffer-size` mayor que 0 (desde 1.4.0), la página *Events* de la tarjeta lista
los últimos eventos de cada instancia, del más reciente al más antiguo: hora, instancia, tipo de evento
(`Retry.Retrying`, `CircuitBreaker.StateTransition`, …), sus campos y su falla. El valor por defecto, 0, no guarda
ninguno, porque el historial hace que cada rechazo, retry y fallback asigne su evento y conserva las fallas que
contiene ([costo y memoria](observability.md#history)); fíjalo solo para el modo dev:

```properties
%dev.quarkus.resilience4cata.events.buffer-size=50
```

El historial es un bean, `ResilienceEvents`, cuyo `history()` es el [`EventHistory`](observability.md#history), o
`null` cuando el tamaño es 0: inyéctalo para servir los eventos desde tu propio endpoint en los demás modos. Con un
productor propio de `ResilienceRegistry`, registra `history()` en él (`.listen(ResilienceEvent.class, history)`): si no,
la página queda vacía, y el arranque registra una advertencia.

Nada de esto existe fuera del modo dev: los build steps que agregan la tarjeta y su servicio JsonRPC corren solo en
desarrollo local, así que un build de tests o de producción no tiene ninguno de los dos.
