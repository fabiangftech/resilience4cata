# Métodos async

Un método que devuelve `CompletionStage<T>` o `CompletableFuture<T>` recibe la forma no bloqueante de cada política: ningún thread duerme, espera ni queda estacionado por él.

No hay una anotación `@Asynchronous`: decide el tipo de retorno. Se aplican las mismas anotaciones, atributos y claves de configuración.

## Una interfaz async

<!-- snippet: async-interface -->
```java
public interface TrackingClient {

    @Retry(maxAttempts = 3, delay = "50ms")
    @Fallback(method = "unknown")
    CompletableFuture<String> track(String parcel);

    default CompletionStage<String> unknown(String parcel, IOException failure) {
        return CompletableFuture.completedFuture("unknown (" + failure.getMessage() + ")");
    }

    @Timeout("100ms")
    CompletionStage<String> eta(String parcel);
}
```

<!-- snippet: async-call -->
```java
ResilienceRegistry registry = ResilienceRegistry.builder().build();
TrackingClient tracking = Resilient.of(TrackingClient.class, http, registry);

CompletableFuture<String> status = tracking.track("p-1");   // returns at once: no thread sleeps between attempts
// status completes with "in transit" after two failed attempts
```

La llamada devuelve un future de inmediato. El primer intento corre en el thread de quien llama; cuando falla, el retry programa el siguiente intento en un timer después de su delay, y ese intento empieza en un thread virtual nuevo. Ningún thread queda bloqueado durante el delay.

## Qué cambia respecto de un método sincrónico

