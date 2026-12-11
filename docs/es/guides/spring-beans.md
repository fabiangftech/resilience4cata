# Spring Boot: beans anotados

Qué beans protege Spring Boot con el código generado, y cómo: clases anotadas, interfaces anotadas y clientes, y beans reactivos.

## Clases anotadas :id=classes

Anota la clase misma. Es el estilo recomendado en Spring:

<!-- snippet: spring-class -->
```java
@Service
public class OrderService {

    private final OrderRepository orders;

    public OrderService(OrderRepository orders) {
        this.orders = orders;
    }

    @Retry(maxAttempts = 3, delay = "100ms")
    @CircuitBreaker(name = "orders")
    public Order find(String id) {
        return orders.load(id);
    }

    public Order findAgain(String id) {
        return find(id); // a call on this: still retried
    }
}
```

El procesador genera `OrderService$Resilient extends OrderService`, y la integración hace que Spring la
instancie dondequiera que una definición de bean nombre `OrderService` (escaneo de componentes, `@Import`,
`registerBean`). Así:

- el bean sigue siendo un `OrderService`: se inyecta por su clase, sus interfaces, `@Qualifier`, `List<…>`, y
  conserva su nombre, su ámbito y `@Primary` (en el ámbito de petición o de sesión, cada petición o sesión tiene
  su propia instancia de la clase generada, y todas comparten las políticas con nombre);
- las llamadas sobre `this` (`findAgain` llamando a `find`) pasan por las políticas, a diferencia de Spring AOP y
  del propio `@Retryable` de Spring;
