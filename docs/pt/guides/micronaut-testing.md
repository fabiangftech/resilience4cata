# Micronaut: testes e imagens nativas

Como testar os beans protegidos no Micronaut e como construir uma imagem nativa.

## Testes :id=testing

Dê ao contexto de teste um bean `ManualClock`: as pausas do retry, as esperas do bulkhead e do rate limiter e os timeouts o seguem,
então um teste nunca dorme ([guia de testes](testing.md)).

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

A classe de teste é anotada com `@MicronautTest` (de `micronaut-test-junit5`).

## Native images :id=native

Nada a adicionar para o resilience4cata:

- o processador de anotações escreve metadados de alcançabilidade do GraalVM para cada classe gerada
  (`META-INF/native-image/dev.resilience4cata.generated/…`), o que cobre `Resilient.of` para os beans
  `@ResilientBean`;
- com `-Ar4c.inject=micronaut`, as próprias definições de bean do Micronaut criam as subclasses geradas, sem
  reflexão;
- o endpoint serve `ResilienceSnapshot.toMap()`, que o core constrói sem reflexão.

O CI do projeto constrói uma native image GraalVM 25 de uma pequena aplicação (uma classe anotada, uma interface `@ResilientBean`
com fallback, configuração YAML, health, métricas do Micrometer e o endpoint sobre Netty, e métodos `Mono` e
`Flux` dos dois estilos) com o plugin Gradle do GraalVM e o processador de anotações `micronaut-graal` do Micronaut,
e roda seus testes dentro da imagem. Construa a sua com o plugin Gradle ou Maven do Micronaut, que também coloca
`application.yml` na imagem. As classes de exceção nomeadas na configuração externa (`retry-on: com.acme.Busy`) são
carregadas pelo nome: nomeie-as nas anotações, ou registre-as para reflexão. A
verificação de retry dentro de transação (`R4C-MN-005`) lê arquivos de classe, então uma native image a pula: ela roda no build e
nos testes na JVM. Server-sent events em uma native image precisam de uma entrada de reflexão que falta nos metadados do Netty, sem relação
com o resilience4cata: a primeira resposta chunked falhou com `Can't find '[touch]' in io.netty.util.ReferenceCountUtil`
até a aplicação registrar os métodos declarados dessa classe (`"allDeclaredMethods": true` no seu
`reachability-metadata.json`).

> [!MEASURED]
> Na native image dessa aplicação, o resilience4cata adiciona 1.9 MB de imagem, 5 ms de inicialização (32 ms contra 27 ms até
> a primeira requisição respondida) e 3–5 MB de RSS ([Footprint da native image](../benchmarks.md#native-footprint)).
