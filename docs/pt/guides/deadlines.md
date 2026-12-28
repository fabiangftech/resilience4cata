# Prazos

Um método protegido que chama outro lhe dá todo o seu próprio orçamento: um retry começa uma tentativa quando quem chamou não tem mais tempo para ela, e um timeout espera o seu valor inteiro quando quem chamou já desistiu. Um `Deadline` é um momento que toda chamada protegida feita dentro dele respeita, então uma chamada aninhada recebe só o tempo que resta.

*A partir da 1.4.0.*

## Uma chamada dentro de um prazo :id=a-call-inside-a-deadline

O cliente deste exemplo tem um timeout por tentativa e três tentativas:

<!-- snippet: deadline-client -->
```java
public interface PricingClient {

    @Retry(maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout("200ms")                     // per attempt
    String quotePrice(String sku);
}
```

Chamado dentro de um prazo de 500 ms:

<!-- snippet: deadline-run -->
```java
String price = Deadline.after(Duration.ofMillis(500)).call(() -> pricing.quotePrice("sku-1"));
```

Se o serviço de preços nunca responder:

```text
  0 ms  tentativa 1, timeout = min(200, 500) = 200   -> falha aos 200
200 ms  espera 150
350 ms  tentativa 2, timeout = min(200, 150) = 150   -> o prazo a corta aos 500
500 ms  restam 0 ms: a tentativa 3 não começa
        o retry desiste (Reason.DEADLINE) e lança a CallTimeoutException da tentativa 2
```

Quem chama espera no máximo 500 ms; sem o prazo, 200 + 150 + 200 + 150 + 200 = 900 ms. Se o serviço falhar rápido, digamos em 10 ms, as três tentativas começam aos 0, 160 e 320 ms: o prazo lhes deixa tempo e não corta nada.

