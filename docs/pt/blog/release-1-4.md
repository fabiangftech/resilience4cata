# Saiu o resilience4cata 1.4.0

O resilience4cata 1.4.0 já está no Maven Central. A [prévia de 10 de dezembro](coming-in-1-4.md) passou por suas sete
funcionalidades. Três semanas depois ele tem mais quatro, a maior delas os deadlines entre chamadas, previstos de
início para a 1.5.0. Este post conta como atualizar, o que muda sozinho no Micronaut e no Quarkus, e o que entrou
desde então.

*1º de janeiro de 2027 · por [fabiangftech](https://github.com/fabiangftech), autor do resilience4cata*

## Atualizando :id=upgrading

Troque a versão:

<!-- not-compiled: build configuration -->
```groovy
dependencies {
    implementation 'dev.resilience4cata:resilience4cata-all:1.4.0'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor:1.4.0'
}
```

Com o BOM, `resilience4cata-bom:1.4.0` ([instalação](../start/installation.md)). A API, o código gerado e a
configuração da 1.3.0 ficam como estão, e o código gerado por qualquer processador 1.x continua rodando na 1.4.0. Uma
coisa muda no build: o processador agora depende de `resilience4cata-core`, para a aritmética dos orçamentos de
tempo. O Gradle e o Maven o levam ao processor path sozinhos, e o class path da aplicação não muda.

## O que muda sem pedir: o contexto no Micronaut e no Quarkus :id=what-changes-without-asking-context-in-micronaut-and-quarkus

Toda funcionalidade nova da 1.4.0 vem desligada, com uma exceção: a propagação de contexto em dois frameworks. Um
retry assíncrono, um hedge ou uma espera começam seu trabalho em outra thread, e até agora o trace e o MDC de quem
chama ficavam para trás.

- **Micronaut** leva seu `PropagatedContext` para esse trabalho, como fazem os executors do próprio Micronaut: a
  tentativa vê o trace, o MDC e a request de quem chama. `resilience4cata.micronaut.context-propagation.enabled=false`
  mantém o comportamento anterior. Não com `micronaut.propagation=scoped-value`.
- **Quarkus**, com `quarkus-opentelemetry` e `resilience4cata-opentelemetry`, leva o span atual, e o Quarkus coloca
  os ids de trace e de span no MDC da tentativa. Antes, essas tentativas começavam traces novos.
  `quarkus.resilience4cata.context-propagation.enabled=false` (em tempo de build) mantém o comportamento anterior.
- **Spring Boot** só faz isso quando pedido, com `resilience4cata.spring.context-propagation.enabled=true`. Ele
  registra um `MicrometerContextPropagator`, que captura cada valor que a biblioteca de propagação de contexto do
  Micrometer conhece. Essa captura é montada em cada chamada assíncrona, mesmo numa que dá certo na hora, por isso
  fica desligado por padrão.

Os propagadores do Micronaut e do OpenTelemetry custam poucos nanossegundos e não alocam nada, por isso estão
ligados. O do Micrometer monta sua captura toda vez:

| Propagador | Retry assíncrono cuja primeira tentativa dá certo, 1 thread |
|---|---:|
| nenhum | 13.1 ns, 24 B |
| `PropagatedContext` do Micronaut | 19.0 ns, 24 B |
| `OpenTelemetryContextPropagator` | 22.2 ns, 24 B |
| `MicrometerContextPropagator` | 82.9 ns, 232 B |

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 21, ns e bytes por chamada. De [os propagadores de contexto das
> integrações](../benchmarks.md#context-defaults).

Sem framework, o `OpenTelemetryContextPropagator` do `resilience4cata-opentelemetry` faz o mesmo para qualquer
aplicação com OpenTelemetry, pelo armazenamento de contexto que ela tiver, incluindo o do agente Java
([OpenTelemetry](../guides/opentelemetry.md#context)). Veja [métodos async](../guides/async.md#context-frameworks).

## Afinal, deadlines :id=deadlines-after-all

Um método protegido que chamava outro lhe passava todo o seu orçamento. Um `Deadline` é um instante que toda chamada
protegida feita dentro dele respeita, então uma chamada aninhada recebe só o tempo que resta:

<!-- snippet: deadline-client -->
```java
public interface PricingClient {

    @Retry(maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout("200ms")                     // per attempt
    String quotePrice(String sku);
}
```

<!-- snippet: deadline-run -->
```java
String price = Deadline.after(Duration.ofMillis(500)).call(() -> pricing.quotePrice("sku-1"));
```

Contra um serviço que nunca responde, quem chama espera 500 ms em vez de 900: o timeout da segunda tentativa encolhe
para os 150 ms que restam, e a terceira tentativa não começa. Um retry desiste com `Reason.DEADLINE`, um timeout espera
o menor entre seu valor e o tempo restante, um hedge, um rate limiter e um bulkhead não esperam além dele, e as
chamadas assíncronas o levam às tentativas que começam em outra thread. Até o primeiro deadline ser aberto, nada é lido
([deadlines](../guides/deadlines.md)).

O mesmo limite, escrito no método: `@Timeout(value = "200ms", total = "500ms")` executa cada tentativa e as esperas
entre elas dentro de um deadline de 500 ms, aberto dentro do fallback, então o fallback continua respondendo
([timeout](../policies/timeout.md#total)).

Com ele vieram três adições menores:

- **Contagem de tentativas.** `recordAttempts` conta as tentativas de um retry por número (`1`, `2`, `3`, `4+`) e
  resultado, exportadas como `r4c.retry.attempts` e, com `recordLatency`, `r4c.retry.attempts.duration`. Desligado por
  padrão ([métricas de tentativas](../guides/micrometer.md#attempt-metrics)).
- **Uma ordem de políticas para o `Pipeline`.** `Pipeline.Builder.order(...)` aninha as políticas como o `@PolicyOrder`
  num método anotado ([mudando a ordem](../guides/pipeline.md#changing-the-order)).
- **Testado onde roda.** As funcionalidades da 1.4.0 rodam em imagens nativas GraalVM de uma aplicação Java sem
  framework, uma Spring Boot e uma Micronaut, e a contagem de tentativas e o `autoHalfOpen` no Spring Boot, no
  Micronaut e no Quarkus, de ponta a ponta.

## Desde a prévia :id=since-the-preview

- **Os erros de compilação apontam para a correção.** Todo erro que o processador reporta termina com um link para a
  sua seção da [referência de erros](../errors.md), que mostra um exemplo errado e como corrigi-lo:

  <!-- not-compiled: compiler output -->
  ```text
  error: [R4C-FB-002] @Fallback(method = "findFallbak") on find: no method named findFallbak in UserClient. Did you mean findFallback? … See https://resilience4cata.dev/en/errors?id=r4c-fb-002
  ```

  Os códigos não mudam. Compare com eles, não com o texto.
- **Um guia para combinar políticas.** [Combinando políticas](../guides/combining.md) monta um método passo a passo,
  de um retry até retry, timeout, breaker e fallback, diz que problema cada camada resolve e termina com os erros a
  evitar. Cada página de política agora tem a mesma escada, do simples ao completo, e também as páginas de Spring
  Boot, Micronaut e Quarkus. Acima de um exemplo cujo método combina políticas, o site mostra a ordem em que elas se
  aninham.
- **Uma política de suporte.** [Suporte](../reference/support.md) diz quais versões recebem correções (a última minor
  da 1.x), o que o CI testa e por quanto tempo a 1.x recebe correções de segurança depois que a 2.0.0 sair (12 meses).
- **Os frameworks sob carga.** Uma aplicação Spring Boot, uma Micronaut e uma Quarkus agora rodam uma hora sob carga
  toda semana, procurando qualquer coisa que cresça, e um canary semanal roda as verificações das integrações na
  versão mais nova de cada framework antes que o projeto a adote ([como é testado](../verification.md#soak)).

## Os números :id=the-numbers

Toda a suíte de benchmarks rodou de novo em 21 de dezembro, 1.4.0 contra 1.3.0 nas mesmas máquinas. Contra o
Resilience4j 2.4.0, os 142 pares do mesmo cenário foram mais rápidos no resilience4cata. Contra a 1.3.0, um retry
async cuja primeira tentativa já terminou passou de 24.8 para 8.6 ns, e os rate limiters async, de `Mono` e de `Flux`
com quatro threads ficaram de duas a quatro vezes mais rápidos, depois de uma regressão desde a 1.1.0 que a 1.4.0
corrige.

O que custa mais também está escrito: um rate limiter esgotado rejeita em 68 ns em vez de 34, o preço dessa correção,
e uma chamada que falha uma vez e é repetida leva de 0.2 a 0.7 ns a mais.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 21, ns por chamada. De [1.4.0 contra 1.3.0, antes da
> release](../benchmarks.md#release-1-4-final) e [o rate limiter sob contenção](../benchmarks.md#rate-limiter-clock-first).

## O que vem :id=next

Os deadlines eram o plano da 1.5.0, e saem agora. A 1.5.0 ainda não tem uma lista fechada: o
[roadmap](../roadmap.md#on-request) lista o que é construído quando alguém traz um caso de uso, como hedging de
chamadas bloqueantes ou um atraso do hedge a partir da latência medida. Se um deles é o seu, abra uma
[discussão](https://github.com/fabiangftech/resilience4cata/discussions).

A lista completa de mudanças está no [changelog](../changelog.md#v1-4-0).
