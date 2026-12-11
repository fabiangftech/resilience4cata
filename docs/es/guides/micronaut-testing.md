# Micronaut: tests e imágenes nativas

Cómo probar los beans protegidos en Micronaut y cómo construir una imagen nativa.

## Pruebas :id=testing

Da al contexto de pruebas un bean `ManualClock`: las pausas de reintento, las esperas del bulkhead y del rate
limiter y los timeouts lo siguen, así que una prueba nunca duerme ([guía de pruebas](testing.md)).

<!-- snippet: micronaut-test-clock -->
```java
@Factory
public class Clocks {

    @Singleton
    ManualClock manualClock() {
        return new ManualClock(); // retry pauses, waits and timeouts follow it instead of the system clock
    }
}
```

<!-- snippet: micronaut-test -->
```java
@Inject
OrderService orders;

@Inject
ManualClock clock; // the @Factory above, in src/test

@Inject
OrderRepository repository; // fails the first loads it is told to

@Test
void retriesWithoutSleeping() {
    repository.failures.set(2);

    assertThat(orders.find("42")).isEqualTo(new Order("42"));
    assertThat(clock.elapsed()).isPositive(); // the two pauses, taken on the manual clock
}
```

La clase de prueba se anota con `@MicronautTest` (de `micronaut-test-junit5`).

## Imágenes nativas :id=native

No hay nada que añadir para resilience4cata:

- el procesador de anotaciones escribe metadatos de alcanzabilidad de GraalVM para cada clase generada
  (`META-INF/native-image/dev.resilience4cata.generated/…`), que cubren `Resilient.of` para los beans
  `@ResilientBean`;
- con `-Ar4c.inject=micronaut`, las propias definiciones de beans de Micronaut crean las subclases generadas, sin
  reflexión;
- el endpoint sirve `ResilienceSnapshot.toMap()`, que core construye sin reflexión.

El CI del proyecto construye una imagen nativa de GraalVM 25 de una aplicación pequeña (una clase anotada, una
interfaz `@ResilientBean` con fallback, configuración YAML, health, métricas de Micrometer y el endpoint sobre
Netty, y métodos `Mono` y `Flux` de los dos estilos) con el plugin de Gradle de GraalVM y el procesador de
anotaciones `micronaut-graal` de Micronaut, y corre sus tests dentro de la imagen. Construye la tuya con el plugin de Gradle o de Maven de Micronaut, que
además incluye `application.yml` en la imagen. Las clases de excepción nombradas en la configuración externa
(`retry-on: com.acme.Busy`) se cargan por nombre: nómbralas en las anotaciones, o regístralas para reflexión. La
revisión de reintentos dentro de transacciones (`R4C-MN-005`) lee archivos de clase, así que una imagen nativa la
omite: se ejecuta en el build y las pruebas en la JVM. Los server-sent events en una imagen nativa necesitan una
entrada de reflexión que falta en los metadatos de Netty, ajena a resilience4cata: la primera respuesta chunked
fallaba con `Can't find '[touch]' in io.netty.util.ReferenceCountUtil` hasta que la aplicación registró los métodos
declarados de esa clase (`"allDeclaredMethods": true` en su `reachability-metadata.json`).

> [!MEASURED]
> En la imagen nativa de esa aplicación, resilience4cata añade 1,9 MB de imagen, 5 ms de arranque (32 ms frente a
> 27 ms hasta la primera respuesta) y 3–5 MB de RSS ([Huella en una imagen nativa](../benchmarks.md#native-footprint)).