- la inyección por constructor funciona como antes: los constructores generados reciben el `ResilienceRegistry`
  (inyectado por tipo) seguido de los parámetros originales, con sus nombres y anotaciones (`@Autowired` en uno de
  varios constructores, `@Qualifier`, `@Value`; ver [clases anotadas](annotated-classes.md#constructor-injection)).
  La inyección por campo y por setter y `@PostConstruct` se heredan.

Un método `@Bean` que devuelve `new OrderService(...)` produciría un bean sin protección, así que el arranque
falla con [`R4C-SPR-001`](../errors.md#r4c-spr-001): registra la clase en su lugar, o devuelve
`new OrderService$Resilient(registry, ...)` desde el método.

**Proxies sobre la clase.** La clase generada no es `final`, así que Spring aún puede poner un proxy basado en
clases alrededor (`@Transactional`, `@Cacheable`, `@Async`, beans con ámbito). El proxy queda fuera de las
políticas. Con transacciones eso supondría una sola transacción para todos los intentos, y cuando un intento
fallido la marca rollback-only, un intento posterior exitoso no puede hacer commit (`UnexpectedRollbackException`).
Por eso un método reintentado o con hedge que además es transaccional (`@Transactional` de Spring o de Jakarta, con
una propagación que se une a una transacción o la inicia) **detiene el arranque** con
[`R4C-SPR-004`](../errors.md#r4c-spr-004). Corrígelo declarando la política en una interfaz que implemente el bean
(el envoltorio de la interfaz queda fuera del proxy de transacciones: una transacción por intento), o moviendo
`@Transactional` a otro bean al que llame el método reintentado. Si lo que quieres es una sola transacción
compartida, pon `resilience4cata.spring.allow-retry-inside-transaction=true`. `@CircuitBreaker`, `@Timeout`,
`@RateLimiter` y `@Bulkhead` ejecutan la llamada una vez y no se comprueban. El override generado repite las
anotaciones del método que sobrescribe, así que un `@Transactional` de Jakarta a nivel de método (que Spring solo
lee en el método invocado) se aplica y se comprueba como el de Spring.

## Interfaces anotadas :id=interfaces

<!-- snippet: spring-interface -->
```java
@Retry(maxAttempts = 3)
@Timeout("2s")
public interface StockClient {

    int available(String sku);
}
```

<!-- snippet: spring-interface-bean -->
```java
@Component
public class HttpStockClient implements StockClient {

    @Override
    public int available(String sku) {
        return 42; // an HTTP call in a real application
    }
}
```

Un bean que implementa una interfaz anotada se reemplaza, una vez inicializado, por
`Resilient.of(StockClient.class, bean, registry)`. Inyecta la interfaz:

<!-- snippet: spring-inject-interface -->
```java
@Component
public class StockReport {

    private final StockClient stock; // the interface: the bean is StockClient$Resilient

    public StockReport(StockClient stock) {
        this.stock = stock;
    }

    public String line(String sku) {
        return sku + ": " + stock.available(sku);
    }
}
```

- El tipo del bean pasa a ser el envoltorio, que implementa solo `StockClient`: inyectar `HttpStockClient`
  falla, como con los proxies JDK, y el informe de arranque dice que inyectes la interfaz.
- El envoltorio se aplica después de todos los demás post-procesadores, así que envuelve sus proxies: una llamada
  reintentada a través de un proxy `@Transactional` obtiene una transacción nueva por intento.
- Las llamadas sobre `this` dentro de `HttpStockClient` no están protegidas (el envoltorio está fuera del objeto).
- Un bean con ámbito de petición o de sesión se envuelve una sola vez, alrededor de su proxy de ámbito: cada
  llamada llega a la instancia de la petición o la sesión en curso.
- Un bean que implementa dos interfaces anotadas, sin que una extienda a la otra, detiene el arranque con
  [`R4C-SPR-003`](../errors.md#r4c-spr-003). Un bean que ya es una clase generada (un método `@Bean` que devuelve
  él mismo `Resilient.of(...)`) se deja como está.
- Un bean del que depende un `BeanPostProcessor` de la aplicación se crea antes de que exista el post-procesador
  del envoltorio, así que quedaría sin envolver: el arranque se detiene con
  [`R4C-SPR-005`](../errors.md#r4c-spr-005). Inyéctalo en ese post-procesador con `ObjectProvider<StockClient>` o
  `@Lazy`. Las clases anotadas no se ven afectadas.

### Clientes de servicio HTTP :id=http-service-clients

Un cliente de servicio HTTP de Spring (`@HttpExchange`, registrado con `@ImportHttpServices`) es una interfaz
anotada cuya implementación crea Spring como un proxy. Pon las políticas en la interfaz: el proxy es un bean que la
implementa, así que se envuelve como cualquier otro.

<!-- snippet: spring-http-service -->
```java
@HttpExchange("/prices")
public interface PriceService {

    @GetExchange("/{sku}")
    @Retry(maxAttempts = 3, delay = "0", retryOn = {HttpServerErrorException.class, ResourceAccessException.class})
    @CircuitBreaker(windowSize = 4, minimumCalls = 4, failureRateThreshold = 50, waitInOpen = "1h",
            recordOn = {HttpServerErrorException.class, ResourceAccessException.class})
    @Timeout("3s") // generous: the first request starts a cold client and server
    @Fallback(method = "fallback")
    String price(@PathVariable String sku);

    /** The backend could not be reached, even after the retries. */
    default String fallback(String sku, ResourceAccessException unreachable) {
        return "unknown";
    }

    /** The breaker is open. */
    default String fallback(String sku, CallNotPermittedException open) {
        return "breaker open";
    }
}
```

<!-- snippet: spring-http-service-import -->
```java
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "prices", types = PriceService.class)
static class Clients {
}
```

- `RestClient` lanza `HttpServerErrorException` ante una respuesta 5xx y `ResourceAccessException` ante un error de
  E/S o un timeout de lectura: esas se reintentan y son fallos para el breaker. Una respuesta 4xx
  (`HttpClientErrorException`) no es ninguna de las dos cosas.
- Los fallbacks son métodos default de la interfaz; la clase generada los llama a través del proxy de Spring.

En Spring Boot 3, que no tiene grupos de servicios HTTP (`@ImportHttpServices`), o para construir tú el cliente,
créalo con `HttpServiceProxyFactory` y decláralo como bean: se envuelve igual.

<!-- snippet: spring-http-service-proxy-factory -->
```java
@Configuration(proxyBeanMethods = false)
static class Clients {

    @Bean
    PriceService priceService(Environment environment) {
        RestClient rest = RestClient.create(environment.getRequiredProperty("prices.url"));
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(rest)).build()
                .createClient(PriceService.class);
    }
}
```

### Spring Cloud OpenFeign :id=openfeign

Una interfaz `@FeignClient` funciona igual: Spring Cloud construye el proxy de Feign mediante un factory bean, y la
integración envuelve lo que devuelve el factory bean.

<!-- snippet: spring-openfeign-client -->
```java
@FeignClient(name = "prices", url = "${prices.url}")
public interface PriceClient {

    @GetMapping("/prices/{sku}")
    @Retry(maxAttempts = 3, delay = "0", abortOn = FeignClientException.class)
    @CircuitBreaker(windowSize = 4, minimumCalls = 4, waitInOpen = "1h", ignoreOn = FeignClientException.class)
    @Timeout("3s") // above the client's read timeout (spring.cloud.openfeign.client.config.prices.read-timeout)
    @Fallback(method = "fallback")
    String price(@PathVariable("sku") String sku);

    /** No answer, even after the retries. */
    default String fallback(String sku, RetryableException unreachable) {
        return "unknown";
    }

    /** The breaker is open. */
    default String fallback(String sku, CallNotPermittedException open) {
        return "breaker open";
    }
}
```

<!-- snippet: spring-openfeign-enable -->
```java
@Configuration(proxyBeanMethods = false)
@EnableFeignClients(clients = PriceClient.class)
static class Clients {
}
```

- Feign lanza `FeignClientException` ante una respuesta 4xx, `FeignServerException` ante una 5xx y
  `RetryableException` ante un error de E/S o un timeout de lectura. `abortOn` e `ignoreOn` dejan las respuestas 4xx
  fuera del retry y del breaker.
- El retryer propio de Spring Cloud OpenFeign está desactivado salvo que configures uno (`Retryer.NEVER_RETRY`).
  Mantenlo así, o cada intento de `@Retry` repetirá la petición por su cuenta.
- Pon el timeout de lectura del cliente (`spring.cloud.openfeign.client.config.prices.read-timeout`) por debajo de
  `@Timeout`: así una respuesta lenta termina como `RetryableException`, se reintenta, y el fallback responde tras el
  último intento.
- Deja `spring.cloud.openfeign.circuitbreaker.enabled` desactivado, su valor por defecto: el breaker de
  resilience4cata ocupa su lugar. Si lo activas, Spring Cloud CircuitBreaker envuelve cada fallo en
  `NoFallbackAvailableException`, así que `abortOn`, `ignoreOn` y el parámetro de excepción del fallback dejan de ver
  las excepciones de Feign: una respuesta 4xx se reintenta, y una respuesta lenta llega al llamador en vez de al
  fallback.
- Probado con Spring Cloud OpenFeign 5.1 sobre Spring Boot 4.2, y con 4.3 sobre Spring Boot 3.5.16 y 3.5.0. Cada
  tren de versiones de Spring Cloud admite una línea de Spring Boot y lo comprueba al arrancar; ninguno admite Spring
  Boot 4.1.
- En una imagen nativa, deja `spring.cloud.openfeign.lazy-attributes-resolution` desactivado: el procesamiento AOT
  de Spring Cloud OpenFeign no lo admite. Los atributos del cliente, `url` entre ellos, quedan entonces fijados en
  tiempo de build; un `RequestInterceptor` todavía puede cambiar el destino en ejecución (`RequestTemplate.target`).
  La CI del proyecto ejecuta un cliente OpenFeign en una imagen nativa de Spring Boot 4.2
  ([AOT e imágenes nativas](spring-testing.md#aot)).
- Sin Spring, envuelve un cliente Feign con `Resilient.of` ([Feign](http-calls.md#feign)).

## Beans reactivos :id=reactive

Los beans cuyos métodos devuelven el `Mono` o el `Flux` de Reactor se protegen igual, tanto clases como interfaces anotadas, con `resilience4cata-reactor` en el classpath (no forma parte de `resilience4cata-all`: [instalación](../start/installation.md)). Cada suscripción es una llamada a través de las políticas; en un `Flux`, el retry y el fallback solo actúan antes del primer elemento, y `@Timeout` es el tiempo sin un elemento ([Project Reactor](reactor.md)).

<!-- snippet: spring-reactive-bean -->
```java
@Retry(name = "ticks", maxAttempts = 3, delay = "5ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
@Timeout("300ms")
@Bulkhead(name = "ticks", maxConcurrent = 1)
public Flux<String> ticks(String sku) {
    return backend.ticks(sku);
}
```

En WebFlux, devuelve el `Mono` o el `Flux` del bean desde el controller tal cual; un `Flux` se puede transmitir como server-sent events:

<!-- snippet: spring-reactive-endpoint -->
```java
@GetMapping(value = "/ticks/{sku}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
Flux<String> ticks(@PathVariable String sku) {
    return quotes.ticks(sku);   // the bean's Flux as it is: server-sent events
}
```

- **El contexto de Reactor** que escribe un `WebFilter` (tracing, el `ReactiveSecurityContextHolder` de Spring Security, un request id) llega a cada intento y al fallback.
- **Un fallo antes del primer elemento** pasa por tus `@ExceptionHandler` como cualquier otro (un `CallTimeoutException` mapeado a 504, por ejemplo). Después del primer elemento de un stream la respuesta ya empezó, así que un fallo termina el stream.
- **Un cliente que se desconecta** cancela la llamada a través de cada política: se cancela el `Mono` o el `Flux` del delegado y el bulkhead libera su lugar.
- **Un `@Transactional` reactivo** alrededor de un método `Mono` o `Flux` con retry o hedge de una clase anotada hace fallar el arranque, como en los demás métodos ([R4C-SPR-004](../errors.md#r4c-spr-004)).
