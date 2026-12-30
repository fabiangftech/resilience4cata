# resilience4cata 1.4.0, em 1º de janeiro: o que vem por aí

O resilience4cata 1.4.0 sai em 1º de janeiro de 2027. É a maior versão desde a 1.0: sete funcionalidades, a maioria das que quem migra do Resilience4j sente falta primeiro. Todas já estão mergeadas e testadas na `main`. Este post mostra o que fazem, quanto custam e o que continua igual.

*10 de dezembro de 2026 · por [fabiangftech](https://github.com/fabiangftech), autor do resilience4cata*

## Nada muda se você não pedir :id=nothing-changes-unless-you-ask

Todas as funcionalidades novas vêm desligadas, com uma exceção acrescentada em 11 de dezembro: o Micronaut, e o Quarkus com OpenTelemetry, agora levam por conta própria o contexto de quem chama para os retries, hedges e esperas assíncronos ([como desligar](../guides/async.md#context-frameworks)). A API, o código gerado e a configuração da 1.3.0 continuam como estão, e o código gerado por qualquer processador 1.x continua rodando na 1.4.0. Atualizar é trocar um número de versão. Uma coisa muda no build: o processador agora depende de `resilience4cata-core`, para a aritmética dos orçamentos de tempo. Gradle e Maven o levam sozinhos para o path do processador, e o class path da aplicação não muda.

## Contexto que acompanha as chamadas assíncronas :id=context-that-follows-asynchronous-calls

Um retry assíncrono inicia a próxima tentativa em uma thread virtual nova, e o mesmo fazem um hedge, o início adiado de um rate limiter, uma chamada na fila de um bulkhead e um timeout assíncrono que dispara. Até agora, o MDC, o span de tracing e qualquer outro thread-local ficavam para trás, na thread de quem chamou. Na 1.4.0, um `ContextPropagator` no registry os captura quando a chamada começa e os restaura em volta desse trabalho:

<!-- not-compiled: excerpt; the compiled version is in guides/async.md -->
```java
ResilienceRegistry registry = ResilienceRegistry.builder()
        .contextPropagator(new MdcPropagator())
        .build();
TrackingClient tracking = Resilient.of(TrackingClient.class, http, registry);

MDC.put("requestId", "r-42");
CompletableFuture<String> status = tracking.track("p-1");
// every attempt, the retries on new virtual threads included, logs with requestId=r-42
```

O `resilience4cata-micrometer` adiciona o `MicrometerContextPropagator`, um único propagador para tudo o que a biblioteca de propagação de contexto do Micrometer conhece: observações, tracing e o MDC. Spring Boot, Micronaut e Quarkus registram sozinhos os beans `ContextPropagator`. Veja [métodos assíncronos](../guides/async.md#context).

## Contagem e latência de chamadas :id=call-counts-and-latency

`recordCalls` conta as chamadas de um circuit breaker, de um retry e de um timeout por resultado. `recordLatency` também soma quanto tempo levaram. Micrometer e OpenTelemetry as exportam como `r4c.circuitbreaker.calls`, `r4c.retry.calls` e `r4c.timeout.calls`, com o resultado como tag:

<!-- not-compiled: configuration -->
```properties
instances.payments.circuitBreaker.recordCalls=true
instances.payments.retry.recordLatency=true
```

Vêm desligados porque custam algo. `recordCalls` não lê o relógio, enquanto `recordLatency` o lê duas vezes por chamada. Os [benchmarks](../benchmarks.md#call-metrics) mostram o preço de cada um. Veja [Micrometer](../guides/micrometer.md#call-metrics).

## Um circuit breaker que se move sozinho e espera mais a cada vez :id=a-circuit-breaker-that-moves-on-its-own-and-waits-longer-each-time

**`autoHalfOpen`.** Até agora, um breaker aberto sem tráfego continuava `OPEN` no snapshot, nos health checks e nas métricas muito depois de passado o `waitInOpen`. Com `autoHalfOpen=true` ele passa para half-open quando a espera termina, como faz o `automaticTransitionFromOpenToHalfOpenEnabled` do Resilience4j. Custa uma tarefa por abertura no temporizador da biblioteca, e nada quando está desligado.

**Uma espera crescente no estado aberto.** `waitInOpenMultiplier` e `maxWaitInOpen` aumentam a espera cada vez que o breaker abre de novo a partir de half-open. Assim, uma dependência que continua falhando é sondada cada vez menos:

<!-- not-compiled: excerpt; the compiled version is in policies/circuit-breaker.md -->
```java
@CircuitBreaker(waitInOpen = "10s", waitInOpenMultiplier = 2, maxWaitInOpen = "5m")
Receipt charge(Order order);   // 10 s, 20 s, 40 s… up to 5 min; 10 s again once it closes
```

Veja [circuit breaker](../policies/circuit-breaker.md#auto-half-open).

## Orçamentos de tempo, verificados pelo compilador :id=time-budgets-checked-by-the-compiler

Um retry de três tentativas com timeout de 800 ms e backoff crescente pode levar muito mais do que quem chama o método espera. `@TimeBudget` diz quanto tempo uma chamada pode levar, com as políticas incluídas. O processador soma o máximo que a chamada pode levar e faz o build falhar se o resultado passar do orçamento:

<!-- snippet: policies-time-budget -->
```java
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.TimeBudget;
import dev.resilience4cata.annotation.Timeout;

public interface QuoteApi {

    @TimeBudget("3s")                             // 3 × 800ms + waits 200ms + 400ms = 3s: fits
    @Retry(maxAttempts = 3, delay = "200ms")
    @Timeout("800ms")
    String quote(String symbol);
}
```

Com `@Timeout("1s")` o mesmo método deixa de compilar, e o erro mostra a soma termo a termo:

<!-- not-compiled: compiler output -->
```text
error: [R4C-BUD-001] quote has @TimeBudget("3s"), but with the annotations' values (and the built-in defaults for those left unset) a call can take 3.6s:
    the method: no bound of its own
    Timeout: at most 1s = 1s
    Retry: 3 attempts × 1s + waits 200ms + 400ms = 3.6s
```

A configuração pode mudar esses valores na inicialização, então o construtor gerado verifica de novo com os valores configurados. A chamada em si não paga nada. Veja [orçamento de tempo](../policies/README.md#time-budget).

## Um manifest dos métodos protegidos :id=a-manifest-of-the-protected-methods

Com `-Ar4c.manifest=true`, o processador escreve um arquivo JSON por tipo protegido. Ele lista os métodos, suas políticas da mais externa para a mais interna, os atributos que as anotações definem, e o pior caso e o orçamento de cada método. Faça commit dele no repositório, e uma mudança de política aparece no diff do pull request, onde quem revisa a vê. Veja [configuração](../guides/configuration.md#manifest).

## Os últimos eventos de cada instância :id=the-last-events-of-each-instance

`EventHistory` guarda os últimos eventos de cada instância e os escreve como JSON:

<!-- not-compiled: excerpt; the compiled version is in guides/observability.md -->
```java
EventHistory history = EventHistory.create(50); // the last 50 events of each instance id
ResilienceRegistry registry = ResilienceRegistry.builder()
        .listen(ResilienceEvent.class, history)
        .build();
```

No Spring Boot e no Micronaut, `events.buffer-size` maior que 0 adiciona o endpoint somente leitura `resilience4cataevents`. No Quarkus, adiciona uma página *Events* à Dev UI. Vem desligado: com ele ligado, cada rejeição, retry, timeout e fallback aloca seu evento. Veja [observabilidade](../guides/observability.md#history).

## Mais rápido, e uma regressão corrigida :id=faster-and-one-regression-fixed

- **Um retry assíncrono cuja primeira tentativa já terminou bem** retorna na hora, sem acompanhar a chamada.
- **O rate limiter sob contenção** estava mais lento desde a 1.1.0. Essa versão corrigiu uma corrida levando a leitura do relógio para o ponto onde quatro threads disputam a permissão. A 1.4.0 volta a ler o relógio primeiro, e mantém a correção da 1.1.0 lendo-o mais uma vez antes de uma espera ou de uma rejeição.

| | Threads | 1.3.0 | 1.4.0 |
|---|---:|---:|---:|
| Retry assíncrono, primeira tentativa já concluída | 1 | 24.9 ns, 48 B | **8.8 ns**, 24 B |
| Retry + breaker + timeout + bulkhead em `Mono` | 1 | 197.6 ns, 357 B | **172.3 ns**, 280 B |

Com quatro threads, uma permissão livre do rate limiter custava 513 ns antes da correção e custa 184 ns depois, contra 268 ns no Resilience4j. Em troca, uma rejeição custa mais, 34 → 68 ns, por causa da segunda leitura do relógio. Contra o Resilience4j 2.4.0, a 1.4.0 foi mais rápida em 147 de 152 pares comparáveis. Os cinco que perdeu eram esse rate limiter com quatro threads, antes da correção.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 21, 1.3.0 e 1.4.0 nas mesmas máquinas, ns e bytes por chamada. De [1.4.0 contra 1.3.0 e Resilience4j 2.4.0](../benchmarks.md#release-1-4) e [o rate limiter sob contenção](../benchmarks.md#rate-limiter-clock-first).

## Depois da 1.4.0 :id=after-140

*Atualização, 21 de dezembro:* os [deadlines entre chamadas](../guides/deadlines.md), previstos de início para a 1.5.0, também estão na 1.4.0, com um limite para a chamada inteira, `@Timeout(total = "3s")`, a contagem de tentativas por retry e uma ordem de políticas para `Pipeline`. Com um deadline, uma chamada protegida feita dentro de outra recebe só o tempo que resta: um retry não inicia uma tentativa que não pode terminar a tempo, e um timeout fica com o menor entre seu valor e o tempo restante. Veja o [changelog](../changelog.md#unreleased).

## Até 1º de janeiro :id=until-1-january

Tudo o que está acima está na `main`, documentado e testado no Java 21 e 25, em imagens nativas do GraalVM, e no Spring Boot, no Micronaut e no Quarkus. Se uma dessas funcionalidades é o que você esperava, ou algo nela não se encaixa na sua aplicação, abra uma [issue](https://github.com/fabiangftech/resilience4cata/issues) ou uma [discussão](https://github.com/fabiangftech/resilience4cata/discussions) no GitHub. Ainda há tempo de corrigir antes da release. A lista completa está no [changelog](../changelog.md#unreleased).
