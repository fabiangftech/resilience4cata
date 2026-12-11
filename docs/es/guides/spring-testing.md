# Spring Boot: tests e imágenes nativas

Cómo probar los beans protegidos en Spring Boot y cómo construir una imagen nativa.

## Pruebas :id=testing

Declara un bean `ManualClock`: las pausas de retry, las esperas de bulkhead y rate limiter y los timeouts lo
siguen, así que una prueba nunca duerme ([guía de pruebas](testing.md)).

<!-- snippet: spring-test -->
```java
@TestConfiguration
static class TestClock {

    @Bean
    ManualClock clock() {
        return new ManualClock(); // retry pauses, waits and timeouts follow it instead of the system clock
    }
}

@Autowired
OrderService orders;

@Autowired
ManualClock clock;

@Autowired
OrderRepository repository; // fails the first loads it is told to

@Test
void retriesWithoutSleeping() {
    repository.failures.set(2);

    assertThat(orders.find("42")).isEqualTo(new Order("42"));
    assertThat(clock.elapsed()).isPositive(); // the two pauses, taken on the manual clock
}
```

Dobles de prueba de beans protegidos:

- `@MockitoBean` reemplaza el bean por el mock sin envolver, sin las políticas, para una interfaz o una clase
  anotada.
- `@MockitoSpyBean` sobre una interfaz anotada también inyecta el spy sin envolver, así que `verify(spy)` funciona;
  sobre una clase anotada el spy conserva las políticas.
- Un contexto de test compartido por varias clases de test comparte un registry, así que un breaker abierto sigue
  abierto entre ellas: reinícialo con `registry.circuitBreaker(id).reset()`, o usa `@DirtiesContext`.


## AOT e imágenes nativas :id=aot

Spring AOT (el paso de procesamiento de una imagen nativa, o de una aplicación JVM optimizada con AOT) funciona:

- el reemplazo de las clases anotadas ocurre mientras se procesan las definiciones de beans, así que el código
  generado llama directamente a `new OrderService$Resilient(...)`, y el post-procesador que las reemplazó queda
  fuera del contexto optimizado;
- los beans de interfaces se siguen envolviendo en tiempo de ejecución con `Resilient.of`, que encuentra
  `StockClient$Resilient` por nombre. El procesador de anotaciones escribe metadatos de alcanzabilidad de GraalVM
  para cada clase generada (`META-INF/native-image/dev.resilience4cata.generated/…`), así que no hacen falta
  hints de Spring en tiempo de ejecución;
- las propiedades se leen en tiempo de ejecución, pero las condiciones se fijan al compilar, como en todo Spring
  AOT: `resilience4cata.spring.metrics.enabled`, `management.health.resilience4cata.enabled`, la exposición del
  endpoint, y `resilience4cata.spring.exclude` para las clases anotadas.

Spring Boot 4 necesita GraalVM 25 o posterior para imágenes nativas. El CI del proyecto construye una imagen
nativa de una aplicación pequeña (una clase anotada, una interfaz envuelta con fallback, configuración YAML, el
health, las métricas y el endpoint resilience4cata de Actuator sobre Tomcat, y métodos `Mono` y `Flux` de los dos
estilos servidos por Spring MVC) con los plugins de Gradle de Spring Boot y de GraalVM, y corre sus tests dentro de
la imagen.

> [!MEASURED]
> En la imagen nativa de esa aplicación, resilience4cata añade 1,9 MB de imagen, 11 ms de arranque (78 ms frente a
> 67 ms hasta la primera respuesta) y 9–11 MB de RSS ([Huella en una imagen nativa](../benchmarks.md#native-footprint)).
