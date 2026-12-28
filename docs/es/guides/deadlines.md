# Deadlines

Un método protegido que llama a otro le da todo su propio presupuesto: un retry empieza un intento cuando a quien llama no le queda tiempo para él, y un timeout espera su valor completo cuando quien llamó ya se rindió. Un `Deadline` es un momento que respeta toda llamada protegida hecha dentro de él, así que una llamada anidada recibe solo el tiempo que queda.

*Desde 1.4.0.*

## Una llamada dentro de un deadline

El cliente de este ejemplo tiene un timeout por intento y tres intentos:

<!-- snippet: deadline-client -->
```java
public interface PricingClient {

    @Retry(maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout("200ms")                     // per attempt
    String quotePrice(String sku);
}
```

Llamado dentro de un deadline de 500 ms:

<!-- snippet: deadline-run -->
```java
String price = Deadline.after(Duration.ofMillis(500)).call(() -> pricing.quotePrice("sku-1"));
```

Si el servicio de precios no responde nunca:

```text
  0 ms  intento 1, timeout = min(200, 500) = 200   -> falla a los 200
200 ms  espera 150
350 ms  intento 2, timeout = min(200, 150) = 150   -> el deadline lo corta a los 500
500 ms  quedan 0 ms: el intento 3 no empieza
        el retry abandona (Reason.DEADLINE) y lanza la CallTimeoutException del intento 2
```

Quien llama espera como mucho 500 ms; sin el deadline, 200 + 150 + 200 + 150 + 200 = 900 ms. Si en cambio el servicio falla rápido, digamos en 10 ms, los tres intentos empiezan a los 0, 160 y 320 ms: el deadline les deja tiempo y no corta nada.

