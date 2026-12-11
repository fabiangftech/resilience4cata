# Quarkus: testes e imagens nativas

Como testar os beans protegidos no Quarkus e como construir uma imagem nativa.

## Testes :id=testing

Produza um bean `ManualClock` nos seus fontes de teste: pausas de retry, esperas do bulkhead e do rate limiter e timeouts o
seguem, então um teste nunca dorme ([guia de testes](testing.md)).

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

Um bean de escopo normal é injetado como client proxy: leia e altere seu estado através de métodos, nunca através dos seus
campos.

## Native images :id=native

O processor escreve metadados de alcançabilidade do GraalVM para cada classe gerada, e o `core` inicializa suas
threads de background em tempo de execução, então um build nativo (`-Dquarkus.native.enabled=true`) não precisa de configuração extra:
classes anotadas são instanciadas pelo código gerado do ArC, e os wrappers de interface por `Resilient.of`, que os encontra
através desses metadados. A configuração é lida em tempo de execução. A CI do projeto constrói a aplicação deste guia como
native image (Mandrel, a distribuição do GraalVM do Quarkus, para JDK 25) e a testa via HTTP: uma classe anotada, wrappers de interface e de REST client,
o readiness check, as métricas, e métodos `Mono` e `Flux` servidos através de `Uni` e `Multi`
([beans reativos](quarkus-beans.md#reactive)).