`run(Runnable)` faz o mesmo para trabalho que não retorna nada. `call` deixa passar uma exceção checada sem mudanças. Com um trabalho que lança duas, como o `chain.doFilter(request, response)` de um filtro de servlet com a sua `IOException` e a sua `ServletException`, `call` declara o supertipo comum delas, `Exception` ([Spring Boot](spring-policies.md#feature-deadlines) mostra o filtro).

## Chamadas aninhadas recebem o que resta :id=nested-calls-get-what-is-left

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

Com um prazo de 1 s em volta das duas chamadas, e `reserve` levando 600 ms:

```text
   0 ms  reserve(...) leva 600 ms
 600 ms  charge: tentativa 1, timeout = min(500, 400) = 400   -> falha aos 1000
1000 ms  restam 0 ms: charge não tenta de novo e desiste
```

Sem o prazo, `charge` sozinha poderia levar 500 + 100 + 500 + 100 + 500 = 1700 ms, muito depois de quem chamou ter ido embora.

## O que cada política faz :id=what-each-policy-does

| Política | Dentro de um prazo |
|---|---|
| Timeout | Espera o menor entre o seu valor e o tempo que resta. Uma chamada que começa sem tempo falha na hora com `DeadlineExceededException`, sem chamar o método. Quando o prazo cortou o tempo, `CallTimeoutException.cutByDeadline()` é `true` e `timeout()` é o que restava |
| Retry | Não começa outra tentativa se, passada a espera, não sobraria tempo: desiste com a última falha, e `RetryEvent.GaveUp` traz `Reason.DEADLINE` |
| Hedge | Não começa outra tentativa depois que o prazo passou: `HedgeEvent.Skipped` traz `SkipReason.DEADLINE` |
| Rate limiter, bulkhead | Esperam no máximo o tempo que resta, e então rejeitam a chamada como fariam depois de `maxWait` |
| Circuit breaker, limite adaptativo | Nada próprio. Um breaker nunca registra uma `DeadlineExceededException`: o tempo de quem chamou acabou, a dependência não falhou |
| Fallback | Roda com o prazo de quem chamou (veja [letras miúdas](#small-print)) |

Um prazo não para nada sozinho: um método sem timeout segue além dele, e só o retry, o hedge e as esperas o veem. Coloque um `@Timeout` nas chamadas cujo tempo ele deve cortar.

`DeadlineExceededException` é uma `CallRejectedException`, como as rejeições de um breaker aberto ou de um bulkhead cheio, então o código que trata todas as rejeições do mesmo jeito também a trata.

## Um prazo no método :id=on-the-method

`@Timeout(total = "500ms")` abre um prazo de 500 ms em volta de cada chamada ao método, dentro do seu fallback e fora do seu retry, então um método limita a sua chamada inteira sem que quem chama faça nada: veja [a chamada inteira](../policies/timeout.md#total). Dentro do prazo de quem chama, vale o que vence primeiro. Uma chamada que chega depois que o prazo de quem chama passou é rejeitada antes de qualquer tentativa, e o fallback do método roda com essa `DeadlineExceededException`.

## Um prazo vindo de um cabeçalho da requisição :id=header

O prazo costuma vir de quem chama: um cabeçalho como `X-Request-Timeout` ou o `grpc-timeout` do gRPC. Abra-o onde a requisição chega, e toda chamada protegida que a atende o respeita. Com o servidor HTTP do JDK:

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

Uma requisição que chega sem tempo (`X-Request-Timeout: 0`) recebe o seu 504 sem chegar ao serviço de preços. Num framework, o mesmo `Deadline.after(...).call(...)` vai onde envolve a thread que roda o endpoint: um filtro de servlet no [Spring Boot](spring-policies.md#feature-deadlines), um around advice no controller no [Micronaut](micronaut-policies.md#feature-deadlines), um interceptor CDI no recurso no [Quarkus](quarkus-policies.md#feature-deadlines).

## Métodos assíncronos :id=asynchronous-methods

O prazo vai com a chamada para o trabalho que a biblioteca começa em outras threads: retries assíncronos, hedges, inícios adiados do rate limiter e chamadas na fila do bulkhead o veem, com ou sem um [propagador de contexto](async.md#context). Abra o prazo em volta da chamada que retorna o future; o future pode completar muito depois de `call` ter retornado, e as suas tentativas seguintes ainda têm o prazo.

O trabalho que o método entrega a um executor próprio não o recebe. Passe em vez disso o tempo que resta, como timeout do cliente que faz a requisição:

<!-- snippet: deadline-remaining -->
```java
Deadline deadline = Deadline.current();
Duration timeout = deadline != null ? deadline.remaining() : Duration.ofSeconds(2);
```

Os métodos `Mono` e `Flux` ainda não veem prazos: o contexto do Reactor é o lugar deles, planejado à parte.

## Testando com um `ManualClock` :id=testing-with-a-manualclock

Um prazo lê o seu próprio relógio, `System.nanoTime()` por padrão. Num teste, passe o relógio do registro, para que o prazo e as políticas avancem juntos:

<!-- not-compiled: the same call as above, with the clock of the testing guide -->
```java
Deadline.after(Duration.ofMillis(500), clock).call(() -> pricing.quotePrice("sku-1"));
```

O [guia de testes](testing.md) mostra como montar o registro sobre um `ManualClock`.

## Letras miúdas :id=small-print

- **Prazos se aninham.** Dentro de outro prazo vale o que vence primeiro: `Deadline.after(5s)` dentro de um prazo com 200 ms restantes fica com 200 ms.
- **O fallback roda com o prazo de quem chamou.** Uma chamada protegida feita no fallback depois que o prazo passou falha na hora com `DeadlineExceededException`. Um fallback que precise chegar a outro serviço de qualquer jeito não deve depender de uma chamada protegida.
- **Um timeout cortado por um prazo continua sendo um timeout** para as políticas em volta dele: um breaker o registra como qualquer `CallTimeoutException` do seu `recordOn`, e um limite adaptativo o conta como queda. Quem chama com prazos muito curtos pode, portanto, abrir um breaker; deixe `CallTimeoutException` fora de `recordOn` se os prazos dos seus clientes variam muito.
- **Atraso.** Um timeout cortado por um prazo dispara tão tarde quanto o do próprio timeout: no máximo cerca de dois ticks do watchdog numa chamada síncrona, cada um um dezesseis avos do timeout mais curto.
- **`Pipeline`** respeita os prazos como o código gerado: usa as mesmas políticas.
- **Ainda não:** os métodos `Mono` e `Flux`.

## Quanto custa :id=cost

> [!MEASURED]
> No AWS Graviton3 (`c7g.xlarge`, JDK 21), com um retry em volta de um timeout: uma aplicação que nunca cria um prazo quase não paga nada (um fallback assíncrono em volta de um timeout 0.8 ns, um timeout assíncrono 0.2 ns). Depois que se usam prazos, uma chamada síncrona sem prazo custa o mesmo de antes (23.3 ns contra 22.8 ns); uma assíncrona custa uns 7 ns e 16 B a mais (31.9 ns, 64 B), por um motivo explicado nas notas do benchmark. Dentro de um prazo as políticas leem o relógio: 68 ns síncrona, 67 ns assíncrona, e o próprio `Deadline.call` 7.7 ns. [Benchmarks: prazos](../benchmarks.md#deadlines)