`run(Runnable)` hace lo mismo para trabajo que no devuelve nada. `call` deja pasar una excepción comprobada sin cambios. Con un trabajo que lanza dos, como el `chain.doFilter(request, response)` de un filtro de servlets con su `IOException` y su `ServletException`, `call` declara su supertipo común, `Exception` ([Spring Boot](spring-policies.md#feature-deadlines) muestra el filtro).

## Las llamadas anidadas reciben lo que queda

<!-- snippet: deadline-nested-clients -->
```java
public interface InventoryClient {
    @Timeout("1s")
    String reserve(String sku);
}

public interface PaymentsClient {
    @Retry(maxAttempts = 3, delay = "100ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout("500ms")
    String charge(String card);
}
```

Con un deadline de 1 s alrededor de las dos llamadas, y `reserve` tardando 600 ms:

```text
   0 ms  reserve(...) tarda 600 ms
 600 ms  charge: intento 1, timeout = min(500, 400) = 400   -> falla a los 1000
1000 ms  quedan 0 ms: charge no reintenta y abandona
```

Sin el deadline, `charge` sola podría tardar 500 + 100 + 500 + 100 + 500 = 1700 ms, mucho después de que quien llamó se haya ido.

## Qué hace cada política

| Política | Dentro de un deadline |
|---|---|
| Timeout | Espera el menor entre su valor y el tiempo que queda. Una llamada que empieza sin tiempo falla al instante con `DeadlineExceededException`, sin llamar al método. Cuando el deadline recortó el tiempo, `CallTimeoutException.cutByDeadline()` es `true` y `timeout()` es lo que quedaba |
| Retry | No empieza otro intento si, pasada la espera, no quedaría tiempo: abandona con el último fallo, y `RetryEvent.GaveUp` lleva `Reason.DEADLINE` |
| Hedge | No empieza otro intento una vez pasado el deadline: `HedgeEvent.Skipped` lleva `SkipReason.DEADLINE` |
| Rate limiter, bulkhead | Esperan como mucho el tiempo que queda, y luego rechazan la llamada como lo harían pasado `maxWait` |
| Circuit breaker, límite adaptativo | Nada propio. Un breaker nunca registra una `DeadlineExceededException`: a quien llamó se le acabó el tiempo, la dependencia no falló |
| Fallback | Se ejecuta con el deadline de quien llamó (ver [letra chica](#small-print)) |

Un deadline no detiene nada por sí mismo: un método sin timeout sigue más allá de él, y solo el retry, el hedge y las esperas lo ven. Pon un `@Timeout` en las llamadas cuyo tiempo debe recortar.

`DeadlineExceededException` es una `CallRejectedException`, como los rechazos de un breaker abierto o un bulkhead lleno, así que el código que trata igual todos los rechazos también la trata.

## Un deadline en el método :id=on-the-method

`@Timeout(total = "500ms")` abre un deadline de 500 ms alrededor de cada llamada al método, dentro de su fallback y fuera de su retry, así que un método acota su llamada entera sin que quien llama haga nada: ver [la llamada entera](../policies/timeout.md#total). Dentro del deadline de quien llama, se aplica el que vence primero. Una llamada que llega cuando el deadline de quien llama ya pasó se rechaza antes de ningún intento, y el fallback del método se ejecuta con esa `DeadlineExceededException`.

## Un deadline desde una cabecera de la petición :id=header

El deadline suele venir de quien llama: una cabecera como `X-Request-Timeout` o el `grpc-timeout` de gRPC. Ábrelo donde llega la petición, y toda llamada protegida que la atiende lo respeta. Con el servidor HTTP del JDK:

<!-- snippet: deadline-header -->
```java
server.createContext("/price", exchange -> {
    String header = exchange.getRequestHeaders().getFirst("X-Request-Timeout"); // milliseconds
    Duration allowed = header != null ? Duration.ofMillis(Long.parseLong(header)) : Duration.ofSeconds(2);
    int status;
    String body;
    try {
        body = Deadline.after(allowed).call(() -> pricing.quotePrice("sku-1"));
        status = 200;
    } catch (CallTimeoutException | DeadlineExceededException outOfTime) {
        body = "out of time";
        status = 504;
    }
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
        out.write(bytes);
    }
});
```

Una petición que llega sin tiempo (`X-Request-Timeout: 0`) recibe su 504 sin llegar al servicio de precios. En un framework, el mismo `Deadline.after(...).call(...)` va donde envuelve el hilo que ejecuta el endpoint: un filtro de servlets en [Spring Boot](spring-policies.md#feature-deadlines), un around advice en el controlador en [Micronaut](micronaut-policies.md#feature-deadlines), un interceptor CDI en el recurso en [Quarkus](quarkus-policies.md#feature-deadlines).

## Métodos asíncronos

El deadline viaja con la llamada al trabajo que la librería empieza en otros hilos: los retries asíncronos, los hedges, los arranques diferidos del rate limiter y las llamadas en cola del bulkhead lo ven, con o sin un [propagador de contexto](async.md#context). Abre el deadline alrededor de la llamada que devuelve el future; el future puede completarse mucho después de que `call` haya vuelto, y sus intentos posteriores siguen teniendo el deadline.

El trabajo que el método entrega a un executor propio no lo recibe. Pasa en cambio el tiempo que queda, como timeout del cliente que hace la petición:

<!-- snippet: deadline-remaining -->
```java
Deadline deadline = Deadline.current();
Duration timeout = deadline != null ? deadline.remaining() : Duration.ofSeconds(2);
```

Los métodos `Mono` y `Flux` todavía no ven los deadlines: el contexto de Reactor es su lugar, planificado aparte.

## Probar con un `ManualClock`

Un deadline lee su propio reloj, `System.nanoTime()` por defecto. En un test, dale el reloj del registro, para que el deadline y las políticas avancen juntos:

<!-- not-compiled: the same call as above, with the clock of the testing guide -->
```java
Deadline.after(Duration.ofMillis(500), clock).call(() -> pricing.quotePrice("sku-1"));
```

La [guía de testing](testing.md) muestra cómo construir el registro sobre un `ManualClock`.

## Letra chica :id=small-print

- **Los deadlines se anidan.** Dentro de otro deadline se aplica el que vence primero: `Deadline.after(5s)` dentro de un deadline al que le quedan 200 ms se queda con 200 ms.
- **El fallback se ejecuta con el deadline de quien llamó.** Una llamada protegida hecha en el fallback después de pasado el deadline falla al instante con `DeadlineExceededException`. Un fallback que deba llegar a otro servicio igualmente no debería depender de una llamada protegida.
- **Un timeout recortado por un deadline sigue siendo un timeout** para las políticas que lo rodean: un breaker lo registra como cualquier `CallTimeoutException` de su `recordOn`, y un límite adaptativo lo cuenta como caída. Quien llama con deadlines muy cortos puede, por tanto, abrir un breaker; deja `CallTimeoutException` fuera de `recordOn` si los deadlines de tus clientes varían mucho.
- **Retraso.** Un timeout recortado por un deadline salta tan tarde como lo haría el del propio timeout: como mucho unos dos ticks del watchdog en una llamada síncrona, cada uno un dieciseisavo del timeout más corto.
- **`Pipeline`** respeta los deadlines como el código generado: usa las mismas políticas.
- **Todavía no:** los métodos `Mono` y `Flux`.

## Cuánto cuesta :id=cost

> [!MEASURED]
> En AWS Graviton3 (`c7g.xlarge`, JDK 21), con un retry alrededor de un timeout: una aplicación que nunca crea un deadline casi no paga nada (un fallback asíncrono alrededor de un timeout 0.8 ns, un timeout asíncrono 0.2 ns). Una vez que se usan deadlines, una llamada síncrona sin uno cuesta lo mismo que antes (23.3 ns contra 22.8 ns); una asíncrona cuesta unos 7 ns y 16 B más (31.9 ns, 64 B), por una razón que explican las notas del benchmark. Dentro de un deadline las políticas leen el reloj: 68 ns síncrona, 67 ns asíncrona, y `Deadline.call` mismo 7.7 ns. [Benchmarks: deadlines](../benchmarks.md#deadlines)
