# Sale resilience4cata 1.4.0

resilience4cata 1.4.0 ya está en Maven Central. El [adelanto del 10 de diciembre](coming-in-1-4.md) repasó sus siete
funcionalidades. Tres semanas después tiene cuatro más, la mayor de ellas los deadlines entre llamadas, previstos al
principio para la 1.5.0. Este post cuenta cómo actualizar, qué cambia por sí solo en Micronaut y Quarkus, y qué se
sumó desde entonces.

*1 de enero de 2027 · por [fabiangftech](https://github.com/fabiangftech), autor de resilience4cata*

## Actualizar :id=upgrading

Cambia la versión:

<!-- not-compiled: build configuration -->
```groovy
dependencies {
    implementation 'dev.resilience4cata:resilience4cata-all:1.4.0'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor:1.4.0'
}
```

Con el BOM, `resilience4cata-bom:1.4.0` ([instalación](../start/installation.md)). La API, el código generado y la
configuración de 1.3.0 quedan como están, y el código generado por cualquier procesador 1.x sigue funcionando sobre
1.4.0. Una cosa se mueve en el build: el procesador ahora depende de `resilience4cata-core`, para la aritmética de
los presupuestos de tiempo. Gradle y Maven lo llevan al processor path por su cuenta, y el class path de la
aplicación no cambia.

## Lo que cambia sin pedirlo: el contexto en Micronaut y Quarkus :id=what-changes-without-asking-context-in-micronaut-and-quarkus

Cada funcionalidad nueva de 1.4.0 viene apagada, con una excepción: la propagación de contexto en dos frameworks. Un
retry asíncrono, un hedge o una espera arrancan su trabajo en otro hilo, y hasta ahora la traza y el MDC del que
llama se quedaban atrás.

- **Micronaut** lleva su `PropagatedContext` a ese trabajo, como hacen los executors del propio Micronaut: el intento
  ve la traza, el MDC y la request del que llama. `resilience4cata.micronaut.context-propagation.enabled=false`
  mantiene el comportamiento anterior. No con `micronaut.propagation=scoped-value`.
- **Quarkus**, con `quarkus-opentelemetry` y `resilience4cata-opentelemetry`, lleva el span actual, y Quarkus pone
  los ids de traza y de span en el MDC del intento. Antes, esos intentos empezaban trazas nuevas.
  `quarkus.resilience4cata.context-propagation.enabled=false` (en tiempo de build) mantiene el comportamiento
  anterior.
- **Spring Boot** lo hace solo si se lo pides, con `resilience4cata.spring.context-propagation.enabled=true`.
  Registra un `MicrometerContextPropagator`, que captura cada valor que conoce la librería de propagación de contexto
  de Micrometer. Esa captura se arma en cada llamada asíncrona, incluso en una que termina bien enseguida, por eso
  queda apagado por defecto.

Los propagadores de Micronaut y de OpenTelemetry cuestan unos pocos nanosegundos y no reservan memoria, por eso
están encendidos. El de Micrometer arma su captura cada vez:

| Propagador | Retry asíncrono cuyo primer intento termina bien, 1 hilo |
|---|---:|
| ninguno | 13.1 ns, 24 B |
| `PropagatedContext` de Micronaut | 19.0 ns, 24 B |
| `OpenTelemetryContextPropagator` | 22.2 ns, 24 B |
| `MicrometerContextPropagator` | 82.9 ns, 232 B |

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 21, ns y bytes por llamada. De [los propagadores de contexto de las
> integraciones](../benchmarks.md#context-defaults).

Sin framework, `OpenTelemetryContextPropagator` en `resilience4cata-opentelemetry` hace lo mismo para cualquier
aplicación con OpenTelemetry, a través del almacenamiento de contexto que tenga, el del agente Java incluido
([OpenTelemetry](../guides/opentelemetry.md#context)). Ver [métodos async](../guides/async.md#context-frameworks).

## Al final, deadlines :id=deadlines-after-all

Un método protegido que llamaba a otro le pasaba todo su presupuesto. Un `Deadline` es un instante que respeta cada
llamada protegida hecha dentro de él, así que una llamada anidada recibe solo el tiempo que queda:

<!-- snippet: deadline-client -->
```java
public interface PricingClient {

    @Retry(maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout("200ms")                     // per attempt
    String quotePrice(String sku);
}
```

<!-- snippet: deadline-run -->
```java
String price = Deadline.after(Duration.ofMillis(500)).call(() -> pricing.quotePrice("sku-1"));
```

Contra un servicio que nunca responde, quien llama espera 500 ms en vez de 900: el timeout del segundo intento se
reduce a los 150 ms que quedan, y el tercer intento no empieza. Un retry se rinde con `Reason.DEADLINE`, un timeout
espera el menor entre su valor y el tiempo restante, un hedge, un rate limiter y un bulkhead no esperan más allá, y
las llamadas asíncronas lo llevan a los intentos que empiezan en otro thread. Hasta que se abre el primer deadline, no
se lee nada ([deadlines](../guides/deadlines.md)).

El mismo límite, escrito en el método: `@Timeout(value = "200ms", total = "500ms")` ejecuta cada intento y las esperas
entre ellos dentro de un deadline de 500 ms, abierto dentro del fallback, así que el fallback sigue respondiendo
([timeout](../policies/timeout.md#total)).

Con él llegaron tres añadidos más pequeños:

- **Conteo de intentos.** `recordAttempts` cuenta los intentos de un retry por número (`1`, `2`, `3`, `4+`) y
  resultado, exportados como `r4c.retry.attempts` y, con `recordLatency`, `r4c.retry.attempts.duration`. Desactivado
  por defecto ([métricas de intentos](../guides/micrometer.md#attempt-metrics)).
- **Un orden de políticas para `Pipeline`.** `Pipeline.Builder.order(...)` anida las políticas como `@PolicyOrder` en
  un método anotado ([cambiar el orden](../guides/pipeline.md#changing-the-order)).
- **Probado donde se ejecuta.** Las funcionalidades de la 1.4.0 corren en imágenes nativas de GraalVM de una aplicación
  Java sin framework, una Spring Boot y una Micronaut, y el conteo de intentos y `autoHalfOpen` en Spring Boot,
  Micronaut y Quarkus, de principio a fin.

## Desde el adelanto :id=since-the-preview

- **Los errores de compilación enlazan a su corrección.** Cada error que reporta el procesador termina con un enlace
  a su sección de la [referencia de errores](../errors.md), que muestra un ejemplo incorrecto y cómo corregirlo:

  <!-- not-compiled: compiler output -->
  ```text
  error: [R4C-FB-002] @Fallback(method = "findFallbak") on find: no method named findFallbak in UserClient. Did you mean findFallback? … See https://resilience4cata.dev/en/errors?id=r4c-fb-002
  ```

  Los códigos no cambian. Compara con ellos, no con el texto.
- **Una guía para combinar políticas.** [Combinar políticas](../guides/combining.md) arma un método paso a paso,
  desde un retry hasta retry, timeout, breaker y fallback, dice qué problema resuelve cada capa y termina con los
  errores a evitar. Cada página de política tiene ahora la misma escalera, de lo simple a lo completo, y también las
  páginas de Spring Boot, Micronaut y Quarkus. Sobre un ejemplo cuyo método combina políticas, el sitio muestra el
  orden en que se anidan.
- **Una política de soporte.** [Soporte](../reference/support.md) dice qué versiones reciben correcciones (la última
  minor de 1.x), qué prueba el CI y cuánto tiempo recibe 1.x correcciones de seguridad una vez que salga 2.0.0
  (12 meses).
- **Los frameworks bajo carga.** Una aplicación Spring Boot, una Micronaut y una Quarkus corren ahora una hora bajo
  carga cada semana, buscando cualquier cosa que crezca, y un canary semanal ejecuta las comprobaciones de las
  integraciones sobre la versión más nueva de cada framework antes de que el proyecto la adopte
  ([cómo se prueba](../verification.md#soak)).

## Los números :id=the-numbers

Toda la suite de benchmarks se ejecutó otra vez el 21 de diciembre, 1.4.0 frente a 1.3.0 en las mismas máquinas.
Frente a Resilience4j 2.4.0, los 142 pares del mismo escenario fueron más rápidos en resilience4cata. Frente a 1.3.0,
un retry async cuyo primer intento ya terminó pasó de 24.8 a 8.6 ns, y los rate limiters async, de `Mono` y de `Flux`
con cuatro threads son de dos a cuatro veces más rápidos, tras una regresión desde la 1.1.0 que la 1.4.0 corrige.

Lo que cuesta más también está escrito: un rate limiter agotado rechaza en 68 ns en vez de 34, el precio de esa
corrección, y una llamada que falla una vez y se reintenta tarda de 0.2 a 0.7 ns más.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 21, ns por llamada. De [1.4.0 frente a 1.3.0, antes de la
> release](../benchmarks.md#release-1-4-final) y [el rate limiter con contención](../benchmarks.md#rate-limiter-clock-first).

## Lo que sigue :id=next

Los deadlines eran el plan de la 1.5.0, y salen ahora. La 1.5.0 todavía no tiene una lista cerrada: el
[roadmap](../roadmap.md#on-request) nombra lo que se construye cuando alguien trae un caso de uso, como el hedging de
llamadas bloqueantes o un retardo del hedge a partir de la latencia medida. Si uno de ellos es el tuyo, abre una
[discusión](https://github.com/fabiangftech/resilience4cata/discussions).

La lista completa de cambios está en el [changelog](../changelog.md#v1-4-0).
