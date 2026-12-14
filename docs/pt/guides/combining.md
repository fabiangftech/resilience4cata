# Combinar políticas

Uma política raramente resolve um problema sozinha. Este guia faz um método crescer uma política por vez, de um
retry simples até um stack com timeout, circuit breaker e fallback, e diz em cada passo que problema a nova política
resolve e o que ela muda para as outras. Depois vêm os stacks para outros problemas (uma dependência lenta, a cota de
um parceiro, uma capacidade que ninguém conhece) e, por fim, como escrever o stack inteiro uma vez e reutilizá-lo.

Os exemplos são interfaces Java puras envolvidas com `Resilient.of`. As mesmas anotações funcionam em beans
[Spring](spring-policies.md), [Micronaut](micronaut-policies.md) e [Quarkus](quarkus-policies.md). Todo exemplo
compila, e o que o texto diz sobre ele roda em um teste.

## Visão geral :id=at-a-glance

| Passo | Adiciona | Porque |
|---|---|---|
| [1](#retry) | `@Retry` | Algumas falhas somem se você tentar de novo |
| [2](#timeout) | `@Timeout` | Uma tentativa que trava nunca falha, então nunca é repetida |
| [3](#circuit-breaker) | `@CircuitBreaker` | Quando a dependência está fora, as repetições só aumentam a carga |
| [4](#fallback) | `@Fallback` | Quem chama é mais bem servido por uma resposta degradada do que por uma exceção |

Seja qual for a ordem em que você as escreve, elas se aninham como `Fallback → Retry → CircuitBreaker → Timeout →
método`, a [ordem padrão](../policies/README.md#default-order).

## 1. Retry: tentar de novo :id=retry

Uma consulta de estoque falha de vez em quando por uma conexão derrubada, e a próxima tentativa costuma funcionar.
Repita os erros de I/O, e só eles: um `IllegalArgumentException` por um SKU desconhecido falharia igual três vezes.

<!-- snippet: combining-retry -->
```java
@Retry(maxAttempts = 3, delay = "200ms", retryOn = IOException.class)
String availability(String sku) throws IOException;
```

Dois `IOException` e depois uma resposta: quem chama recebe a resposta, depois de três chamadas. Um
`IllegalArgumentException` chega depois de uma. As esperas crescem (200 ms, depois 400 ms) e são aleatórias
(`jitter = FULL` por padrão), para que quem falhou junto não repita junto.

Repita só o que é seguro repetir: uma leitura, ou uma escrita com chave de idempotência
([chamadas HTTP](http-calls.md#idempotency)).

## 2. Timeout em cada tentativa :id=timeout

Um retry trata falhas, mas uma tentativa que trava nunca falha: quem chama espera tanto quanto a dependência. Um
timeout transforma o travamento em falha.

<!-- snippet: combining-timeout -->
```java
@Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
@Timeout("1s")
String availability(String sku) throws IOException;
```

- **Por tentativa.** O timeout fica dentro do retry, então cada tentativa tem seu próprio segundo. Uma tentativa que
  trava é interrompida depois de um segundo e falha com `CallTimeoutException`, e a próxima começa.
- **Coloque-o em `retryOn`.** `CallTimeoutException` não é um `IOException`. Só com `retryOn = IOException.class`, o
  primeiro timeout encerraria a chamada. O `retryOn` padrão (`Exception`) o inclui.
- **A chamada inteira** pode levar até 3 × 1 s mais as esperas. Para limitá-la, use
  [`@TimeBudget`](../policies/README.md#time-budget), que confere a soma na compilação, ou um único prazo em volta de
  todas as tentativas com [`@PolicyOrder({TIMEOUT, RETRY})`](../policies/README.md#changing-the-order).

## 3. Circuit breaker: parar de insistir :id=circuit-breaker

Quando o serviço de estoque fica fora por minutos, cada chamada ainda faz três tentativas e espera entre elas. É o
triplo da carga sobre um serviço que tenta se recuperar, e falhas lentas para quem chama. Um circuit breaker percebe a
taxa de falhas e, enquanto está aberto, faz as chamadas falharem na hora.

<!-- snippet: combining-breaker -->
```java
@Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
@CircuitBreaker(name = "inventory", windowSize = 20, minimumCalls = 4)
@Timeout("1s")
String availability(String sku) throws IOException;
```

O breaker fica dentro do retry, então registra cada tentativa. Com o serviço fora:

1. A primeira chamada faz três tentativas. Três falhas são registradas, e quem chama recebe o `IOException`.
2. A primeira tentativa da segunda chamada é a quarta falha: com `minimumCalls = 4` atingido e 100% de falhas, o
   breaker abre. A tentativa seguinte é rejeitada com `CallNotPermittedException`, que um retry nunca repete, então a
   chamada termina ali em vez de esperar o backoff.
3. As chamadas seguintes falham na hora com `CallNotPermittedException`, sem chegar ao serviço, até passar
   `waitInOpen` (60 s por padrão) e algumas chamadas de teste verificarem se ele se recuperou.

`minimumCalls = 4` deixa o exemplo curto. Em produção, deixe o breaker ver chamadas suficientes para julgar: o padrão
é uma janela de 100 chamadas, todas necessárias. Para um método chamado poucas vezes por minuto, use uma
[janela de tempo](../policies/circuit-breaker.md#attributes). Com `@PolicyOrder({CIRCUIT_BREAKER, RETRY})` o breaker
registra cada chamada uma vez em vez de cada tentativa ([mudar a ordem](../policies/README.md#changing-the-order)).

## 4. Fallback: responder mesmo assim :id=fallback

Agora quem chama recebe um `IOException`, um `CallTimeoutException` ou um `CallNotPermittedException`. Se a página
pode mostrar "desconhecido" em vez de um erro, diga isso com um fallback.

<!-- snippet: combining-fallback -->
```java
@Fallback(method = "availabilityUnknown")
@Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
@CircuitBreaker(name = "inventory", windowSize = 20, minimumCalls = 4)
@Timeout("1s")
String availability(String sku) throws IOException;

default String availabilityUnknown(String sku, Exception failure) {
    return "unknown, check again later";
}
```

O fallback é sempre a camada mais externa, então vê o resultado final: a última falha quando as repetições desistem,
e a rejeição de um breaker aberto. Com o serviço fora, a primeira chamada responde "unknown" depois das três
tentativas, e quando o breaker abre, as chamadas respondem "unknown" na hora, sem chegar ao serviço.

- **Ele recebe `Exception`**, então um `Error` (`OutOfMemoryError`, `StackOverflowError`) continua chegando a quem
  chama.
- **Para responder de outro jeito enquanto o breaker está aberto**, adicione uma sobrecarga que receba
  `CallNotPermittedException` ([com um fallback](../policies/circuit-breaker.md#with-a-fallback)). Vence a sobrecarga
  mais específica.
- **Para tratar só algumas falhas**, restrinja o parâmetro ou use `applyOn` e `skipOn`
  ([Fallback](../policies/fallback.md#sibling-methods)).

## Outros problemas, outros stacks :id=other-stacks

### Uma dependência lenta: bulkhead e timeout :id=bulkhead

Um serviço de relatórios que fica lento não falha: deixa suas threads esperando, até não sobrar nenhuma para o resto.
Um bulkhead limita quantas chamadas rodam ao mesmo tempo, e um timeout quanto tempo cada uma ocupa sua vaga.

<!-- snippet: combining-bulkhead -->
```java
@Bulkhead(name = "reports", maxConcurrent = 10)
@Timeout("5s")
@Fallback(method = "reportLater")
String report(String id);

default String reportLater(String id, BulkheadFullException full) {
    return "report " + id + " is queued";
}
```

- **Dez por vez.** A décima primeira chamada concorrente é rejeitada na hora (`maxWait` é 0 por padrão) com
  `BulkheadFullException`, e o fallback responde.
- **O timeout fica fora do bulkhead**, então uma vaga é ocupada só enquanto o método roda, nunca mais de cinco
  segundos. Um bulkhead fora do timeout seguraria a vaga até o timeout disparar.
- **O fallback recebe só `BulkheadFullException`.** Um timeout continua chegando a quem chama como
  `CallTimeoutException`.
- **Um circuit breaker nunca conta um bulkhead cheio** como falha: é a sua própria carga, não uma dependência falhando.

### A cota de um parceiro: rate limiter :id=rate-limiter

Um provedor de SMS aceita 10 mensagens por segundo e responde 429 acima disso. Fique abaixo da cota do seu lado.

<!-- snippet: combining-rate-limiter -->
```java
@RateLimiter(name = "sms", permits = 10, period = "1s", maxWait = "500ms")
@Fallback(method = "sendLater")
String send(String phone, String text);

default String sendLater(String phone, String text, RateLimitExceededException limited) {
    return "queued for " + phone;
}
```

- **Uma rajada de 10, depois uma permissão a cada 100 ms.** A décima primeira mensagem no mesmo instante espera 100 ms
  pela permissão e é enviada.
- **`maxWait` limita a espera.** Uma chamada cuja permissão está a mais de 500 ms é rejeitada com
  `RateLimitExceededException`, e o fallback põe a mensagem na fila.
- **Compartilhe a cota com `name`.** Todo método com `name = "sms"` pega permissões do mesmo limiter.
- **Não repita uma rejeição sem querer.** Um `@Retry` externo repete `RateLimitExceededException` depois da sua
  espera. Coloque-o no `abortOn` do retry quando o motivo é a cota.

### Capacidade desconhecida: adaptive limit :id=adaptive-limit

Um backend de busca aguenta 30 consultas concorrentes num dia calmo e 8 durante uma reindexação, e ninguém sabe dizer
qual é a vez. Um adaptive limit mede a latência e move o limite sozinho.

<!-- snippet: combining-adaptive-limit -->
```java
@AdaptiveLimit(name = "search", maxLimit = 100)
@Timeout("500ms")
@Fallback(method = "noResultsYet")
List<String> search(String query);

default List<String> noResultsYet(String query, AdaptiveLimitFullException overloaded) {
    return List.of();
}
```

- **Começa em `initialLimit`** (20) e se move entre `minLimit` e `maxLimit` conforme a latência muda.
- **O timeout o alimenta.** Ele fica dentro do limite, então um `CallTimeoutException` conta como descarte, um sinal de
  sobrecarga que baixa o limite.
- **Chamadas acima do limite atual** são rejeitadas na hora com `AdaptiveLimitFullException`, e o fallback devolve
  nenhum resultado em vez de um erro.

### Latência de cauda: hedge :id=hedge

Quando o p99 está muito acima do p50 numa leitura idempotente sobre backends replicados, uma segunda tentativa
iniciada depois de uma espera curta costuma terminar primeiro. `@Hedge` ocupa o lugar de `@Retry` no stack e funciona
em métodos que devolvem `CompletableFuture`. [Hedge](../policies/hedge.md#with-other-policies) tem um stack completo
com breaker, timeout e fallback.

## O stack inteiro, uma vez: um bundle :id=bundle

Todo cliente de um parceiro precisa do mesmo stack, e copiar quatro anotações em cada método acaba divergindo.
Escreva-as uma vez como [bundle](bundles.md):

<!-- snippet: combining-bundle -->
```java
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.ResiliencePolicy;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.TimeBudget;
import dev.resilience4cata.annotation.Timeout;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@ResiliencePolicy
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.METHOD, ElementType.TYPE})
@Retry(maxAttempts = 3, delay = "200ms")
@CircuitBreaker(name = "partner", windowSize = 20, minimumCalls = 4)
@Timeout("1s")
@TimeBudget("4s")          // 3 × 1s + waits 200ms + 400ms = 3.6s: checked when you compile
public @interface PartnerCall {
}
```

Depois coloque-o na interface, e mude por método só o que difere:

<!-- snippet: combining-bundle-usage -->
```java
@PartnerCall
public interface PaymentsApi {

    @Fallback(method = "pending")
    String status(String paymentId);

    @Retry(maxAttempts = 1)                  // never repeat a charge: the bundle's retry, one attempt
    String charge(String orderId);

    @PolicyOrder({CIRCUIT_BREAKER, RETRY})   // the breaker counts each refund once, not each attempt
    String refund(String paymentId);

    default String pending(String paymentId, CallNotPermittedException open) {
        return "pending";                    // only while the breaker is open
    }
}
```

- **Todo método recebe o bundle.** Uma anotação escrita num método vence a do bundle, atributo por atributo: `charge`
  mantém o breaker e o timeout, mas faz uma única tentativa.
- **Um breaker para o parceiro.** Os três métodos compartilham o breaker chamado `partner`: quando o parceiro está
  fora, todos falham rápido.
- **A ordem pode mudar por método**, como em `refund`. O fallback continua sendo o mais externo.
- **Mude os números sem recompilar.** Cada instância com nome lê seus valores da [configuração](configuration.md): a
  chave `instances.partner.circuitBreaker.waitInOpen`, por exemplo. O orçamento de tempo é conferido de novo com os
  valores configurados quando a interface é envolvida.

## Erros a evitar :id=mistakes

- **Repetir o que não é seguro repetir.** Um pagamento, um e-mail ou um insert sem chave de idempotência podem
  acontecer duas vezes. Use `maxAttempts = 1` neles, como `charge` acima.
- **Restringir `retryOn` e esquecer o timeout.** `CallTimeoutException` não é um `IOException` (passo 2).
- **Um rate limiter fora do breaker.** Gastaria permissões em chamadas que o breaker depois rejeita. A ordem padrão o
  coloca dentro.
- **Um bulkhead fora do timeout.** Seguraria a vaga até o timeout disparar. A ordem padrão o coloca dentro.
- **Um fallback que esconde bugs.** Um fallback que recebe `Throwable` também responde por um `OutOfMemoryError` ou um
  `NullPointerException` do seu próprio código. Receba a exceção mais restrita que signifique "a dependência falhou".
- **Repetições sem limite total.** Três tentativas com um timeout cada podem levar mais do que quem chama espera.
  Adicione `@TimeBudget` e deixe o compilador fazer a soma.
