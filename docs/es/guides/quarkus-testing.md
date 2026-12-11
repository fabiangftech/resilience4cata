# Quarkus: tests e imágenes nativas

Cómo probar los beans protegidos en Quarkus y cómo construir una imagen nativa.

## Pruebas :id=testing

Produce un bean `ManualClock` en tus fuentes de prueba: las pausas de los reintentos, las esperas del bulkhead y del
rate limiter y los timeouts lo siguen, así que una prueba nunca duerme ([guía de pruebas](testing.md)).

<!-- snippet: quarkus-test-clock -->
```java
@Singleton
public class TestClock {

    @Produces
    @Singleton
    ManualClock clock() {
        return new ManualClock(); // retry pauses, waits and timeouts follow it instead of the system clock
    }
}
```

<!-- snippet: quarkus-test -->
```java
@Inject
OrderService orders;

@Inject
ManualClock clock;

@Inject
OrderRepository repository; // fails the first loads it is told to

@Test
void retriesWithoutSleeping() {
    repository.failNext(2);
    long before = clock.elapsed().toNanos();

    assertThat(orders.find("42")).isEqualTo(new Order("42"));
    assertThat(clock.elapsed().toNanos()).isGreaterThan(before); // the two pauses, on the manual clock
}
```

Un bean de ámbito normal se inyecta como proxy de cliente: lee y cambia su estado con métodos, nunca a través de
sus campos.

## Imágenes nativas :id=native

El procesador escribe metadatos de alcanzabilidad de GraalVM para cada clase generada, y `core` inicializa sus hilos
en segundo plano en ejecución, así que una construcción nativa (`-Dquarkus.native.enabled=true`) no necesita
configuración adicional: el código generado por ArC instancia las clases anotadas, y `Resilient.of` los envoltorios
de interfaces, que encuentra gracias a esos metadatos. La configuración se lee en ejecución. La CI del proyecto
construye la aplicación de esta guía como imagen nativa (Mandrel, la distribución de GraalVM de Quarkus, para JDK 25) y la prueba por HTTP: una clase
anotada, envoltorios de interfaces y de clientes REST, la comprobación de disponibilidad, las métricas, y métodos
`Mono` y `Flux` servidos con `Uni` y `Multi` ([beans reactivos](quarkus-beans.md#reactive)).
