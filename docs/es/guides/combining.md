# Combinar políticas

Una política rara vez resuelve un problema sola. Esta guía hace crecer un método política a política, desde un retry
simple hasta un stack con timeout, circuit breaker y fallback, y en cada paso dice qué problema resuelve la política
nueva y qué cambia para las demás. Después vienen los stacks para otros problemas (una dependencia lenta, la cuota de
un proveedor, una capacidad que nadie conoce) y, al final, cómo escribir el stack completo una vez y reutilizarlo.

Los ejemplos son interfaces de Java plano envueltas con `Resilient.of`. Las mismas anotaciones funcionan en beans de
[Spring](spring-policies.md), [Micronaut](micronaut-policies.md) y [Quarkus](quarkus-policies.md). Todos los ejemplos
compilan, y lo que el texto dice de ellos se ejecuta en un test.

## De un vistazo :id=at-a-glance

| Paso | Agrega | Porque |
|---|---|---|
| [1](#retry) | `@Retry` | Algunas fallas desaparecen si vuelves a intentar |
| [2](#timeout) | `@Timeout` | Un intento que se cuelga nunca falla, así que nunca se reintenta |
| [3](#circuit-breaker) | `@CircuitBreaker` | Cuando la dependencia está caída, los reintentos solo suman carga |
| [4](#fallback) | `@Fallback` | Al que llama le sirve más una respuesta degradada que una excepción |

En el orden que las escribas, se anidan como `Fallback → Retry → CircuitBreaker → Timeout → método`, el
[orden por defecto](../policies/README.md#default-order).

## 1. Retry: volver a intentar :id=retry

Una consulta de stock falla de vez en cuando por una conexión cortada, y el siguiente intento suele funcionar.
Reintenta los errores de I/O, y solo esos: un `IllegalArgumentException` por un SKU desconocido fallaría igual tres
veces.

<!-- snippet: combining-retry -->
```java
@Retry(maxAttempts = 3, delay = "200ms", retryOn = IOException.class)
String availability(String sku) throws IOException;
```

Dos `IOException` y luego una respuesta: el que llama recibe la respuesta, después de tres llamadas. Un
`IllegalArgumentException` le llega después de una. Las esperas crecen (200 ms, luego 400 ms) y son aleatorias
(`jitter = FULL` por defecto), para que los que fallaron juntos no reintenten juntos.

Reintenta solo lo que es seguro repetir: una lectura, o una escritura con clave de idempotencia
([llamadas HTTP](http-calls.md#idempotency)).

## 2. Timeout en cada intento :id=timeout

Un retry maneja fallas, pero un intento que se cuelga nunca falla: el que llama espera lo mismo que la dependencia. Un
timeout convierte el cuelgue en una falla.

<!-- snippet: combining-timeout -->
```java
@Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
@Timeout("1s")
String availability(String sku) throws IOException;
```

- **Por intento.** El timeout está dentro del retry, así que cada intento tiene su propio segundo. Un intento que se
  cuelga se interrumpe al segundo y falla con `CallTimeoutException`, y empieza el siguiente.
- **Agrégalo a `retryOn`.** `CallTimeoutException` no es un `IOException`. Con `retryOn = IOException.class` solo, el
  primer timeout terminaría la llamada. El `retryOn` por defecto (`Exception`) lo incluye.
- **La llamada completa** puede tardar hasta 3 × 1 s más las esperas. Para acotarla, usa
  [`@TimeBudget`](../policies/README.md#time-budget), que revisa la suma al compilar, o un solo plazo alrededor de
  todos los intentos con [`@PolicyOrder({TIMEOUT, RETRY})`](../policies/README.md#changing-the-order).

## 3. Circuit breaker: dejar de insistir :id=circuit-breaker

Cuando el servicio de inventario está caído por minutos, cada llamada sigue haciendo tres intentos y esperando entre
ellos. Es el triple de carga sobre un servicio que intenta recuperarse, y fallas lentas para los que llaman. Un
circuit breaker nota la tasa de fallas y, mientras está abierto, hace fallar las llamadas al instante.

<!-- snippet: combining-breaker -->
```java
@Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
@CircuitBreaker(name = "inventory", windowSize = 20, minimumCalls = 4)
@Timeout("1s")
String availability(String sku) throws IOException;
```

El breaker está dentro del retry, así que registra cada intento. Con el servicio caído:

1. La primera llamada hace tres intentos. Se registran tres fallas, y el que llama recibe el `IOException`.
2. El primer intento de la segunda llamada es la cuarta falla: alcanzado `minimumCalls = 4` y con 100% de fallas, el
   breaker se abre. El siguiente intento se rechaza con `CallNotPermittedException`, que un retry nunca reintenta, así
   que la llamada termina ahí en vez de esperar su backoff.
3. Las llamadas siguientes fallan al instante con `CallNotPermittedException`, sin llegar al servicio, hasta que pasa
   `waitInOpen` (60 s por defecto) y unas pocas llamadas de prueba revisan si se recuperó.

`minimumCalls = 4` hace corto el ejemplo. En producción, deja que el breaker vea suficientes llamadas para juzgar: por
defecto, una ventana de 100 llamadas, todas necesarias. Para un método que se llama pocas veces por minuto, usa una
[ventana de tiempo](../policies/circuit-breaker.md#attributes). Con `@PolicyOrder({CIRCUIT_BREAKER, RETRY})` el
breaker registra cada llamada una vez en vez de cada intento ([cambiar el orden](../policies/README.md#changing-the-order)).

## 4. Fallback: responder igual :id=fallback

Ahora el que llama recibe un `IOException`, un `CallTimeoutException` o un `CallNotPermittedException`. Si la página
puede mostrar "desconocido" en vez de un error, dilo con un fallback.

<!-- snippet: combining-fallback -->
```java
@Fallback(method = "availabilityUnknown")
@Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
@CircuitBreaker(name = "inventory", windowSize = 20, minimumCalls = 4)
@Timeout("1s")
String availability(String sku) throws IOException;

default String availabilityUnknown(String sku, Exception failure) {
    return "unknown, check again later";
}
```

El fallback siempre es la capa más externa, así que ve el resultado final: la última falla cuando los reintentos se
rinden, y el rechazo de un breaker abierto. Con el servicio caído, la primera llamada responde "unknown" después de
sus tres intentos, y una vez abierto el breaker, las llamadas responden "unknown" al instante, sin llegar al servicio.

- **Recibe `Exception`**, así que un `Error` (`OutOfMemoryError`, `StackOverflowError`) sigue llegando al que llama.
- **Para responder distinto mientras el breaker está abierto**, agrega una sobrecarga que reciba
  `CallNotPermittedException` ([con un fallback](../policies/circuit-breaker.md#with-a-fallback)). Gana la sobrecarga
  más específica.
- **Para manejar solo algunas fallas**, acota el parámetro o usa `applyOn` y `skipOn`
  ([Fallback](../policies/fallback.md#sibling-methods)).

## Otros problemas, otros stacks :id=other-stacks

### Una dependencia lenta: bulkhead y timeout :id=bulkhead

Un servicio de reportes que se pone lento no falla: deja tus hilos esperando, hasta que no queda ninguno para lo
demás. Un bulkhead limita cuántas llamadas corren a la vez, y un timeout cuánto tiempo ocupa cada una su lugar.

<!-- snippet: combining-bulkhead -->
```java
@Bulkhead(name = "reports", maxConcurrent = 10)
@Timeout("5s")
@Fallback(method = "reportLater")
String report(String id);

default String reportLater(String id, BulkheadFullException full) {
    return "report " + id + " is queued";
}
```

- **Diez a la vez.** La undécima llamada concurrente se rechaza al instante (`maxWait` es 0 por defecto) con
  `BulkheadFullException`, y responde el fallback.
- **El timeout está fuera del bulkhead**, así que un lugar se ocupa solo mientras el método corre, nunca más de cinco
  segundos. Un bulkhead fuera del timeout retendría su lugar hasta que saltara el timeout.
- **El fallback recibe solo `BulkheadFullException`.** Un timeout sigue llegando al que llama como
  `CallTimeoutException`.
- **Un circuit breaker nunca cuenta un bulkhead lleno** como falla: es tu propia carga, no una dependencia que falla.

### La cuota de un proveedor: rate limiter :id=rate-limiter

Un proveedor de SMS acepta 10 mensajes por segundo y responde 429 por encima de eso. Quédate bajo la cuota de tu lado.

<!-- snippet: combining-rate-limiter -->
```java
@RateLimiter(name = "sms", permits = 10, period = "1s", maxWait = "500ms")
@Fallback(method = "sendLater")
String send(String phone, String text);

default String sendLater(String phone, String text, RateLimitExceededException limited) {
    return "queued for " + phone;
}
```

- **Una ráfaga de 10, luego un permiso cada 100 ms.** El undécimo mensaje en el mismo instante espera 100 ms su
  permiso y se envía.
- **`maxWait` acota la espera.** Una llamada cuyo permiso está a más de 500 ms se rechaza con
  `RateLimitExceededException`, y el fallback deja el mensaje en cola.
- **Comparte la cuota con `name`.** Todos los métodos con `name = "sms"` toman permisos del mismo limiter.
- **No reintentes un rechazo sin querer.** Un `@Retry` externo reintenta `RateLimitExceededException` después de su
  espera. Agrégalo al `abortOn` del retry cuando la razón es la cuota.

### Capacidad desconocida: adaptive limit :id=adaptive-limit

Un backend de búsqueda aguanta 30 consultas concurrentes un día tranquilo y 8 durante un reindexado, y nadie puede
decirte cuál toca. Un adaptive limit mide la latencia y mueve el límite solo.

<!-- snippet: combining-adaptive-limit -->
```java
@AdaptiveLimit(name = "search", maxLimit = 100)
@Timeout("500ms")
@Fallback(method = "noResultsYet")
List<String> search(String query);

default List<String> noResultsYet(String query, AdaptiveLimitFullException overloaded) {
    return List.of();
}
```

- **Parte en `initialLimit`** (20) y se mueve entre `minLimit` y `maxLimit` según cambia la latencia.
- **El timeout lo alimenta.** Está dentro del límite, así que un `CallTimeoutException` cuenta como descarte, una señal
  de sobrecarga que baja el límite.
- **Las llamadas sobre el límite actual** se rechazan al instante con `AdaptiveLimitFullException`, y el fallback
  devuelve cero resultados en vez de un error.

### Latencia de cola: hedge :id=hedge

Cuando el p99 está muy por encima del p50 en una lectura idempotente sobre backends replicados, un segundo intento
iniciado tras una espera corta suele terminar primero. `@Hedge` ocupa el lugar de `@Retry` en el stack y funciona en
métodos que devuelven `CompletableFuture`. [Hedge](../policies/hedge.md#with-other-policies) tiene un stack completo
con breaker, timeout y fallback.

## El stack completo, una vez: un bundle :id=bundle

Todos los clientes de un proveedor necesitan el mismo stack, y copiar cuatro anotaciones en cada método termina
divergiendo. Escríbelas una vez como [bundle](bundles.md):

<!-- snippet: combining-bundle -->
```java
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.ResiliencePolicy;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.TimeBudget;
import dev.resilience4cata.annotation.Timeout;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@ResiliencePolicy
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.METHOD, ElementType.TYPE})
@Retry(maxAttempts = 3, delay = "200ms")
@CircuitBreaker(name = "partner", windowSize = 20, minimumCalls = 4)
@Timeout("1s")
@TimeBudget("4s")          // 3 × 1s + waits 200ms + 400ms = 3.6s: checked when you compile
public @interface PartnerCall {
}
```

Luego ponlo en la interfaz, y cambia por método solo lo que difiere:

<!-- snippet: combining-bundle-usage -->
```java
@PartnerCall
public interface PaymentsApi {

    @Fallback(method = "pending")
    String status(String paymentId);

    @Retry(maxAttempts = 1)                  // never repeat a charge: the bundle's retry, one attempt
    String charge(String orderId);

    @PolicyOrder({CIRCUIT_BREAKER, RETRY})   // the breaker counts each refund once, not each attempt
    String refund(String paymentId);

    default String pending(String paymentId, CallNotPermittedException open) {
        return "pending";                    // only while the breaker is open
    }
}
```

- **Todos los métodos reciben el bundle.** Una anotación escrita en un método gana a la del bundle, atributo por
  atributo: `charge` conserva el breaker y el timeout, pero hace un solo intento.
- **Un breaker para el proveedor.** Los tres métodos comparten el breaker llamado `partner`: cuando el proveedor está
  caído, todos fallan rápido.
- **El orden puede cambiar por método**, como en `refund`. El fallback sigue siendo el más externo.
- **Cambia los números sin recompilar.** Cada instancia con nombre lee sus valores de la
  [configuración](configuration.md): la clave `instances.partner.circuitBreaker.waitInOpen`, por ejemplo. El
  presupuesto de tiempo se revisa de nuevo con los valores configurados al envolver la interfaz.

## Errores a evitar :id=mistakes

- **Reintentar lo que no es seguro repetir.** Un pago, un correo o un insert sin clave de idempotencia pueden ocurrir
  dos veces. Usa `maxAttempts = 1` en esos, como `charge` arriba.
- **Acotar `retryOn` y olvidar el timeout.** `CallTimeoutException` no es un `IOException` (paso 2).
- **Un rate limiter fuera del breaker.** Gastaría permisos en llamadas que el breaker luego rechaza. El orden por
  defecto lo pone dentro.
- **Un bulkhead fuera del timeout.** Retendría su lugar hasta que saltara el timeout. El orden por defecto lo pone
  dentro.
- **Un fallback que esconde bugs.** Un fallback que recibe `Throwable` también responde por un `OutOfMemoryError` o un
  `NullPointerException` de tu propio código. Recibe la excepción más acotada que signifique "falló la dependencia".
- **Reintentos sin un límite total.** Tres intentos con un timeout cada uno pueden tardar más de lo que espera el que
  llama. Agrega `@TimeBudget` y deja que el compilador haga la suma.