| Política | Método sincrónico | Método async |
|---|---|---|
| Retry | Duerme en el thread de quien llama entre intentos | Programa el siguiente intento; el future devuelto se completa cuando un intento tiene éxito o el retry se rinde |
| [Hedge](../policies/hedge.md) | No soportado (error de compilación [`R4C-HDG-001`](../errors.md#r4c-hdg-001)) | Vuelve a lanzar la llamada tras `delay` sin resultado, o enseguida tras una falla; el primer éxito completa el future y los demás intentos se cancelan |
| Circuit breaker | Registra la llamada cuando devuelve o lanza | Registra la llamada cuando su stage se completa |
| Rate limiter con `maxWait` | Duerme hasta que el permiso esté disponible | Empieza la llamada cuando el permiso está disponible, sin bloquear a quien llama |
| [Adaptive limit](../policies/adaptive-limit.md) | Conserva el lugar mientras el método corre, y mide su latencia | Conserva el lugar hasta que el stage se completa, y mide la latencia hasta esa finalización |
| Timeout | Interrumpe el thread de quien llama al vencer el plazo | Hace fallar el future devuelto con `CallTimeoutException` al vencer el plazo, y cancela el stage tardío si es un `Future` (a través de las políticas internas, que sueltan lo que tienen de inmediato: ver [cancelación](#cancelación)) |
| Bulkhead | Ocupa el lugar mientras corre el método; con `maxWait`, espera en un semáforo | Ocupa el lugar hasta que el stage se completa; con `maxWait`, encola la llamada sin bloquear un thread |
| Fallback | Devuelve un valor | Devuelve un valor o un stage |

Reglas que valen para todas las políticas:

- **Un método que lanza una excepción en lugar de devolver un stage** se trata como un stage fallido: las políticas ven la excepción y, si nada la recupera, el future devuelto falla con ella. Un método que devuelve `null` en lugar de un stage falla de la misma forma con una `NullPointerException`.
- **Las fallas se desenvuelven.** Un stage que falla con `CompletionException` o `ExecutionException` se juzga por su causa, así que `retryOn`, `recordOn`, los classifiers y las firmas de los fallbacks ven tu excepción (`IOException` en el ejemplo), no el envoltorio.
- **Los rechazos hacen fallar el future.** Un breaker abierto, un bulkhead lleno, un adaptive limit lleno o un rate limiter agotado hacen fallar el future devuelto con `CallNotPermittedException`, `BulkheadFullException`, `AdaptiveLimitFullException` o `RateLimitExceededException`.
- **Los callbacks no corren en el timer.** Los reintentos diferidos, los hedges, las esperas del rate limiter y los timeouts se disparan en un timer de la librería, que pasa el trabajo a un thread virtual nuevo; lo mismo hace una llamada en cola de un bulkhead cuando obtiene su lugar. Ese thread tiene el context class loader de quien llama (el del thread que hizo la llamada) y ningún `ThreadLocal`, MDC ni valor thread-local heredado: nunca los de otro request. Para llevar ahí el MDC, el tracing u otros thread-locals, registra un [propagador de contexto](#context) (en los métodos `Mono` y `Flux`, el contexto de Reactor llega a cada intento).

Una llamada que vence su timeout, del mismo test:

<!-- snippet: async-timeout -->
```java
CompletableFuture<String> eta = tracking.eta("p-1").toCompletableFuture();

assertThatThrownBy(() -> eta.get(5, TimeUnit.SECONDS))
        .isInstanceOf(ExecutionException.class)
        .hasCauseInstanceOf(CallTimeoutException.class);   // after 100 ms; no thread was blocked
```

Cuando haces `join()` o `get()` sobre el future, el JDK envuelve la falla: `join()` lanza `CompletionException` y `get()` lanza `ExecutionException`, con la excepción de la política como causa.

## Contexto: MDC, tracing y otros thread-locals :id=context

*Desde 1.4.0.*

El trabajo que una política arranca después corre en un thread virtual nuevo, que no tiene ninguno de los thread-locals de quien llama. Sin nada más, el segundo intento de un retry escribe logs sin el MDC del request, y un span que empiece ahí no tiene padre. Registra un `ContextPropagator`, y la librería captura los valores de quien llama cuando empieza una llamada asíncrona y los restaura alrededor de ese trabajo: el siguiente intento de un retry, un hedge, el arranque diferido de un rate limiter, una llamada en cola de un bulkhead cuando obtiene su lugar, un timeout asíncrono que se dispara. El fallback, y tus stages dependientes que se completan en ese thread, también los ven.

Un propagador de MDC, de `examples/src/test`:

<!-- snippet: context-mdc -->
```java
public final class MdcPropagator implements ContextPropagator {

    @Override
    public Snapshot capture() {
        Map<String, String> captured = MDC.getCopyOfContextMap();     // on the caller's thread
        return () -> {
            Map<String, String> previous = MDC.getCopyOfContextMap(); // on the thread that runs the work
            set(captured);
            return () -> set(previous);                               // after the work, on the same thread
        };
    }

    private static void set(Map<String, String> values) {
        if (values == null) {
            MDC.clear();
        } else {
            MDC.setContextMap(values);
        }
    }
}
```

Registrado en el registro:

<!-- snippet: context-register -->
```java
ResilienceRegistry registry = ResilienceRegistry.builder()
        .contextPropagator(new MdcPropagator())
        .build();
TrackingClient tracking = Resilient.of(TrackingClient.class, http, registry);

MDC.put("requestId", "r-42");
CompletableFuture<String> status = tracking.track("p-1");
// every attempt, the retries on new virtual threads included, logs with requestId=r-42
```

- **`capture()`** corre en el thread de quien llama, una vez por llamada asíncrona y por política que pueda arrancar trabajo después. Las llamadas sincrónicas no capturan nada: sus reintentos y timeouts se quedan en el thread de quien llama.
- **`restore()`** corre en el thread que ejecuta el trabajo, y el scope que devuelve se cierra después del trabajo, en el mismo thread. Con un `ManualClock` ese thread es el que avanza el reloj ([testing](testing.md)), así que `close()` debe devolverle lo que tenía, como hace `MdcPropagator`.
- **Un snapshot puede no restaurarse nunca** (el primer intento tiene éxito, o la llamada se cancela), así que no debe retener nada que haya que liberar.
- **Varios propagadores** se restauran en el orden en que se registraron, y se cierran en el orden inverso.
- **Fallas.** `capture()` lanza: la llamada falla con esa excepción, como si el método la hubiera lanzado. `restore()` lanza: ningún intento empieza sin su contexto, y la llamada falla con esa excepción; un timeout que se dispara o una espera del bulkhead que vence terminan la llamada igual, y la excepción va al manejador de excepciones no capturadas del thread. `close()` lanza: la excepción va a ese manejador.
- **Los métodos `Mono` y `Flux`** no lo necesitan: el contexto de Reactor llega a cada intento, y la propagación automática de contexto de Reactor cubre los thread-locals.
- **Costo.** Sin propagador, nada. Con uno, `capture()` corre cuando empieza cada llamada asíncrona, también las que nunca arrancan trabajo después; `MDC.getCopyOfContextMap()` copia el mapa cada vez.

### La propagación de contexto de Micrometer :id=context-micrometer

Con `io.micrometer:context-propagation` en el class path (lo trae Micrometer Tracing; en Spring Boot la integración puede registrar este propagador por su cuenta, ver [más abajo](#context-frameworks)), un solo propagador de `resilience4cata-micrometer` lleva todos los valores que esa librería conoce: los de los accessors que encuentra a través de `ServiceLoader`, como el de Micrometer Observation, y el MDC una vez registrado su accessor:

<!-- snippet: context-micrometer -->
```java
ContextRegistry.getInstance().registerThreadLocalAccessor(new Slf4jThreadLocalAccessor()); // the MDC

ResilienceRegistry registry = ResilienceRegistry.builder()
        .contextPropagator(MicrometerContextPropagator.create())
        .build();
```

`MicrometerContextPropagator.create(ContextSnapshotFactory)` acepta una factory propia: otro `ContextRegistry`, o `clearMissing(true)` para que el trabajo no vea ningún valor que quien llama no tenía.

### Spring Boot, Micronaut y Quarkus :id=context-frameworks

*Desde 1.4.0.*

Declara beans `ContextPropagator`. La integración registra cada uno en el registro que construye, en el orden de `@Order` en Spring Boot y Micronaut, y en el orden de `@Priority`, la más alta primero, en Quarkus.

Micronaut registra además uno propio, y Spring Boot también cuando lo activas, para que la traza del llamante llegue a los intentos sin escribir código:

- **Spring Boot:** con `resilience4cata.spring.context-propagation.enabled=true`, un `MicrometerContextPropagator`, cuando `resilience4cata-micrometer` e `io.micrometer:context-propagation` están en el class path (Micrometer Tracing trae el segundo). Un bean `MicrometerContextPropagator` tuyo lo reemplaza. Está desactivado por defecto porque `captureAll()` de Micrometer asigna memoria en cada llamada asíncrona, también en las que salen bien al primer intento y nunca arrancan trabajo en otro hilo ([benchmarks](../benchmarks.md#context-defaults)).
- **Micronaut:** un propagador del `PropagatedContext` de Micronaut, que guarda su tracing, su propagación del MDC y los elementos que añadas. No necesita ninguna dependencia, y un llamante sin contexto no captura nada. `resilience4cata.micronaut.context-propagation.enabled=false` lo desactiva. Con `micronaut.propagation=scoped-value` no se registra: Micronaut restaura un scoped value solo alrededor del código que él mismo ejecuta, no antes y después del trabajo que arranca otro hilo.
- **Quarkus:** un [`OpenTelemetryContextPropagator`](opentelemetry.md#context), cuando están `quarkus-opentelemetry`, con su tracing activo, y `resilience4cata-opentelemetry`: el span actual llega a los intentos, y Quarkus pone sus ids de traza y de span en el MDC de estos. `quarkus.resilience4cata.context-propagation.enabled=false` (en construcción) lo desactiva. Para cualquier otra cosa, declara un bean `ContextPropagator`.
- **OpenTelemetry sin Micrometer** (el agente Java, o el SDK configurado a mano) en Spring Boot: declara `OpenTelemetryContextPropagator.create()` como bean `ContextPropagator` ([OpenTelemetry](opentelemetry.md#context)). En Micronaut, `micronaut-tracing-opentelemetry` guarda el contexto de OpenTelemetry en `PropagatedContext`, así que el propagador de arriba ya lleva el span.

Si además declaraste un propagador de MDC propio y registraste el accessor del MDC en Micrometer, el MDC se restaura dos veces con los mismos valores: quédate con uno de los dos.

## Cancelación

Cancelar el future que devuelve un método async (con `cancel(...)`, o con `completeExceptionally` y una `CancellationException`) cancela la llamada que hay dentro, a través de todas las capas: cada política pasa la cancelación al stage que está esperando, hasta llegar al stage que devolvió tu método, que se cancela si es un `Future`. Qué hace cada política:

| Política | Al cancelar |
|---|---|
| Retry | No empieza más intentos: un backoff pendiente se cancela, y el intento en curso también |
| Hedge | No empieza más intentos: la espera pendiente se cancela, y todos los intentos en curso también. Un hedge cancela también a sus propios perdedores de la misma forma, con una `HedgeCancelledException` |
| Circuit breaker | No registra nada, como una llamada ignorada: un permiso de half-open se devuelve |
| Rate limiter con `maxWait` | Una llamada que todavía espera su permiso nunca empieza, y el permiso se devuelve (como cuando se interrumpe una espera sincrónica). Una llamada que ya empezó conserva su permiso |
| Adaptive limit | Libera el lugar en cuanto el stage termina, sin muestra: una llamada cancelada no dice nada de la dependencia |
| Timeout | Cancela su plazo: no hay `CallTimeoutException` ni evento `TimedOut` |
| Bulkhead | Libera el lugar en cuanto termina el stage, que para un `CompletableFuture` es de inmediato. Una llamada todavía encolada (`maxWait`) sale de la cola y nunca empieza |
| Fallback | No corre: nadie espera un resultado alternativo |

Una cancelación no publica eventos: ni `GaveUp`, ni `Retry`, ni falla, ni rechazo. Las capas internas ya soltaron lo que tenían antes de que corran los callbacks que adjuntaste al future, así que un callback puede empezar una llamada nueva en el lugar que se liberó.

Para tener en cuenta:

- **La cancelación llega al stage, no al trabajo detrás de él.** Cancelar un `CompletableFuture` lo completa; no interrumpe el código que lo habría completado. El bulkhead libera su lugar cuando termina el stage, así que si tu stage no es un `Future`, o ignora `cancel`, el lugar sigue ocupado (y el breaker registra el resultado tardío) hasta que el stage se complete.
- **Cancela el future que devolvió el método.** Un future derivado de él (`thenApply`, `whenComplete`, `copy()` y similares) es un `CompletableFuture` nuevo: cancelarlo no llega a la llamada, como en el JDK.
- **La cancelación y la finalización compiten de forma segura.** Si la llamada termina en el mismo momento, gana la que llegue primero; los lugares y permisos se liberan exactamente una vez en cualquier caso.
- `Pipeline.executeAsync` se comporta igual.

## Fallbacks

Un fallback hermano de un método async devuelve el tipo del valor `T` o un `CompletionStage<T>` (en el ejemplo, `unknown` devuelve un stage). Una clase handler implementa `FallbackHandler<T>` o `FallbackHandler<CompletionStage<T>>`. El fallback corre cuando el retry se rinde, y también ante rechazos y timeouts, igual que su forma sincrónica. Ver [fallback](../policies/fallback.md).

## Stages con wildcard

El tipo de retorno puede ser `CompletionStage<? extends X>` o `CompletableFuture<? extends X>`; `?` solo significa `? extends Object`. Las políticas trabajan entonces con `X`: los fallbacks devuelven un `X` (o un stage de uno), y los classifiers deben aceptar `X`.

<!-- snippet: async-wildcard -->
```java
public interface ParcelClient {

    @Retry(maxAttempts = 2, delay = "10ms")
    @Fallback(method = "noWeight")
    CompletionStage<? extends Number> weight(String parcel);

    default Integer noWeight(String parcel, Exception failure) {
        return 0;
    }
}
```

## Qué no está soportado

- **Otros tipos de stage son errores de compilación** ([`R4C-ASY-001`](../errors.md#r4c-asy-001)): `CompletionStage` crudo, `? super X`, y los subtipos de `CompletionStage` distintos de `CompletableFuture`.
- **El `Mono` y el `Flux` de Reactor están soportados** con `resilience4cata-reactor`: consulta [Project Reactor](reactor.md). **Los demás tipos reactivos son errores de compilación** ([`R4C-ASY-002`](../errors.md#r4c-asy-002)): `Flow.Publisher` y los demás `Publisher` de Reactive Streams (`Flowable` de RxJava), `Uni` y `Multi` de Mutiny, y los tipos de RxJava. Solo construyen un pipeline que se ejecuta al suscribirse, así que las políticas protegerían su construcción, no el trabajo. Convierte a un `CompletionStage` en la implementación (`uni.subscribeAsCompletionStage()`), o a un `Mono` o un `Flux`.
- **Otros tipos asíncronos se tratan como sincrónicos.** Un método que devuelve `java.util.concurrent.Future` o cualquier otra cosa se protege como cualquier método sincrónico: las políticas ven solo la llamada que *devuelve* el objeto, no el trabajo que representa.

> [!WARNING]
> Si un método devuelve un `Future`, ni el timeout ni el retry se aplican al resultado. Devuelve un `CompletableFuture`, o envuelve el trabajo en uno.

## Costo

Las llamadas async asignan memoria: cada capa crea futures y pasa por callbacks de `CompletableFuture`, que es el precio de no bloquear threads. Las llamadas sincrónicas no se ven afectadas.

> [!MEASURED]
> Un timeout async con un stage pendiente cuesta 152 ns y 192 B en un thread, contra 598 ns y 240 B de Resilience4j 2.4.0 (AWS Graviton3 `c7g.xlarge`). [Benchmarks](../benchmarks.md#cierre-del-mvp-classifier-pipeline-eventos-testkit-2026-10-24-aws-graviton3)

## Ver también

- `Pipeline.executeAsync(...)` da el mismo comportamiento sin anotaciones ([Pipeline](pipeline.md)).
- Con un `ManualClock`, los delays y timeouts async corren en el thread que avanza el reloj ([tests](testing.md)).
- Por qué el contexto se captura cuando empieza la llamada, y las reglas de fallas en detalle ([diseño](../design.md#context)).
