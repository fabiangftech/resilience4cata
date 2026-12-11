# Quarkus: métricas y salud

Lo que Quarkus obtiene del registro: métricas, salud y una vista de cada instancia.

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
