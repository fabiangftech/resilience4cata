# Timeout

`@Timeout` limita quanto tempo uma chamada pode levar: uma chamada síncrona é interrompida, uma assíncrona faz o seu future falhar.

<div class="r4c-facts">

| Anotação | Posição | Tipos de retorno | Padrões |
|---|---|---|---|
| `@Timeout` | camada 6 de 7, dentro do AdaptiveLimit | sync, `CompletionStage`, `Mono`, `Flux` | 1 s por tentativa |

</div>

**Use quando** uma dependência pode travar, e um chamador esperando para sempre (segurando uma thread, uma conexão, um slot de bulkhead) é pior do que um erro.

**Não use quando** o código que você chama não pode ser interrompido e você precisa que ele pare: um timeout síncrono *pede* para a chamada parar interrompendo a thread dela, não consegue matá-la (veja [abaixo](#sync-the-call-is-interrupted)). Prefira os timeouts do próprio cliente (timeouts de conexão e de leitura do seu cliente HTTP ou driver JDBC) onde existirem, e mantenha `@Timeout` como limite superior.

## Exemplo mínimo :id=minimal-example

<!-- compare:start -->
<!-- snippet: timeout-minimal -->
```java
import dev.resilience4cata.annotation.Timeout;

public interface ReportApi {

    @Timeout("2s")
    String build(String reportId);
}
```
<!-- not-compiled: código gerado, resumido -->
```java
public final class ReportApi$Resilient implements ReportApi {
    // …
    public ReportApi$Resilient(ReportApi delegate, dev.resilience4cata.ResilienceRegistry registry) {
        // …
        this.timeout0 = dev.resilience4cata.generated.Policies.timeout(registry, "dev.resilience4cata.examples.docs.timeout.ReportApi#build(java.lang.String)", "", "", r4c$b -> {
            r4c$b.timeout(java.time.Duration.ofNanos(2000000000L));
        }, false);
    }

    @Override
    public java.lang.String build(java.lang.String p0) {
        final dev.resilience4cata.generated.TimeoutPolicy r4c$timeout = this.timeout0;
        final dev.resilience4cata.generated.TimeoutPolicy.Scope r4c$scope = r4c$timeout.enter();
        final java.lang.String r4c$result;
        try {
            r4c$result = this.delegate.build(p0);
        } catch (java.lang.Throwable r4c$e) {
            r4c$timeout.failed(r4c$scope, r4c$e);
            throw r4c$e;
        }
        r4c$timeout.succeeded(r4c$scope);
        return r4c$result;
    }
}
```
<!-- compare:end -->

Resumido: o arquivo real usa nomes totalmente qualificados.

## Do simples ao completo :id=simple-to-complete

Três passos, cada um sobre o anterior: os valores padrão, valores ajustados a um caso real, e a política junto das que costumam acompanhá-la.

### 1. Os valores padrão :id=step-defaults

Um health check de uma dependência deveria responder rápido ou não responder.

<!-- snippet: timeout-step-1 -->
```java
@Timeout
boolean ping();
```

Sem valor, o timeout é de um segundo. Um `ping` que demora mais é interrompido e falha com `CallTimeoutException`, cujo `timeout()` é um segundo.

### 2. Ajustado a um caso real :id=step-tuned

Uma exportação leva dezenas de segundos, e quanto é aceitável muda entre ambientes. Tire o número do código com uma configuração nomeada:

<!-- snippet: timeout-step-2 -->
```java
@Timeout(config = "exports")   // the duration lives in the named config "exports"
String export(String exportId);
```

- **A duração vem de `exports`**, definida no registry (`.timeout("exports", t -> t.timeout(Duration.ofSeconds(30)))`) ou na configuração externa (`configs.exports.timeout.value=30s`). Com 30 segundos, uma exportação que leva 20 responde, e uma que leva 40 falha com `CallTimeoutException`.
- **Todo método com `config = "exports"`** parte dos mesmos valores. Um timeout não tem `name`, então cada método continua com sua própria política ([Atributos](#attributes)).

### 3. Com outras políticas :id=step-combined

Um relatório que uma vez levou mais de dois segundos vai levar o mesmo na próxima tentativa, enquanto uma conexão derrubada merece outra tentativa. Repita os erros de I/O, não o timeout, e responda ao timeout com uma promessa:

<!-- snippet: timeout-step-3 -->
```java
@Fallback(method = "renderLater")
@Retry(maxAttempts = 3, delay = "200ms", abortOn = CallTimeoutException.class)
@Timeout("2s")
String render(String reportId) throws IOException;

default String renderLater(String reportId, CallTimeoutException slow) {
    return "report " + reportId + " will be emailed when ready";
}
```

- **O timeout fica dentro do retry**, então cada tentativa tem seus próprios dois segundos.
- **`abortOn = CallTimeoutException.class`** encerra as repetições no primeiro timeout, e o fallback responde. Um `IOException` é repetido, até três tentativas.
- **O fallback recebe só `CallTimeoutException`.** Um `IOException` que continua lá depois de três tentativas chega a quem chama.

Mais stacks em [Combinar políticas](../guides/combining.md#timeout).

## Como se comporta :id=how-it-behaves

### Sync: a chamada é interrompida :id=sync-the-call-is-interrupted

A chamada roda na thread de quem chama, como se não houvesse timeout; não há thread extra nem executor. Uma única thread daemon compartilhada, o watchdog, verifica as chamadas em andamento e **interrompe** a thread de quem chama quando a chamada passa do timeout.

```mermaid
sequenceDiagram
    participant C as Thread de quem chama
    participant M as Seu método
    participant W as Watchdog
    C->>M: chamada (hora de início anotada)
    W-->>W: a cada tick: alguma chamada passou do timeout?
    W->>C: interrupt()
    alt o método reage à interrupção
        M-->>C: lança (InterruptedException, InterruptedIOException…)
    else o método a ignora
        M-->>C: retorna mais tarde, normalmente
    end
    C-->>C: limpa a flag de interrupção
    Note over C: lança CallTimeoutException<br/>(causa: o que o método lançou, ou nenhuma)
```

- O que acontece em seguida depende do seu código. Chamadas bloqueantes que respondem a interrupções (`Thread.sleep`, `Object.wait`, `BlockingQueue.take`, `java.net.http.HttpClient.send`, a maior parte do I/O em virtual threads, canais NIO interrompíveis) param e lançam; o timeout então lança `CallTimeoutException` com essa exceção como causa.
- **Código que ignora interrupções roda até o fim primeiro**: um loop ocupado, I/O bloqueante clássico de `java.net.Socket` em uma platform thread, uma biblioteca que engole `InterruptedException`. A chamada continua até retornar; só então quem chama recebe `CallTimeoutException` (sem causa), e o resultado é descartado.
- A interrupção do watchdog é limpa antes de `CallTimeoutException` ser lançada, então ela nunca vaza para trabalho posterior nessa thread. Uma interrupção que a thread já tinha antes de o timeout passar é de quem chama, então é mantida.
- **Interromper I/O pode custar uma conexão.** Uma thread bloqueada em um canal interrompível (`InterruptibleChannel`, ou I/O de socket em uma virtual thread) tem esse canal fechado pela interrupção, então uma conexão de pool que ela usava é perdida e o pool precisa abrir uma nova. Defina os timeouts do próprio cliente mais curtos que `@Timeout` quando isso importar.
- **Precisão.** Uma chamada nunca é interrompida antes da hora, e no máximo cerca de dois ticks do watchdog depois. Um tick é um dezesseis avos do menor timeout em uso, entre 1 ms e 50 ms: com `@Timeout("2s")` sozinho, no máximo cerca de 100 ms de atraso. Quando não restam mais os timeouts que precisavam de um tick curto (o registry deles foi descartado, a aplicação recarregada), ele volta a crescer em cerca de um segundo. Numa máquina cujas esperas duram mais que um tick (cerca de 2 ms nos runners Windows do GitHub e 4 ms nas suas máquinas virtuais macOS, para 0,75 ms pedidos), um tick conta como essa espera, então um timeout atrasa algumas dessas esperas. Isso exige que o processo tenha CPU: sob um limite de CPU de container (uma cota de cgroup, que é o que um `limits.cpu` do Kubernetes define), uma JVM estrangulada congela o watchdog e quem chama juntos, e a interrupção vem quando o processo volta a rodar.
- Uma chamada que termina a tempo não é tocada. Chamadas cronometradas não leem relógio: o watchdog mantém um relógio grosseiro para elas.

> [!MEASURED]
> AWS Graviton3, JDK 25, serviços com 1500 chamadas por segundo e um `@Timeout` de 200 ms: sem limite, a interrupção mais tardia veio em 221.6–225.1 ms. Limitado a meio núcleo, as interrupções vieram com até 4.8 s de atraso, todas no primeiro minuto, enquanto o JIT compilava e o serviço era estrangulado na maioria dos períodos; nenhuma depois de 250 ms a partir daí. Nenhuma veio antes da hora. [Benchmarks: serviços sob um limite de CPU](../benchmarks.md#cpu-limit)

### Async: o future falha :id=async-the-future-fails

Para um método que retorna `CompletionStage<T>` ou `CompletableFuture<T>`, nada é interrompido. Se o stage não completou quando o timeout passa, o future que você recebeu falha com `CallTimeoutException`, e o stage do método é cancelado se for um `Future` (um `CompletableFuture` é). O prazo é mantido por um timer compartilhado e lock-free, nunca adiantado e no máximo cerca de dois ticks atrasado (o tick dele também volta a crescer quando não restam mais os timeouts curtos); o timeout é completado em uma nova virtual thread, nunca na do timer. Um stage que já está completo quando o método retorna não precisa de timer nenhum.

<!-- snippet: timeout-async -->
```java
@Timeout("2s")
CompletableFuture<String> build(String reportId);
```

O timeout cobre o stage, não a chamada ao método que o retorna: um método que bloqueia por 5 s *antes* de retornar o stage não leva timeout. O cancelamento passa pelas políticas dentro do timeout, então um bulkhead dentro libera o slot na hora. Cancelar o future que você recebeu cancela o prazo e o stage, sem `CallTimeoutException` e sem evento ([cancelamento](../guides/async.md#cancellation)). Veja [Métodos async](../guides/async.md).

### A exceção :id=the-exception

`dev.resilience4cata.CallTimeoutException` é uma `RuntimeException` com `id()` e `timeout()` (a `Duration` que foi excedida). Não tem stack trace; a mensagem dá o nome da instância e o timeout.

## A chamada inteira: `total` :id=total

*A partir da 1.4.0.*

`value` limita uma tentativa. `total` limita a chamada inteira, com todas as tentativas e as esperas entre elas:

<!-- snippet: timeout-total -->
```java
import dev.resilience4cata.annotation.Backoff;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;

public interface TotalQuoteClient {

    @Fallback(method = "lastKnownPrice")
    @Retry(maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout(value = "200ms", total = "500ms")   // 200 ms per attempt, 500 ms for the whole call
    String quotePrice(String sku);

    default String lastKnownPrice(String sku, Throwable failure) {
        return "9.99";
    }
}
```

A chamada roda dentro de um [prazo](../guides/deadlines.md) de 500 ms, aberto dentro do fallback e fora do retry. Contra um serviço que nunca responde, a tentativa 1 estoura o timeout aos 200 ms, a tentativa 2 começa aos 350 ms e recebe os 150 ms que restam, e nenhuma tentativa 3 começa: o retry desiste com `Reason.DEADLINE` aos 500 ms e o fallback responde (`TimeoutTotalEndToEndTest`). Sem `total`, a mesma chamada leva 900 ms.

- Chamadas protegidas feitas dentro dele recebem só o que resta, e se o prazo de quem chama vence antes, vale ele.
- Uma chamada cujo prazo de quem chama já passou falha com `DeadlineExceededException` antes de qualquer tentativa, e o fallback a vê.
- O fallback roda fora do total, com o prazo de quem chama.
- Com `total` e sem `value`, cada tentativa também pode levar até `total`.
- `Pipeline`: `.timeout(t -> t.timeout(Duration.ofMillis(200)).total(Duration.ofMillis(500)))` (`PipelineTotalEquivalenceTest`).
- Não num método `Mono` ou `Flux` ([`R4C-ASY-005`](../errors.md#r4c-asy-005)).

## Atributos :id=attributes

| Atributo | Tipo | Padrão | Chave de config | Significado |
|---|---|---|---|---|
| `value` | duração | `1s` | `defaults.timeout.value` | Tempo máximo que uma tentativa pode levar. Maior que 0. Com `total` e sem `value`, `total`. |
| `total` | duração | nenhum | `defaults.timeout.total` | Tempo máximo que a chamada inteira pode levar, tentativas e esperas incluídas: abre um [prazo](../guides/deadlines.md) (veja [acima](#total)). Maior que 0. *A partir da 1.4.0.* |
| `config` | `String` | `default` | só na anotação | Configuração nomeada da qual partir. |
| `locked` | `boolean` | `false` | só na anotação | Mantém os valores definidos na anotação: as chaves `instances.<id>.*` não podem mudá-los. Veja [Travando uma instância](../guides/configuration.md#locking-an-instance). |
| `enabled` | `boolean` | `true` | `defaults.timeout.enabled` | `false` deixa toda chamada passar; não definido herda. |

`@Timeout` **não tem `name`**: um timeout não guarda estado que valha a pena compartilhar, então todo método anotado recebe a própria política, com o id `<type>#<method>(<parameter types>)`. Na configuração externa o atributo é `value` (`configs.slow.timeout.value=10s`, `instances."com.acme.ReportApi#build(java.lang.String)".timeout.value=5s`); no código o método do builder é `TimeoutConfig.Builder.timeout(Duration)`. Veja [Configuração](../guides/configuration.md).

`registry.timeout(id)` retorna um [`TimeoutHandle`](../guides/observability.md#handles) com `id()`, `config()` e `snapshot()`, depois que a interface foi envolvida ou o pipeline construído; um id desconhecido lança [`R4C-REG-009`](../errors.md#r4c-reg-009). `registry.snapshot().timeouts()` lista um `TimeoutSnapshot(id, config)` por método.

## Com outras políticas :id=with-other-policies

O timeout é a camada 6 de 7: dentro do AdaptiveLimit, em volta do Bulkhead.

- **Por tentativa.** Dentro de `@Retry`, cada tentativa recebe o timeout inteiro. Para limitar a operação inteira, tentativas e delays incluídos, defina [`total`](#total) (ou `@Retry(maxDuration = …)`, que não corta uma tentativa em andamento).
- **Em volta do retry.** `@PolicyOrder({TIMEOUT, RETRY})` leva o timeout para fora do retry: um só prazo para todas as tentativas e as esperas entre elas. Com `@Timeout("1s")` e `@Retry(maxAttempts = 10, delay = "300ms")` numa operação que sempre falha, as tentativas começam em 0, 300 e 900 ms e a chamada falha com `CallTimeoutException` em um segundo, com sete tentativas sobrando (`PolicyOrderTest`). Veja [Mudando a ordem](README.md#changing-the-order).
- `CallTimeoutException` é uma `Exception`: por padrão, um `@Retry` externo a repete e um `@CircuitBreaker` externo a registra como falha.
- O tempo gasto esperando uma permissão do rate limiter não é contado (o limiter fica fora); o tempo gasto esperando um slot do bulkhead é (o bulkhead fica dentro). Uma espera de bulkhead interrompida vira `CallTimeoutException`.
- `@Fallback` vê `CallTimeoutException` como qualquer outra falha.

## O mesmo com `Pipeline` :id=same-thing-with-pipeline

<!-- snippet: timeout-pipeline -->
```java
Pipeline<String> build = Pipeline.builder(registry, "reports", String.class)
        .timeout(t -> t.timeout(Duration.ofSeconds(2)))
        .build();

String report = build.execute(() -> backend.build("r-1"));
```

Aqui o id do timeout é o id do pipeline, `"reports"`. Veja [API Pipeline](../guides/pipeline.md).

## Eventos e snapshot :id=events-and-snapshot

| Evento | Quando | Campos |
|---|---|---|
| `TimeoutEvent.TimedOut` | Uma chamada passou do timeout | `id`, `nanoTime`, `timeout` |

Chamadas que terminam a tempo não publicam nada. Veja [Observabilidade](../guides/observability.md).

## Testando com `ManualClock` :id=testing-it-with-manualclock

<!-- snippet: timeout-testing -->
```java
ReportApi slow = id -> {
    try {
        clock.sleep(Duration.ofSeconds(5));          // a slow dependency, on the test's clock
    } catch (InterruptedException e) {
        throw new IllegalStateException("interrupted", e);   // how the timeout reaches the call
    }
    return "report " + id;
};
ReportApi reports = Resilient.of(ReportApi.class, slow, registry);

assertThatThrownBy(() -> reports.build("r-1"))
        .isInstanceOf(CallTimeoutException.class)
        .hasCauseInstanceOf(IllegalStateException.class);   // what the call threw once interrupted
assertThat(Thread.currentThread().isInterrupted()).isFalse(); // the interrupt is cleared
```

Em um [`ManualClock`](../guides/testing.md), timeouts sync disparam exatamente quando o relógio passa do prazo, sem tick de folga, e timeouts async disparam na thread que avança o relógio. Um stub que simula uma dependência lenta com `clock.sleep(…)` é interrompido como código bloqueante real; um stub que chama `clock.advance(…)` em vez disso se comporta como código que ignora a interrupção.

## Letras miúdas :id=small-print

- Um timeout sync é cooperativo: depende de interrupções. Não consegue parar código que as ignora, e não deve ser usado para limitar trabalho preso em CPU que nunca verifica `Thread.interrupted()`.
- Se o seu código captura `InterruptedException` e segue em frente, a chamada não é cortada; restaure a flag (`Thread.currentThread().interrupt()`) ou relance.
- Uma chamada que termina bem no prazo, enquanto o watchdog a está interrompendo, ainda recebe `CallTimeoutException`: o resultado é decidido uma vez, e a interrupção é então limpa.
- Em uma platform thread, uma chamada bloqueada em I/O clássico de socket segura a thread até o timeout do próprio socket. Virtual threads tornam a maior parte do I/O bloqueante interrompível.
- Dentro de um [prazo](../guides/deadlines.md), um timeout espera o menor entre o seu valor e o tempo que resta, e uma chamada que começa sem tempo falha na hora com `DeadlineExceededException`, sem chamar o método.
- Com `total`, o fallback deixa de fazer parte do retry, então `FallbackContext.attempts()` de um handler é `1` seja o que for que o retry fez; o evento `GaveUp` do retry continua com a contagem. Um `total` definido na configuração muda o valor de um método cujo `@Timeout` declara um. Para um método cuja anotação não o declara, criar a instância falha com [`R4C-REG-011`](../errors.md#r4c-reg-011), também por uma configuração nomeada que ele compartilha com métodos que o declaram; um `Pipeline` o usa como configurado.
- Erros relacionados: [`R4C-ATR-001`](../errors.md#r4c-atr-001) (sintaxe de duração), [`R4C-ATR-002`](../errors.md#r4c-atr-002) (`@Timeout("0")`), [`R4C-ATR-006`](../errors.md#r4c-atr-006) (`enabled`), [`R4C-REG-004`](../errors.md#r4c-reg-004) (`config` desconhecida).

## Quanto custa :id=what-it-costs

> [!MEASURED]
> No AWS Graviton3 (`c7g.xlarge`, JDK 21), uma chamada sync por `@Timeout` que termina a tempo custa 22.2 ns em 1 thread e não aloca nada (uma execução posterior mediu 23.7 ns, uma questão em aberto); o Resilience4j 2.4.0 não tem timeout na thread de quem chama, e o seu `TimeLimiter` com um executor leva 8842 ns e 176 B. Uma chamada async cujo stage ainda está pendente custa 152 ns e 192 B, contra 598 ns e 240 B. [Benchmarks: conclusão do MVP](../benchmarks.md#mvp-completion-classifier-pipeline-events-testkit-2026-10-24-aws-graviton3), [execução posterior](../benchmarks.md#annotated-classes-generics-config-overrides-ticker-bulkhead-2026-10-24-aws-graviton3)

> [!MEASURED]
> Com uma nova virtual thread por requisição, toda chamada cronometrada é a primeira da sua thread e registra a thread no watchdog: cerca de 270 B a mais por thread, e com quatro threads começando ao mesmo tempo cerca de 0.8 µs além dos 9.3 µs que uma virtual thread leva para iniciar e terminar (join). Chamadas cronometradas posteriores na mesma thread não pagam isso. [Benchmarks: um timeout por nova virtual thread](../benchmarks.md#review-fixes)
