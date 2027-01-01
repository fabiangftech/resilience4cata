# Migrar desde Resilience4j

Cómo se corresponden los registries, configs, decoradores y anotaciones de Spring de Resilience4j con resilience4cata, qué no tiene equivalente y qué se comporta distinto.

## ¿Deberías migrar? :id=when

resilience4cata cubre ocho políticas (retry, hedge, circuit breaker, rate limiter, adaptive limit, timeout, bulkhead, fallback) para Java 21+ puro, con código generado en tiempo de compilación. **Quédate en Resilience4j** si necesitas algo de esto, que resilience4cata todavía no tiene:

- CDI fuera de Quarkus, o AspectJ (resilience4cata se integra con Spring Boot 4 y 3.5, Micronaut 5 y 4, y Quarkus: [más abajo](#spring-boot));
- operadores de RxJava o de corrutinas de Kotlin (resilience4cata admite `CompletionStage`, `CompletableFuture` y, con `resilience4cata-reactor`, el `Mono` y el `Flux` de Reactor: [más abajo](#reactor));
- un bulkhead con pool de threads o una caché;
- cambiar la configuración de una política en tiempo de ejecución (resilience4cata resuelve la configuración una sola vez, por diseño);
- una versión de Java anterior a la 21.

La [hoja de ruta](../roadmap.md) dice, para cada una de estas y para las diferencias más pequeñas de las tablas de abajo, si está planeada, cuándo, o por qué no.

**Considera migrar** si te importan el overhead y la asignación de memoria por llamada (consulta [Rendimiento](../performance.md)), si quieres detectar los errores de configuración al compilar, o si prefieres anotaciones simples y código generado que puedes leer en lugar de proxies de AOP.

Con Spring Boot, el overhead se ve en la CPU de todo el servicio. Detrás de un downstream que responde en 2 ms, un servicio con resilience4cata usó entre un 26 y un 40 % menos de CPU por petición que el mismo servicio con las anotaciones de Resilience4j; en Micronaut, entre un 17 y un 27 % menos. Con la API core de Resilience4j, en Java sin framework y en Quarkus, la diferencia queda dentro del ruido entre corridas. Cuando la llamada protegida no sale del proceso, Resilience4j costó entre un 54 y un 103 % más de CPU por petición que no tener resiliencia, en todos los frameworks ([la llamada protegida barata](../benchmarks.md#http-cheap-call)).

> [!MEASURED]
> AWS Graviton3 (solo ARM), JDK 21, Spring Boot 4.2.0 y Micronaut 4.10.24, Resilience4j 2.4.0, un retry, un circuit breaker, un timeout y un bulkhead en la llamada, 2 000 peticiones por segundo, dos corridas. No se midió un servicio sin timeout. De [Prueba de carga HTTP](../benchmarks.md#http-load-test); la causa probable está en la [guía de Spring Boot](../guides/spring.md#cost).

## El modelo mental :id=mental-model

| | Resilience4j | resilience4cata |
|---|---|---|
| Dónde viven las políticas | decoradores (`Decorators.ofSupplier(…)`, `Retry.decorateSupplier(…)`) o aspectos de Spring AOP alrededor de un bean | una clase generada en tiempo de compilación: `<Interface>$Resilient` envuelve tu implementación, o `<Class>$Resilient` extiende tu clase |
| Cuándo se detecta un error de configuración | al arrancar o en la primera llamada | en su mayoría al compilar ([códigos de error](../errors.md)) |
| Orden de las políticas | el orden en que compones los decoradores; con Spring, un orden fijo de aspectos (configurable) | por defecto Fallback → Retry → CircuitBreaker → RateLimiter → AdaptiveLimit → Timeout → Bulkhead → método; `@PolicyOrder` lo cambia por método, tipo o bundle |
| Registries | uno por política (`CircuitBreakerRegistry`, `RetryRegistry`, …) | un solo `ResilienceRegistry` para todas las políticas |
| Instancias | se buscan por nombre | una por método anotado de forma predeterminada; los métodos con el mismo `name` comparten una |

## Correspondencia de conceptos :id=concepts

| Resilience4j | resilience4cata |
|---|---|
| `CircuitBreakerRegistry.of(config)`, `RetryRegistry.of(…)`, … | `ResilienceRegistry.builder()…build()` |
| `CircuitBreakerConfig.custom()…build()` registrado como config con nombre | `registryBuilder.circuitBreaker("name", b -> b…)`, usado con `@CircuitBreaker(config = "name")`; o `configs.<name>.circuitBreaker.*` en properties |
| config predeterminada (`configs.default` en Spring) | `registryBuilder.circuitBreakerDefaults(b -> …)` o `defaults.circuitBreaker.*` |
| `registry.circuitBreaker("inventory")` + `decorateSupplier` | `@CircuitBreaker(name = "inventory")` en el método de la interfaz + `Resilient.of(…)` |
| `Decorators.ofSupplier(…).withRetry(…).withCircuitBreaker(…)` para código que no puedes anotar | [`Pipeline.builder(registry, id).retry().circuitBreaker()…build()`](../guides/pipeline.md) |
| `@CircuitBreaker(name = "x", fallbackMethod = "f")` de Spring | `@CircuitBreaker(name = "x")` + `@Fallback(method = "f")` |
| `@Retry`, `@RateLimiter`, `@Bulkhead`, `@TimeLimiter` de Spring | `@Retry`, `@RateLimiter`, `@Bulkhead`, `@Timeout` (paquete `dev.resilience4cata.annotation`) |
| `resilience4j.circuitbreaker.instances.x.*` | `instances.x.circuitBreaker.*` ([claves](../reference/configuration.md)) |
| `baseConfig: other` | `configs.<name>.extends=other` |
| `circuitBreaker.getEventPublisher().onStateTransition(…)` | `registryBuilder.listen(CircuitBreakerEvent.StateTransition.class, …)` ([eventos](../guides/observability.md#events)) |
| `circuitBreaker.getMetrics()` | `registry.circuitBreaker(id).snapshot()` |
| `transitionToForcedOpenState()`, `transitionToDisabledState()`, `reset()` | `forceOpen()`, `disable()`, `reset()` en `CircuitBreakerHandle` |
| `resilience4j-micrometer` (`TaggedCircuitBreakerMetrics`, …) | `resilience4cata-micrometer` ([Micrometer](../guides/micrometer.md)); los nombres de los meters cambian (`r4c.*`), así que los dashboards y las alertas necesitan consultas nuevas |
| `RetryConfig.retryOnResult(…)`, `CircuitBreakerConfig.recordResult(…)` | un [`Classifier`](../guides/classifiers.md) en `@Retry` / `@CircuitBreaker` |
| `failAfterMaxAttempts(true)` (`MaxRetriesExceededException`) | `@Retry(onExhaustedResult = THROW)` (`ResultRejectedException`) |
| `IntervalFunction.ofExponentialBackoff(…)`, `ofExponentialRandomBackoff(…)` | `backoff`, `multiplier`, `maxDelay`, `jitter` |
| `TimeLimiter` + un executor para código bloqueante | `@Timeout` en el thread de quien llama |
| `resilience4j-hedge`: `Hedge.of(config).decorateCompletionStage(…)` | [`@Hedge`](../policies/hedge.md) en un método que devuelve un `CompletableFuture`, o `Pipeline…hedge(…)` con `executeAsync` ([correspondencia](#map-hedge)) |
| `mono.transformDeferred(RetryOperator.of(retry))` y los demás operadores de Reactor, sobre un `Mono` | un método `Mono` con las anotaciones, o `mono.transform(MonoPipelineOperator.of(pipeline))` ([más abajo](#reactor)) |
| los mismos operadores sobre un `Flux` | un método `Flux` con las anotaciones, o `flux.transform(FluxPipelineOperator.of(pipeline))` ([más abajo](#reactor)) |
| `ThreadPoolBulkhead`, `Cache`, operadores de RxJava/Kotlin | sin equivalente |

## Correspondencia de configuración :id=config-mapping

Los métodos de los builders de Resilience4j (las properties de Spring Boot usan los mismos nombres en kebab-case) y el atributo de resilience4cata con el mismo papel. Los valores predeterminados difieren en algunos casos; las columnas **Predeterminado** son las de cada biblioteca.

### Circuit breaker :id=map-circuit-breaker

| Resilience4j | Predeterminado | resilience4cata | Predeterminado |
|---|---|---|---|
| `failureRateThreshold` | 50 | `failureRateThreshold` | 50 |
| `slowCallRateThreshold` | 100 | `slowCallRateThreshold` | 100 |
| `slowCallDurationThreshold` | 60 s (las llamadas siempre se cronometran) | `slowCallDuration` | 0 = desactivado (las llamadas no se cronometran) |
| `slidingWindowType` | `COUNT_BASED` | `windowType` | `COUNT` |
| `slidingWindowSize` | 100 | `windowSize` | 100 |
| `minimumNumberOfCalls` | 100 | `minimumCalls` | 100 |
| `waitDurationInOpenState` | 60 s | `waitInOpen` | 60 s |
| `permittedNumberOfCallsInHalfOpenState` | 10 | `halfOpenCalls` | 10 |
| `maxWaitDurationInHalfOpenState` | 0 | `maxWaitInHalfOpen` | 0 |
| `recordExceptions` / `recordException(predicate)` | todas las excepciones | `recordOn` (clases) o `classifier` | `Throwable` |
| `ignoreExceptions` | ninguna | `ignoreOn` | ninguna |
| `automaticTransitionFromOpenToHalfOpenEnabled` | `false` | `autoHalfOpen` (1.4.0), solo como clave de configuración | `false` |
| `waitIntervalFunctionInOpenState` | fija | `waitInOpenMultiplier` y `maxWaitInOpen` (1.4.0): solo una espera exponencial | `1`, sin límite |
| `transitionOnResult`, `initialState`, `slidingWindowSynchronizationStrategy` | | sin equivalente | — |
| `writableStackTraceEnabled` | `true` | no hace falta: los rechazos siempre son preasignados y sin stack trace | — |

### Retry :id=map-retry

| Resilience4j | Predeterminado | resilience4cata | Predeterminado |
|---|---|---|---|
| `maxAttempts` | 3 | `maxAttempts` | 3 |
| `waitDuration` | 500 ms, fijo | `delay` (+ `backoff = FIXED, jitter = NONE` para el mismo comportamiento) | 200 ms, exponencial, jitter completo |
| `intervalFunction(IntervalFunction.ofExponentialBackoff(…))` | | `backoff = EXPONENTIAL`, `multiplier`, `maxDelay` | ×2, máx. 10 s |
| `IntervalFunction.ofRandomized(…)`, `ofExponentialRandomBackoff(…)` | | `jitter = FULL` o `EQUAL` | `FULL` |
| `retryExceptions` / `retryOnException(predicate)` | todas las excepciones | `retryOn` o `classifier` | `Exception` |
| `ignoreExceptions` | ninguna | `abortOn` | — (un breaker abierto nunca se reintenta de todos modos) |
| `retryOnResult(predicate)` | | `classifier` | — |
| `failAfterMaxAttempts` | `false` | `onExhaustedResult = THROW` | `RETURN` |
| sin equivalente | | `maxDuration` (presupuesto de tiempo para todos los intentos) | 0 = ilimitado |

### Rate limiter, timeout, bulkhead :id=map-others

| Resilience4j | Predeterminado | resilience4cata | Predeterminado |
|---|---|---|---|
| `RateLimiterConfig.limitForPeriod` | 50 | `@RateLimiter(permits)` | 50 |
| `RateLimiterConfig.limitRefreshPeriod` | 500 ns | `@RateLimiter(period)` | 1 s |
| `RateLimiterConfig.timeoutDuration` | 5 s | `@RateLimiter(maxWait)` | 0 = rechaza de inmediato |
| `RateLimiterConfig.drainPermissionsOnResult` | | sin equivalente | — |
| `TimeLimiterConfig.timeoutDuration` | 1 s | `@Timeout(value)` | 1 s |
| `TimeLimiterConfig.cancelRunningFuture` | `true` | siempre: el stage de una llamada async se cancela si es un `Future` | — |
| `BulkheadConfig.maxConcurrentCalls` | 25 | `@Bulkhead(maxConcurrent)` | 25 |
| `BulkheadConfig.maxWaitDuration` | 0 | `@Bulkhead(maxWait)` | 0 |
| `BulkheadConfig.fairCallHandlingStrategyEnabled` | `true` | sin equivalente: el semáforo de espera no es justo | — |

> [!WARNING]
> Tres valores predeterminados suelen sorprender: el retry de resilience4cata usa **backoff exponencial con jitter completo desde 200 ms**, no un valor fijo de 500 ms; su rate limiter **rechaza de inmediato** en lugar de esperar hasta 5 s; y su breaker **no cronometra las llamadas** a menos que configures `slowCallDuration`. Configúralos explícitamente al migrar.

### Hedge :id=map-hedge

El módulo `resilience4j-hedge` de Resilience4j (2.x) es programático y solo async, como el nuestro (sin anotación de Spring), y lanza como mucho un hedge.

| Resilience4j | resilience4cata | Notas |
|---|---|---|
| `HedgeConfig.Builder.preconfiguredDuration(d)` | `@Hedge(delay = "…")` | El nuestro vale 1 s por defecto; `"0"` lanza todos los intentos a la vez |
| `averagePlusPercentageDuration(…)`, `averagePlusAmountDuration(…)` | sin equivalente | Solo una espera fija; ponla cerca del p95 de la dependencia |
| un hedge, siempre | `@Hedge(maxAttempts = 2)` (el valor por defecto) | Hasta 10 intentos |
| `withMaxConcurrency(n)` (tamaño base del pool de threads del hedge) | sin equivalente | Los hedges empiezan en virtual threads nuevos; el [presupuesto de hedge](../policies/hedge.md#el-presupuesto-de-hedge) limita su número en su lugar |
| `withContextPropagators(…)` | `ResilienceRegistry.Builder.contextPropagator(…)` (1.4.0) | Un solo registro llega a cada inicio async: hedges, retries, esperas del rate limiter, llamadas encoladas del bulkhead ([contexto](../guides/async.md#context)) |
| `submit(callable, executor)` para código bloqueante | sin equivalente | Los métodos sincrónicos son un error de compilación ([R4C-HDG-001](../errors.md#r4c-hdg-001)): devuelve un `CompletableFuture` |
| `HedgeOnPrimarySuccessEvent`, `…OnSecondarySuccessEvent`, `…Failure…` | `HedgeEvent.Hedged`, `Won`, `Skipped`, `Failed` | Un primer intento que gana antes de la espera no publica nada |

La semántica difiere: en Resilience4j gana el primer intento que **termina**, así que una falla rápida de cualquiera de los dos hace fallar la llamada; en resilience4cata gana el primer **éxito**, una falla de `hedgeOn` lanza el siguiente intento enseguida, y la llamada solo falla cuando todos los intentos han fallado (o uno falla con una falla de `abortOn`). El perdedor se cancela, y el circuit breaker, el bulkhead y el timeout dentro del hedge liberan lo que tenía.

## Nombres de las métricas :id=metric-names

Los dashboards y las alertas hechos sobre `resilience4j-micrometer` necesitan consultas nuevas: los meters se llaman `r4c.*` y todos tienen el tag `name`, el id de la instancia ([Nombres de las métricas](../guides/observability.md#metric-names)). Los nombres de Resilience4j 2.4.0 y el meter de resilience4cata más cercano:

| Resilience4j | resilience4cata | Nota |
|---|---|---|
| `resilience4j.circuitbreaker.state` | `r4c.circuitbreaker.state` | 1 para el estado actual, 0 para los demás, en los dos |
| `resilience4j.circuitbreaker.failure.rate`, `.slow.call.rate` | `r4c.circuitbreaker.failure.rate`, `.slow.call.rate` | porcentajes en los dos |
| `resilience4j.circuitbreaker.not.permitted.calls`, `.calls{kind=not_permitted}` | `r4c.calls.rejected{kind=circuitbreaker}` | |
| `resilience4j.circuitbreaker.calls{kind=successful\|failed\|ignored}` | `r4c.circuitbreaker.calls{outcome=success\|failure\|ignored}`, `r4c.circuitbreaker.calls.duration` | solo con `recordCalls` o `recordLatency` ([abajo](#no-success-metrics)) |
| `resilience4j.circuitbreaker.buffered.calls`, `.slow.calls` | ninguno | `bufferedCalls` y `slowCalls` en el snapshot |
| `resilience4j.retry.calls{kind=…}` | `r4c.retry.calls{outcome=…}`; también `r4c.retry.retries`, `r4c.retry.gave.up{reason}` | los resultados son `success_without_retry`, `success_with_retry`, `failure_without_retry`, `failure_with_retry`; solo con `recordCalls` o `recordLatency` |
| `resilience4j.timelimiter.calls{kind=successful\|failed\|timeout}` | `r4c.timeout.calls{outcome=success\|failure\|timeout}`; también `r4c.timeout.timed.out` | `outcome` solo con `recordCalls` o `recordLatency` |
| `resilience4j.bulkhead.available.concurrent.calls` | `r4c.bulkhead.concurrent.calls` | el nuestro cuenta los slots ocupados, no los libres |
| `resilience4j.bulkhead.max.allowed.concurrent.calls` | `r4c.bulkhead.max.concurrent` | |
| `resilience4j.ratelimiter.available.permissions` | `r4c.ratelimiter.available.permits` | |
| `resilience4j.ratelimiter.waiting_threads` | ninguno | |
| `resilience4j.bulkhead.thread.pool.size` y los demás meters del bulkhead con thread pool | ninguno | no hay bulkhead con thread pool |

## Diferencias de comportamiento :id=differences

### El orden :id=order

Fallback → Retry (o Hedge) → CircuitBreaker → RateLimiter → AdaptiveLimit → Timeout → Bulkhead → método por defecto, sin importar el orden de las anotaciones. Coincide con el orden predeterminado de aspectos de Spring en Resilience4j para las políticas que ambas tienen. Donde Resilience4j cambia el orden de forma global con las propiedades `<module>AspectOrder`, resilience4cata lo cambia por método, tipo o bundle con [`@PolicyOrder`](../policies/README.md#changing-the-order), al compilar; el fallback sigue siendo la capa más exterior.

### Un breaker abierto detiene los retries :id=open-breaker

Un retry nunca reintenta `CallNotPermittedException`, diga lo que diga su `abortOn`, así que en cuanto el breaker se abre, el retry se rinde de inmediato en lugar de seguir reintentando contra él. En Resilience4j tienes que agregar tú mismo esa excepción a `ignoreExceptions`.

### Un bulkhead lleno no abre el breaker :id=local-rejections

El breaker nunca registra `BulkheadFullException`, `RateLimitExceededException` ni `AdaptiveLimitFullException`, digan lo que digan su `recordOn` o `ignoreOn`: son la carga de esta aplicación, no fallas de la dependencia. En Resilience4j el bulkhead y el rate limiter también están dentro del breaker, y su `BulkheadFullException` y `RequestNotPermitted` cuentan como fallas salvo que las agregues a `ignoreExceptions`, así que una ráfaga puede abrir el breaker con la dependencia sana. Quita esas entradas al migrar; no hace falta nada en su lugar.

### Los errores no se reintentan de forma predeterminada :id=errors

`retryOn` tiene como valor predeterminado `Exception`: un `Error` (por ejemplo `OutOfMemoryError`, `AssertionError`) no se reintenta. El breaker lo registra como falla, igual que Resilience4j (`recordOn` tiene como valor predeterminado `Throwable`). `@Fallback(applyOn)` tiene como valor predeterminado `Throwable`, así que un fallback sí captura los `Error`s a menos que los agregues a `skipOn`.

### Los timeouts interrumpen el thread de quien llama :id=timeouts

Un `@Timeout` síncrono no mueve la llamada a otro thread: se ejecuta donde la hiciste, y un watchdog compartido la interrumpe cuando se acaba el tiempo. El código que ignora las interrupciones se ejecuta hasta terminar antes de que quien llama reciba `CallTimeoutException`. Los timeouts nunca se disparan antes de tiempo y como mucho llegan unos dos ticks del watchdog tarde (ticks de 1–50 ms). Consulta [Timeout](../policies/timeout.md).

### Los breakers pasan a semiabierto en la siguiente llamada :id=half-open

Por defecto ningún temporizador pasa un breaker abierto a semiabierto: lo hace la primera llamada después de `waitInOpen`, y un snapshot tomado entre medio sigue diciendo `OPEN`. La clave de configuración `autoHalfOpen` (1.4.0) hace lo mismo que `automaticTransitionFromOpenToHalfOpenEnabled` ([half-open automático](../policies/circuit-breaker.md#auto-half-open)).

### La configuración se resuelve una sola vez :id=no-reload

Los valores de las anotaciones, las configs con nombre y la configuración externa se combinan cuando se crea la instancia y nunca cambian después. No hay `changeConfig`, ni evento de refresco, ni recarga en caliente. Los listeners también quedan fijos cuando se construye el registry.

### Autoinvocación en el estilo de interfaz :id=self-invocation

Con `Resilient.of`, una llamada de tu implementación a uno de sus propios métodos se salta las políticas, como un proxy de Spring. Las clases anotadas (el estilo de subclase) sí interceptan `this.method()`. Consulta [Clases anotadas](../guides/annotated-classes.md).

### Las instancias son por método salvo que les des nombre :id=instances

Una instancia de Resilience4j la comparte todo lo que usa su nombre. En resilience4cata cada método anotado obtiene sus propias instancias, con un id como `com.acme.StockClient#stock(java.lang.String)`; da el mismo `name` a varios métodos para que compartan una (sus configuraciones resueltas deben ser entonces idénticas, [R4C-REG-008](../errors.md#r4c-reg-008)). `@Timeout` no tiene `name`.

### El procesador es obligatorio :id=processor

Sin el procesador de anotaciones no se genera nada y `Resilient.of` falla con [R4C-RT-003](../errors.md#r4c-rt-003). En Spring Boot, Micronaut y Quarkus, un bean cuya clase o interfaz tiene anotaciones pero no tiene clase generada hace fallar el arranque (o el build de Quarkus) con [R4C-SPR-006](../errors.md#r4c-spr-006), [R4C-MN-007](../errors.md#r4c-mn-007) o [R4C-QK-008](../errors.md#r4c-qk-008), en vez de ejecutarse sin protección. No hay alternativa por reflexión ni por proxy.

### Las métricas de éxito y de latencia son opcionales :id=no-success-metrics

Resilience4j cuenta y cronometra cada llamada (los meters `calls` de su breaker, su retry y su time limiter). resilience4cata lo hace solo para las instancias en las que pones `recordCalls = true` (cuentas por resultado, sin leer el reloj) o `recordLatency = true` (también su duración), en un circuit breaker, un retry o un timeout, porque le cuesta algo a cada llamada ([coste](../benchmarks.md#call-metrics)). Los meters son `r4c.<policy>.calls` y `r4c.<policy>.calls.duration`, con un tag `outcome` ([Micrometer](../guides/micrometer.md#call-metrics)); la duración es un contador en segundos, no un timer, así que los dashboards dividen las dos tasas para obtener una media. Un retry síncrono cuenta sus éxitos solo en código generado por el procesador 1.4.0.

Resilience4j no tiene una métrica por intento. Con `recordAttempts = true` en un retry, resilience4cata cuenta sus intentos por número (`1`, `2`, `3`, `4+`) y resultado (`success`, `failure`, `rejected`), como `r4c.retry.attempts`, y con `recordLatency` también los cronometra ([intentos](../guides/micrometer.md#attempt-metrics)).

### Clases anotadas y `@Transactional` :id=transactions

Con las anotaciones de Spring en una clase, el aspecto de Resilience4j y el proxy de transacciones de Spring se ordenan por la precedencia de los aspectos. En resilience4cata una clase anotada se convierte en una subclase generada, y el proxy de Spring la envuelve, por fuera de las políticas: una transacción abarcaría todos los intentos. Por eso un bean que tiene retry (o hedge) y además es transaccional detiene el arranque con [`R4C-SPR-004`](../errors.md#r4c-spr-004) (en Micronaut `R4C-MN-005`, en Quarkus `R4C-QK-002`). Pon las políticas en una interfaz, o mueve la transacción a otro bean ([Spring: clases anotadas](../guides/spring-beans.md#classes)).

### Los thread-locals en hedges y retries :id=hedge-context

Un intento de hedge empieza en un virtual thread nuevo, que no hereda los `ThreadLocal` ni el MDC de quien llama, como un retry async ([Hedge](../policies/hedge.md)). Donde el hedge de Resilience4j recibe `withContextPropagators(…)`, registra un `ContextPropagator` en el registro, desde la 1.4.0: los lleva a cada inicio asíncrono, no solo a los hedges ([métodos async](../guides/async.md#context)). El contexto de Reactor llega a cada intento de un método `Mono` sin necesidad de uno.

## El mismo servicio, de las dos formas :id=example

Una consulta de stock con un retry (3 intentos, separados por 500 ms, solo ante `IOException`), un breaker compartido con el nombre `inventory`, un timeout de 2 s y un fallback.

**Resilience4j**, con decoradores:

<!-- not-compiled: Resilience4j code -->
```java
CircuitBreaker breaker = CircuitBreaker.of("inventory", CircuitBreakerConfig.custom()
        .failureRateThreshold(50)
        .slidingWindowSize(20)
        .minimumNumberOfCalls(10)
        .waitDurationInOpenState(Duration.ofSeconds(30))
        .permittedNumberOfCallsInHalfOpenState(3)
        .build());
Retry retry = Retry.of("inventory", RetryConfig.custom()
        .maxAttempts(3)
        .waitDuration(Duration.ofMillis(500))
        .retryExceptions(IOException.class)
        .ignoreExceptions(CallNotPermittedException.class)
        .build());
TimeLimiter timeLimiter = TimeLimiter.of(Duration.ofSeconds(2));
ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(4);

Supplier<CompletionStage<Integer>> decorated = Decorators
        .ofCompletionStage(() -> CompletableFuture.supplyAsync(() -> client.stock(sku), scheduler)) // a blocking call moved to a thread
        .withTimeLimiter(timeLimiter, scheduler)
        .withCircuitBreaker(breaker)
        .withRetry(retry, scheduler)
        .withFallback(List.of(Exception.class), e -> -1)
        .decorate();
int units = decorated.get().toCompletableFuture().join();
```

**resilience4cata**: las anotaciones en la interfaz,

<!-- snippet: migrate-r4c-interface -->
```java
public interface StockClient {

    @Fallback(method = "unknownStock")
    @Retry(name = "inventory", maxAttempts = 3, delay = "500ms", backoff = Backoff.FIXED, jitter = Jitter.NONE,
            retryOn = IOException.class)
    @CircuitBreaker(name = "inventory", failureRateThreshold = 50, windowSize = 20, minimumCalls = 10,
            waitInOpen = "30s", halfOpenCalls = 3)
    @Timeout("2s")
    int stock(String sku) throws IOException;

    default int unknownStock(String sku, Exception failure) {
        return -1;
    }
}
```

y el punto de llamada:

<!-- snippet: migrate-r4c-use -->
```java
ResilienceRegistry registry = ResilienceTesting.registry(clock).build(); // ResilienceRegistry.builder() in production
StockClient stock = Resilient.of(StockClient.class, sku -> {
    calls.incrementAndGet();
    throw new IOException("inventory unreachable");
}, registry);

int units = stock.stock("SKU-1"); // three attempts 500 ms apart, then the fallback
```

La llamada síncrona sigue siendo síncrona: no hay executor, porque el timeout interrumpe el thread de quien llama en lugar de mover la llamada a otro.

**Configuración externa.** Las claves de `application.yml` de Spring Boot y sus equivalentes de resilience4cata en un archivo `.properties` (`instances.inventory.*` sobrescribe la anotación para esa instancia; `defaults.*` solo completa los atributos que la anotación no define):

<!-- snippet: migrate-properties -->
```properties
# resilience4j.circuitbreaker.instances.inventory.sliding-window-size=50
instances.inventory.circuitBreaker.windowSize=50
# resilience4j.circuitbreaker.instances.inventory.wait-duration-in-open-state=10s
instances.inventory.circuitBreaker.waitInOpen=10s
# resilience4j.retry.instances.inventory.max-attempts=5
instances.inventory.retry.maxAttempts=5
# resilience4j.circuitbreaker.configs.default.failure-rate-threshold=40
defaults.circuitBreaker.failureRateThreshold=40
```

Cárgalo con `ResilienceConfig.load()` (como `resilience4cata.properties` en el classpath) o con `ResilienceConfig.builder().classpath(…)`, y luego `config.applyTo(ResilienceRegistry.builder())`. Consulta [Configuración](../guides/configuration.md).

## Desde resilience4j-spring-boot3 :id=spring-boot

`resilience4cata-spring` reemplaza a `resilience4j-spring-boot3` en Spring Boot 4.1 o posterior, y
`resilience4cata-spring-boot3` en Spring Boot 3.5 ([guía de Spring Boot](../guides/spring.md#spring-boot-3)). Quita `spring-boot-starter-aop`: no se teje ni se envuelve nada con
proxies; el procesador de anotaciones genera las clases protegidas y la integración hace que Spring las instancie.

| resilience4j-spring-boot3 | resilience4cata-spring |
|---|---|
| `resilience4j.<module>.instances.<name>.<key>` | `resilience4cata.instances.<name>.<policy>.<attribute>` (`circuit-breaker`, `retry`, `rate-limiter`, `timeout`, `bulkhead`) |
| `resilience4j.<module>.configs.default.<key>` | `resilience4cata.defaults.<policy>.<attribute>` |
| `resilience4j.<module>.configs.<name>.<key>` | `resilience4cata.configs.<name>.<policy>.<attribute>`, usada por `@Retry(config = "<name>")` y similares |
| `baseConfig: <name>` | `resilience4cata.configs.<config>.extends: <name>`; una anotación elige su config con `config = "<name>"` |
| propiedades `<module>AspectOrder` | `@PolicyOrder` en el método, el tipo o un bundle ([Cambiar el orden](../policies/README.md#changing-the-order)) |
| beans `CircuitBreakerConfigCustomizer`, `RetryConfigCustomizer`… | beans `ResilienceRegistryCustomizer` |
| beans `RegistryEventConsumer`, `getEventPublisher()` | beans `EventListener<…>` |
| `/actuator/circuitbreakers`, `/actuator/retries`, `/actuator/ratelimiters`… | `/actuator/resilience4cata` (todas las políticas) |
| `POST /actuator/circuitbreakers/{name}` con `{"updateState": "FORCE_OPEN"}` o `"CLOSE"` | `POST /actuator/resilience4cata/{instance}` con `{"circuitBreaker": "force-open"}` o `"reset"`, cuando el acceso al endpoint es `unrestricted` ([Spring Boot](../guides/spring-observability.md#actuator)); sin `DISABLE` |
| `/actuator/circuitbreakerevents` y los demás endpoints de eventos | `/actuator/resilience4cataevents` (todas las políticas, `/{instance}` para una), desde 1.4.0 y solo con `resilience4cata.spring.events.buffer-size` mayor que 0 ([historial de eventos](../guides/spring-observability.md#events)) |
| indicadores de salud, desactivados por defecto (`registerHealthIndicator`) | el indicador `resilience4cata`, activo pero UP con breakers abiertos salvo los listados en `resilience4cata.spring.health.down-when-open` |
| métricas `resilience4j.circuitbreaker.*`… | métricas `r4c.*` ([Micrometer](../guides/micrometer.md)), con `resilience4cata-micrometer` |
| `fallbackMethod = "f"` resuelto por reflexión | `@Fallback(method = "f")`, comprobado al compilar |

Las mismas claves en `application.yml`:

```yaml
# resilience4j.circuitbreaker.instances.inventory.sliding-window-size: 50
# resilience4j.circuitbreaker.configs.default.failure-rate-threshold: 40
# resilience4j.retry.instances.inventory.max-attempts: 5
resilience4cata:
  defaults:
    circuit-breaker:
      failure-rate-threshold: 40
  instances:
    inventory:
      circuit-breaker:
        window-size: 50
      retry:
        max-attempts: 5
```

Las erratas detienen el arranque con el fichero y la línea de la clave, en lugar de ignorarse.

## Desde resilience4j-reactor :id=reactor

Un `Mono` decorado con los operadores de Resilience4j:

<!-- not-compiled: Resilience4j code -->
```java
Mono<Price> price = webClient.get().uri("/prices/{sku}", sku).retrieve().bodyToMono(Price.class)
        .transformDeferred(TimeLimiterOperator.of(timeLimiter))
        .transformDeferred(CircuitBreakerOperator.of(circuitBreaker))
        .transformDeferred(RetryOperator.of(retry));
```

pasa a ser, con `resilience4cata-reactor`, un método `Mono` con las anotaciones (`@Retry`, `@CircuitBreaker`, `@Timeout` en `Mono<Price> price(String sku)`) o, para código que no puedes anotar, un solo operador para todo el pipeline: `.transform(MonoPipelineOperator.of(pipeline))`. Consulta [Project Reactor](../guides/reactor.md).

| resilience4j-reactor | resilience4cata-reactor |
|---|---|
| un operador por política, anidados según el orden de `transformDeferred` | una anotación por política, anidadas en el [orden por defecto](#order) o con `@PolicyOrder`; un `MonoPipelineOperator` para un pipeline |
| el retry se vuelve a suscribir al mismo `Mono` | un método `Mono` se vuelve a llamar en cada intento (un `Mono` nuevo); `MonoPipelineOperator` se vuelve a suscribir a la misma fuente, `defer(...)` la construye de nuevo |
| `TimeLimiterOperator`: `Mono.timeout` en el scheduler parallel de Reactor, armado en cada suscripción | `@Timeout` en el timer de la librería, omitido para un valor que ya está al suscribirse |
| sobre un `Flux`, el retry se vuelve a suscribir tras un fallo, aunque se hayan emitido elementos (llegan de nuevo) | en un método `Flux`, el retry y el fallback solo actúan antes del primer elemento; un fallo posterior llega al suscriptor |
| `TimeLimiterOperator` sobre un `Flux`: `flux.timeout`, un timer programado por cada elemento | `@Timeout` reiniciado por cada elemento sin un timer por elemento (una lectura del reloj) |
| `CircuitBreakerOperator` sobre un `Flux` mide el stream completo para las llamadas lentas | el tiempo hasta el primer elemento |

## Paso a paso :id=steps

1. Agrega las dependencias, incluido el procesador en el processor path ([Instalación](../start/installation.md)); con Spring Boot, `resilience4cata-spring` ([más arriba](#spring-boot)).
2. Para cada llamada decorada, pon la llamada detrás de una interfaz (o anota la clase) y traduce la configuración con las tablas anteriores. Define `backoff`, `jitter` y `maxWait` explícitamente donde los valores predeterminados difieren.
3. Reemplaza `Decorators`/las anotaciones de Spring por las anotaciones de resilience4cata y `Resilient.of` (o `Resilient.create` para clases anotadas). Las llamadas que no puedas poner detrás de una interfaz pasan por un [`Pipeline`](../guides/pipeline.md).
4. Mueve los consumidores de eventos a `ResilienceRegistry.Builder.listen(…)`, y las métricas al [módulo de Micrometer](../guides/micrometer.md).
5. Reemplaza las pruebas basadas en tiempo por [`ManualClock`](../guides/testing.md).
6. Compila con `-Xlint:all -Werror` si quieres: el código generado compila sin advertencias.
