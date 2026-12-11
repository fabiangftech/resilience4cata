# Spring Boot: testes e imagens nativas

Como testar os beans protegidos no Spring Boot e como construir uma imagem nativa.

## Testes :id=testing

Declare um bean `ManualClock`: pausas de retry, esperas do bulkhead e do rate limiter e timeouts o seguem, então um teste
nunca dorme ([guia de testes](testing.md)).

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

Dublês de teste de beans protegidos:

- `@MockitoBean` substitui o bean pelo mock puro, sem as policies, para uma interface ou classe anotada.
- `@MockitoSpyBean` em uma interface anotada também injeta o spy puro, então `verify(spy)` funciona; em uma classe
  anotada o spy mantém as policies.
- Um contexto de teste compartilhado por várias classes de teste compartilha um registry, então um breaker aberto continua aberto entre elas:
  reinicie-o com `registry.circuitBreaker(id).reset()`, ou use `@DirtiesContext`.

## AOT e native images :id=aot

O Spring AOT (a etapa de processamento de um build de native image, ou de uma aplicação JVM otimizada por AOT) funciona:

- a troca de classes anotadas acontece enquanto as bean definitions são processadas, então o código gerado chama
  `new OrderService$Resilient(...)` diretamente, e o post-processor que as trocou fica de fora do
  contexto otimizado;
- beans de interface continuam sendo envolvidos em tempo de execução com `Resilient.of`, que encontra `StockClient$Resilient` pelo
  nome. O annotation processor escreve metadados de alcançabilidade do GraalVM para cada classe gerada
  (`META-INF/native-image/dev.resilience4cata.generated/…`), então nenhum runtime hint do Spring é necessário;
- as propriedades são lidas em tempo de execução, mas as condições são fixadas em tempo de build, como em todo o Spring AOT:
  `resilience4cata.spring.metrics.enabled`, `management.health.resilience4cata.enabled`, a exposição do
  endpoint, e `resilience4cata.spring.exclude` para classes anotadas.

O Spring Boot 4 precisa do GraalVM 25 ou mais recente para native images. A CI do projeto constrói uma native image de uma pequena
aplicação (uma classe anotada, uma interface envolvida com um fallback, configuração YAML, o health do Actuator, métricas
e o endpoint do resilience4cata sobre Tomcat, e métodos `Mono` e `Flux` dos dois estilos servidos pelo Spring MVC) com
os plugins Gradle do Spring Boot e do GraalVM, e roda seus testes dentro da imagem.

> [!MEASURED]
> Na native image dessa aplicação, o resilience4cata adiciona 1.9 MB de imagem, 11 ms de inicialização (78 ms contra 67 ms
> até a primeira requisição respondida) e 9–11 MB de RSS ([Footprint da native image](../benchmarks.md#native-footprint)).
