# Decisões de design

> **Status: no Maven Central e estável desde a 1.0.0** ([changelog](changelog.md)). As seis policies do MVP funcionam de ponta a ponta, síncronas e assíncronas, em interfaces e classes anotadas, além de configuração externa, classificadores, a API programática, eventos, snapshots e o testkit; veja o [status da implementação](#implementation-status). Chegou agora? Comece pelo [quickstart](start/quickstart.md). Esta página também resume as decisões de design tomadas antes do primeiro código (fase 1).
>
> Versão em espanhol: [es/design.md](../es/design.md)

resilience4cata é uma biblioteca de resiliência para **Java 21+ puro**: circuit breaker, retry, timeout, bulkhead, rate limiter e fallback, declarados com **anotações** que funcionam **sem Spring, CDI nem AspectJ**, e construída para ter **menos overhead que o Resilience4j**.

## Por que mais uma biblioteca de resiliência :id=why-another-resilience-library

1. **Anotações sem framework.** As anotações do Resilience4j só fazem algo através de Spring AOP, AspectJ ou Micronaut. O modo standalone do SmallRye Fault Tolerance é apenas programático. Nenhuma biblioteca popular oferece resiliência declarativa em Java puro ([01 §1.3, §4.2](research/01-landscape.md)).
2. **Desempenho mensurável.** O Resilience4j aloca em toda chamada (272 B/op para um circuit breaker simples na sua própria suíte JMH), usa uma trava na sua sliding window padrão e compõe as policies por meio de lambdas compartilhados que o JIT não consegue fazer inline ([01 §1.7](research/01-landscape.md), [03 §0](research/03-performance-internals.md)). O Polly v8 (.NET) mostra que alocação quase zero é alcançável.
3. **Múltiplas configurações como recurso de primeira classe**: configurações nomeadas com herança, perfis, anotações compostas definidas pelo usuário como `@ExternalCall`, e sobrescritas externas sem recompilar ([04 §6](research/04-api-and-configuration.md)).

## Decisões tomadas na fase 1 :id=decisions-taken-in-phase-1

| Tema | Decisão | Detalhes |
|---|---|---|
| Base Java | Java 21+, testado em 21 e 25 | [arquitetura](architecture.md#build-and-tooling) |
| Build | Gradle com uma Groovy DSL mínima; convention plugins escritos em Java; version catalog. Nada de Kotlin no projeto | [arquitetura](architecture.md#build-and-tooling) |
| Mecanismo de anotação | **Annotation processor em tempo de compilação (APT)** que gera código-fonte Java simples. Sem proxies em tempo de execução, geração de bytecode nem agentes no `core` | [arquitetura](architecture.md#annotation-mechanism) |
| Frameworks | Por enquanto, só Java puro | — |
| Módulos | Nomes de uma palavra: `annotations`, `core`, `processor`, `config`, `testkit`, `micrometer`, `bom`, mais os internos `benchmark`, `stress`, `examples` | [arquitetura](architecture.md#modules) |
| Dependências do `core` | Nenhuma além de JSpecify (veja abaixo) | [arquitetura](architecture.md#modules) |
| Policies do MVP | `@CircuitBreaker`, `@Retry`, `@Timeout`, `@Bulkhead`, `@RateLimiter`, `@Fallback` | [recursos](policies/README.md) |
| Contrato de desempenho | 0 B/op nos caminhos de sucesso, sem travas nos hot paths, garantido por JMH na CI | [recursos](performance.md) |
| Documentação | Markdown puro em `docs/en` e `docs/es`, servido pelo Docsify. O inglês é a fonte da verdade | [arquitetura](architecture.md#documentation) |
| Módulo `annotations` | Separado do `core` | [arquitetura](architecture.md#modules) |
| Durações | Strings (`"250ms"`, `"2s"`, `"PT2S"`), validadas pelo processor | [recursos](policies/README.md) |
| Build das convenções do Gradle | Included build chamado `conventions` (mantém a regra de uma palavra) | [arquitetura](architecture.md#build-and-tooling) |
| Processor | **Obrigatório.** Sem alternativa por proxy em tempo de execução. Se a classe gerada estiver faltando, `Resilient.of` falha na inicialização com uma mensagem que diz como adicionar o processor. O código que não pode ser anotado usa a API programática do `core` | [arquitetura](architecture.md#annotation-mechanism) |
| Retenção das anotações | `CLASS`: as anotações não são carregadas em tempo de execução, então `annotations` pode ser uma dependência `compileOnly`. Passar para `RUNTIME` depois é uma mudança compatível se algum dia for adicionada uma alternativa por proxy | [arquitetura](architecture.md#annotation-mechanism) |
| Anotações na interface vs na implementação | Com `Resilient.of(interface, impl, registry)` só contam as anotações da interface. No estilo de subclasse (`Resilient.create(Impl.class, registry)`), em que uma classe entra ao declarar ela mesma pelo menos uma anotação, as anotações da classe **vencem**, atributo por atributo: interface < método da interface < classe < método da classe (um método que sobrescreve um método da superclasse vence sobre ele). Métodos que sobrescrevem os de `Object` só recebem as anotações escritas neles | [arquitetura](architecture.md#interface-vs-implementation-annotations) |
| Autoinvocação | **Interceptada** no estilo de subclasse: `this.other()` passa pela sobrescrita gerada, então suas policies se aplicam. Não é possível no estilo wrapper de interface, em que as chamadas dentro da implementação do usuário nunca chegam ao wrapper; isso está documentado, e quem precisa disso anota uma classe não final | [arquitetura](architecture.md#self-invocation) |
| Anotações de nulidade | JSpecify como dependência real (`api`) do `core`: a única exceção a "zero dependências". É um jar só de anotações, de poucos KB, e dá informação de nulidade a IDEs, Kotlin e NullAway | [arquitetura](architecture.md#modules) |
| Hot reload | **Nenhum.** A configuração é imutável depois que o registry é construído; mudá-la significa reiniciar a aplicação. Isso mantém todo valor de configuração em campos `final` no hot path | [recursos](guides/configuration.md) |
| Coordenadas | Domínio `resilience4cata.dev`: groupId Maven `dev.resilience4cata`, pacote raiz `dev.resilience4cata` | [arquitetura](architecture.md#modules) |

## Decisões de API para a 1.0 :id=api-decisions

Tomadas quando a API foi revisada antes do congelamento ([plano até a 1.0](plan-1.0.md), fase 1). Cada uma mantém a API atual de propósito; mudá-la depois da 1.0 exigiria uma nova versão major, a menos que a mudança seja aditiva.

| Tema | Decisão | Por quê |
|---|---|---|
| `@Timeout` não tem `name` | Mantido | Um timeout não tem estado que valha a pena compartilhar por nome; seu `value` é a duração. Adicionar `name` depois é aditivo |
| Parâmetros de lista dos builders (`retryOn(List<Class<? extends Throwable>>)`) | Mantido | `List.of(A.class, B.class)` escrito na chamada infere o tipo certo; só uma variável com tipo `List<Class<? extends Exception>>` é recusada. Ampliar para `Collection<…>` não compensava uma segunda forma para cada atributo de lista |
| Ordem dos argumentos: `Resilient.of(type, delegate, registry)`, `Resilient.create(type, registry, args…)`, `Pipeline.builder(registry, id)` | Mantido | `create` termina com os varargs do construtor, então o registry não pode vir por último; `of` e `create` começam ambos pelo tipo, e `Pipeline.builder` não tem tipo para começar |
| Enum da anotação `LimitAlgorithm` vs `AdaptiveLimitConfig.Algorithm` | Mantido | Os enums das anotações são tipos de nível superior, onde `Algorithm` sozinho seria vago; os enums de configuração são aninhados, onde o nome da configuração os qualifica. Renomear o enum de configuração também quebraria o código gerado pela 0.13.0, que o nomeia |
| Formas dos snapshots (os snapshots de retry, timeout e hedge embutem `config`; bulkhead, rate limiter e adaptive limit copiam alguns campos; o do circuit breaker não tem nenhum dos dois) | Mantido | Cada snapshot traz o que um operador lê ao lado das contagens ao vivo; componentes podem ser adicionados depois (mantendo o construtor antigo), então um campo que falta ainda pode chegar |
| As taxas de `CircuitBreakerSnapshot` são `-1` antes de a janela ter `minimumCalls` | Mantido | Documentado no record, e o JSON dos endpoints mostra o mesmo `-1`. Um acessor `hasRates()` pode ser adicionado depois |
| `Pipeline.Builder.retry(String)` ao lado de `retry(Consumer)` (e os mesmos pares para cada policy) | Mantido | `retry(null)` é ambíguo, mas null nunca é um argumento com sentido ali; `retry(String, Consumer)` aceita um consumer nulo |
| `LockedOverride.policy` é uma `String` | Mantido | É a chave de configuração da policy (`retry`, `circuitBreaker`, …), o mesmo texto que um usuário escreve nas properties |
| Dois enums chamados `ExhaustedResult` (`Pipeline.ExhaustedResult`, e o da anotação, que também tem `INHERIT`) | Mantido | Eles ficam em módulos diferentes e raramente são importados juntos; a anotação precisa de `INHERIT`, a pipeline não pode tê-lo |
| Nomes dos interruptores das três integrações: `resilience4cata.spring.*` e `resilience4cata.micronaut.*`, mas `quarkus.resilience4cata.*`; `wrap` e um `exclude` de primeiro nível no Spring, `beans.enabled` e `beans.exclude` no Quarkus, nenhum interruptor geral no Micronaut; o health check é desligado com `management.health.resilience4cata.enabled` no Spring, mas com o `health.enabled` da própria extensão no Micronaut e no Quarkus | Mantido, de propósito | Cada um segue seu framework: extensões do Quarkus são configuradas sob `quarkus.`, o Spring Boot desliga um health indicator sob `management.health.`, e o Micronaut envolve só os beans marcados com `@ResilientBean`, então não há nada para ligar ou desligar. Com nomes uniformes, cada integração pareceria estranha no próprio framework. Renomeá-los quebraria configuração que os arquivos de `contract/` fixam; aliases podem ser adicionados depois |

## Status da implementação :id=implementation-status

| Peça | Status |
|---|---|
| `@Retry` | **Pronto de ponta a ponta**: anotação, validação e geração no processor, runtime `RetryPolicy`, registry com padrões e configurações nomeadas, anotações compostas, mesclagem em nível de tipo e de método |
| `@CircuitBreaker` | **Pronto de ponta a ponta**: janelas por contagem e por tempo, máquina de estados lock-free, sondas em meio aberto com `maxWaitInHalfOpen`, chamadas lentas, `recordOn`/`ignoreOn`, instâncias compartilhadas por `name`, aninhado dentro de `@Retry`, e `forceOpen`/`disable`/`reset` através de `registry.circuitBreaker(id)` |
| `@Timeout` | **Pronto de ponta a ponta** (assíncrono: veja *Métodos assíncronos*). Métodos síncronos: a chamada fica na thread de quem chama e uma thread watchdog compartilhada a interrompe quando ela se atrasa (resolução: `timeout / 16`, 1–50 ms, nunca cedo); a interrupção é sempre limpa depois. Aplicado por tentativa, dentro do circuit breaker |
| `@Bulkhead` | **Pronto de ponta a ponta**: limite no estilo semáforo com `maxConcurrent`; com `maxWait = "0"` um contador lock-free cujas rejeições só leem, senão um semáforo não justo com o mesmo contador para os slots livres, que estaciona as virtual threads em espera sem pinning; instâncias compartilhadas por `name`; camada mais interna, então um slot só fica ocupado enquanto o método executa e a espera por um conta para o `@Timeout`. Métodos assíncronos com `maxWait > 0` esperam sem bloquear: entram numa fila FIFO, recebem diretamente um slot liberado (a chamada começa numa nova virtual thread) e são rejeitados depois de `maxWait`; quem chama de forma síncrona e assíncrona compartilha os slots, com justiça aproximada entre eles |
| `@RateLimiter` | **Pronto de ponta a ponta**: `permits` por `period` com GCRA (generic cell rate algorithm) sobre um `long`: uma rajada de até `permits` depois de um período calmo, e então uma permissão a cada `period / permits`; sem thread em segundo plano, e uma rejeição só lê. Com `maxWait`, uma chamada reserva a próxima permissão e dorme até a hora dela; uma espera interrompida devolve a permissão. Instâncias compartilhadas por `name`, inspeção através de `registry.rateLimiter(id)`. Camada dentro do circuit breaker, então chamadas rejeitadas pelo breaker não usam permissão |
| `@Fallback` | **Pronto de ponta a ponta** (assíncrono: veja *Métodos assíncronos*), como a camada mais externa, então também vê as rejeições (`CallNotPermittedException`, `BulkheadFullException`, `RateLimitExceededException`, `CallTimeoutException`). Duas formas, ambas verificadas em tempo de compilação: uma classe handler tipada (`FallbackHandler<T>`, `T` atribuível ao tipo de retorno, construtor público sem argumentos, uma instância por método) que recebe um `FallbackContext` com a falha, o número de tentativas e os argumentos; ou métodos irmãos com os parâmetros originais mais um parâmetro de exceção opcional, vencendo o tipo de exceção mais específico. Com o wrapper de interface, os métodos irmãos devem ser métodos `default`, abstratos ou `static` da interface, porque a classe gerada não pode chamar métodos privados. `applyOn`/`skipOn` filtram as falhas (`skipOn` vence). Com `@Retry`, o fallback executa onde o laço de retry desiste, então conhece as tentativas sem alocar nada no caminho de sucesso. Uma exceção checked lançada por um handler é relançada se o método a declara; senão, é envolvida em `UndeclaredThrowableException`. Métodos genéricos são suportados: os métodos irmãos declaram os mesmos parâmetros de tipo (por posição, com os mesmos limites) e são chamados com argumentos de tipo explícitos; uma classe handler só funciona quando o tipo do resultado não depende dos parâmetros de tipo do método |
| `@Hedge` | **Pronto (só assíncrono)** na 0.4.0: a mesma chamada é iniciada de novo depois de `delay` sem resultado, ou imediatamente depois de uma falha em `hedgeOn`; o primeiro sucesso vence e as outras tentativas são canceladas através de todas as policies internas (um breaker não registra nada, um bulkhead libera o slot). Um `int` de progresso por chamada, alterado por compare-and-set, decide o resultado exatamente uma vez; atrasos no timer assíncrono lock-free (ou exatos num `ManualClock`); um hedge budget (ativado por padrão) limita a carga extra. Exclusivo com `@Retry` num mesmo método; métodos síncronos são um erro de compilação por enquanto ([recursos](policies/hedge.md)) |
| `@AdaptiveLimit` | **Pronto** na 0.6.0, síncrono e assíncrono: um bulkhead cujo limite se move sozinho, entre `minLimit` e `maxLimit`, a partir da latência das chamadas (Netflix concurrency-limits: `GRADIENT2`, o padrão, ou `AIMD`), recalculado uma vez por janela pela thread que conclui uma chamada depois do fim da janela; os descartes (`dropOn`: timeouts e bulkheads cheios por padrão) fazem o AIMD recuar; só fail-fast, ainda sem Vegas ([página](policies/adaptive-limit.md)) |
| Métodos assíncronos | **Pronto** para todas as policies: um método que retorna `CompletionStage<T>` ou `CompletableFuture<T>` recebe a pipeline assíncrona, decidida pelo tipo de retorno (sem anotação extra). Uma exceção lançada antes de o delegate retornar um stage, ou um stage `null`, conta como chamada com falha. Os retries são agendados, nunca dormidos: a primeira tentativa roda na thread de quem chama, as seguintes em novas virtual threads. O timeout falha o future com `CallTimeoutException` e cancela o stage atrasado (`Future.cancel`); ele roda num timer lock-free (caixas de entrada em faixas, uma via por duração, cancelamento por um CAS de estado) que nunca dispara cedo e dispara no máximo cerca de dois ticks atrasado (tick = menor timeout assíncrono / 16, 1–50 ms), e um stage que já está completo pula o timer. O bulkhead segura seu slot até o stage completar. O `maxWait` do rate limiter reserva a permissão e inicia a chamada quando chega a hora, sem bloquear. Os fallbacks podem retornar `T` ou um stage de `T`. Uma thread de timer daemon para a biblioteca; tudo o que ela dispara roda numa virtual thread. Stages com curinga (`CompletionStage<? extends X>`, `CompletableFuture<?>`) são suportados: as policies, os fallbacks e os classificadores trabalham com o limite superior `X`, e os fallbacks também podem retornar um `CompletionStage<? extends X>`. Limites: sem `? super X` nem tipos de stage personalizados. Cancelar o future retornado cancela o stage do delegate e cada camada solta o que segura: o bulkhead libera seu slot, o breaker não registra nada, nenhum timeout ou backoff fica pendente, nenhuma outra tentativa começa e nenhum fallback roda (`AsyncCancellationEndToEndTest`, também com `Pipeline.executeAsync`) |
| `classifier` em `@Retry` / `@CircuitBreaker` | **Pronto**, síncrono e assíncrono: um `Classifier<T>` decide para resultados e exceções (`SUCCESS`, `FAILURE`, `IGNORE`), verificado em tempo de compilação, uma instância por método. Ele substitui `retryOn`/`recordOn` (combiná-los é um erro de compilação); `abortOn`/`ignoreOn` continuam vencendo. Um resultado `FAILURE` é retentado e, quando as tentativas acabam, retornado como está (sem `@Fallback`), ou lançado como um `ResultRejectedException` que vai para o `@Fallback` com `onExhaustedResult = THROW`. Um classificador que lança exceção (o do retry ou o do breaker) encerra a chamada imediatamente, com um evento `GaveUp` (`CLASSIFIER_FAILED`). Métodos sem classificador geram o mesmo código de antes ([recursos](guides/classifiers.md)) |
| API programática (`Pipeline`) | **Pronto**: uma pipeline imutável construída a partir de um `ResilienceRegistry` para código que não pode ser anotado; as mesmas policies, ordem e semântica do código gerado, síncrona e assíncrona, com fallback e classificadores, `run(...)` para chamadas sem resultado, fallbacks assíncronos que retornam um stage, e `onExhaustedResult`; sem alocação no caminho de sucesso síncrono ([recursos](guides/pipeline.md)) |
| Eventos e snapshots | **Pronto**: eventos selados tipados (transições e rejeições do breaker, retries, timeouts, rejeições de bulkhead e rate limiter, fallbacks), registrados no builder do registry, sem custo quando ninguém escuta; `registry.snapshot()` e `snapshot()` nos handles retornam records somente leitura ([recursos](guides/observability.md)) |
| Suporte a testes (`testkit`) | **Pronto**: `ManualClock` conduz retries, breakers, rate limiters, timeouts síncronos e assíncronos, esperas síncronas e assíncronas de bulkhead e atrasos assíncronos através de `Builder.ticker(...)`; jitter com semente com `Builder.random(...)` ([recursos](guides/testing.md)) |
| Classes anotadas (estilo de subclasse) | **Pronto de ponta a ponta**, síncrono e assíncrono: uma classe não final que declara uma anotação de resiliência recebe uma `<Class>$Resilient extends <Class>` gerada, criada com `Resilient.create(Type.class, registry, constructorArgs...)` ou `new Type$Resilient(registry, ...)`. Só os métodos com policies são sobrescritos, cada um terminando com `super.method(...)`, então a autoinvocação (`this.other()`) é interceptada. As anotações das interfaces implementadas e das superclasses são mescladas, atributo por atributo: interface < método da interface < classe < método da classe. Classes final, sealed, abstract, internas e privadas, records, enums, e métodos final anotados em nível de método são erros de compilação. Uma classe que só implementa uma interface anotada não é processada: ela recebe as policies da interface através de `Resilient.of` ([recursos](guides/annotated-classes.md)) |
| Configuração externa (módulo `config`) | **Pronto (MVP)**: arquivos properties, recursos do classpath, variáveis de ambiente (`R4C_…`) e propriedades de sistema (`r4c.…`); padrões, configurações nomeadas, `extends`, perfis, sobrescritas por instância (`instances.<id>.*`, que vencem os valores das anotações); uma configuração nomeada definida tanto no código quanto externamente recebe os valores externos atributo por atributo; validação estrita que reporta todos os problemas de uma vez com sua origem e um "você quis dizer" ([recursos](guides/configuration.md)), e `verifyInstances(registry)` para ids de sobrescrita que não correspondem a nenhuma instância.; `locked = true` numa anotação protege seus valores das sobrescritas por instância ([travamento](guides/configuration.md#locking-an-instance)). Ainda não: YAML |
| Registro de processamento incremental do Gradle | **Pronto**: o processor está registrado como isolating (`META-INF/gradle/incremental.annotation.processors`); cada classe gerada tem a interface envolvida como único elemento de origem, então editar um arquivo não relacionado recompila só esse arquivo, e editar um bundle, handler ou superinterface reprocessa só as interfaces que o usam |
| Benchmarks JMH | Retry (um e quatro serviços), circuit breaker (janelas por contagem e por tempo), timeout, bulkhead e rate limiter (1 e 4 threads), métodos assíncronos, classificadores e a `Pipeline` programática, contra o Resilience4j; execuções completas base contra nova em paralelo na AWS com `infra/bench.sh` ([benchmarks](benchmarks.md)) |
| jcstress (módulo `stress`) | **Pronto**: 21 testes jcstress das policies lock-free (contador do bulkhead, rajada e devolução do rate limiter, transições e estado quiet do circuit breaker, protocolo de carimbo de timeout/watchdog, eventos de transição do breaker publicados exatamente uma vez), verificados por mutação (17 de 18 mutantes detectados; um CAS só com release no fim de chamada do timeout é protegido por um teste, mas não foi reproduzido neste Mac). Execute com `./gradlew :stress:jcstress -Pjcstress="-m quick"`; `./gradlew build` só os compila |
| Códigos de erro | **Pronto**: todo diagnóstico do processor (`R4C-APT/ATR/CMP/ASY/CLS/FB/SUB`), erro de wrapping em tempo de execução e de pipeline (`R4C-RT`), erro de registry e de configuração de policy (`R4C-REG`: valores inválidos, configurações nomeadas desconhecidas ou duplicadas, instâncias compartilhadas conflitantes, ids de instância desconhecidos, com "Did you mean …?") e problema de configuração (`R4C-CFG`) tem um código estável e uma seção na [referência de erros](errors.md), com um exemplo errado e a correção; o build compila os exemplos do processor |
| Publicação | Configuração do Maven Central pronta (`r4c.publish`, `bom`, `centralBundle`); da 0.1.0 à 0.13.0 publicadas (`release.yml`) — veja [Releasing](releasing.md) |
| Guia do usuário | **Pronto**: [primeiros passos](start/quickstart.md), cada snippet compilado e executado por `examples/.../GuideTest.java`; `README.md` na raiz para o GitHub |
| CI (GitHub Actions) | **Pronto**, no GitHub: `build` em JDK 21 e 25 a cada push e PR (`./gradlew build -PtestJdk=N`), `alloc-gate` a cada PR (`./gradlew :benchmark:allocationCheck`: 40 benchmarks contra seus orçamentos de B/op em `benchmark/allocation-budgets.properties`), `stress` (jcstress quick, em x86 e ARM) depois de cada push para main e todas as noites, `stress-default` (jcstress no modo padrão em x86 e ARM) semanalmente, `stress-mutants` (manual: enfraquece uma guarda por vez e verifica que o jcstress a detecta, em x86 e ARM), `fuzz` (os testes de modelo e o teste de fuzz do processor com novas sementes) todas as noites, `soak` (todas as policies sob carga por 2 horas, e uma aplicação Spring Boot, uma Micronaut e uma Quarkus por uma hora cada, verificando que nada cresce: [teste de soak](benchmarks.md#soak-test)) semanalmente, `mutation` (testes de mutação PIT do `core`, do `processor`, do `config` e do `reactor` contra seus testes unitários, um relatório dos mutantes que nenhum teste detecta) semanalmente, `canary` (os checks dos módulos de frameworks na release mais nova de cada linha de framework, antes que o projeto a adote: [canary](verification.md#canary)) semanalmente, `sonar` (SonarCloud com cobertura), `consumer` (os artefatos publicados instalados e usados por um projeto Gradle e um Maven, no class path e no module path, como um usuário faria) em PRs que mexem no build ou no processor, `actionlint` nos arquivos de workflow; `release` (manual, numa tag `v<version>`) executa o `build` inteiro primeiro; Dependabot para o version catalog e as actions, que são fixadas por SHA de commit |

## Contexto para inícios assíncronos (1.4.0) :id=context

Status: **aprovada** pelo mantenedor em 2026-12-04, com as três escolhas como propostas: esta API, estas regras de
falha e a ponte do Micrometer em `resilience4cata-micrometer`. O core a tem desde o passo 2 ([passos](#context-steps));
a API abaixo é pública e permanece por toda a linha 1.x ([roadmap](roadmap.md#context)).

### O problema :id=context-problem

Uma chamada assíncrona pode continuar numa thread que quem chama nunca vê. Estes são os lugares onde a biblioteca
inicia trabalho mais tarde, cada um numa nova virtual thread (`Threads.startVirtual`):

| Onde | Iniciado por | Capturado hoje |
|---|---|---|
| A próxima tentativa de um retry (`RetryPolicy.AsyncAttempts`) | o timer de atraso compartilhado (`AsyncSupport.later`) | o context class loader, em `later` |
| A próxima tentativa de um hedge (`HedgePolicy`), depois do seu atraso ou imediatamente depois de uma falha | o timer assíncrono, ou `later(0, …)` | o context class loader |
| O início atrasado de um rate limiter (`RateLimiterPolicy.DelayedStart`) | `later(wait, …)` | o context class loader |
| Uma chamada de bulkhead na fila que recebe seu slot (`BulkheadPolicy`, `BulkheadWaiters`) | a chamada que libera o slot | o context class loader, quando o waiter é criado |
| Um timeout assíncrono que dispara (`TimeoutTimer`) | o timer de timeout | o context class loader, quando a entrada é inserida |

A nova thread não herda nenhum valor thread-local, por design ([métodos assíncronos](guides/async.md)): a thread que
a inicia pertence a outra chamada. Então MDC, spans de tracing e thread-locals de segurança e de locale faltam na
tentativa, nos callbacks das policies, no fallback e nos stages dependentes de quem chama que completam nessa thread.
Os logs e traces de uma requisição perdem seu contexto sem nenhum erro.

Ler o código para este design revelou um bug relacionado. O context class loader deveria ser o de quem chama, como
diz [métodos assíncronos](guides/async.md). Mas um retry e um hedge depois de uma falha o capturam em `later`, que
roda no callback do stage da tentativa que falhou. Quando o stage completa em outra thread (a de um cliente HTTP), o
class loader é o dessa thread. O design abaixo corrige os dois com uma única captura.

### O design :id=context-design

**Capturar na thread de quem chama, quando a chamada começa. Restaurar em volta do trabalho na nova thread. Desfazer
depois.**

```java
package dev.resilience4cata;

/** Carries a thread's context into the work the library starts on another thread for an asynchronous call. */
@FunctionalInterface
public interface ContextPropagator {

    /** On the caller's thread, when an asynchronous call starts. Must not hold anything that needs releasing. */
    Snapshot capture();

    @FunctionalInterface
    interface Snapshot {
        /** On the thread that runs the work, before it; the scope is closed after the work, on the same thread. */
        Scope restore();
    }

    @FunctionalInterface
    interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
```

Registrados no registry, na ordem dada:

```java
ResilienceRegistry registry = ResilienceRegistry.builder()
        .contextPropagator(mdc)
        .contextPropagator(tracing)
        .build();
```

- **Onde fica:** `PolicyEnvironment` guarda os propagators do registry, compostos em um só no momento do build, ou
  `null` se não houver nenhum. As policies o copiam para um campo `final`, como fazem com o clock.
- **Quando captura:** no início de toda chamada assíncrona de uma policy que pode iniciar trabalho mais tarde (retry,
  hedge, rate limiter com `maxWait`, bulkhead com `maxWait`, timeout assíncrono), na thread de quem chama, dentro do
  objeto de estado da chamada que já existe (`AsyncAttempts`, a chamada do hedge, `DelayedStart`, o waiter do
  bulkhead, a entrada do timer). O snapshot substitui ali o campo do class loader: o class loader passa a fazer parte
  do snapshot, capturado no mesmo momento, o que corrige o bug acima.
- **Onde restaura:** em `Threads.startVirtual`, em volta da tarefa: `try (Scope s = snapshot.restore()) { task.run(); }`.
  Com um `ManualClock`, as tarefas rodam na thread que avança o clock, então `close()` importa ali: ele devolve o que
  essa thread tinha.
- **Policies aninhadas:** o início assíncrono de uma policy interna roda dentro do contexto restaurado da externa,
  então captura os mesmos valores de novo. Cada camada captura uma vez por chamada; uma única captura na camada mais
  externa exigiria novo código gerado, e o código gerado por processors mais antigos deve continuar funcionando
  com este core.
- **Chamadas síncronas:** nada. Seus retries dormem e seus timeouts rodam na thread de quem chama.
- **Reactor:** sem mudanças. Os métodos `Mono` e `Flux` já passam o contexto do Reactor para cada tentativa, e a
  propagação automática de contexto do próprio Reactor cobre os thread-locals ali.
- **Chamadas canceladas:** um snapshot que nunca é restaurado é descartado. É por isso que `capture()` não deve
  segurar recursos.

### Falhas num propagator :id=context-failures

- `capture()` lança: na thread de quem chama, quando a policy começa a chamada e antes de começar uma tentativa. Na
  policy mais externa a exceção chega a quem chama como de qualquer código que ele chamou; numa interna, as policies de
  fora veem uma tentativa que falhou, como com qualquer exceção que a chamada lance.
- `restore()` lança: nenhuma tentativa começa sem seu contexto. A chamada falha com essa exceção (as tentativas que
  ainda não começaram nunca começam), então nenhuma chamada espera para sempre. O trabalho que só termina uma chamada
  (um timeout assíncrono que dispara, uma espera do bulkhead que expira) a termina mesmo assim, e a exceção vai para o
  uncaught exception handler da thread.
- `close()` lança: o trabalho terminou e seu resultado está definido, então a exceção vai para o uncaught exception
  handler da thread.

### Custo :id=context-cost

- **Sem propagator:** uma verificação de `null` por chamada assíncrona, em cada camada que pode iniciar trabalho mais
  tarde. Os objetos de estado mantêm o tamanho que têm: o campo do snapshot substitui o campo do class loader.
- **Com propagators:** o que `capture()` custa, uma vez por chamada e camada, também para as chamadas que terminam
  sem iniciar nenhum trabalho mais tarde (um retry cuja primeira tentativa dá certo). Capturar só quando o trabalho é
  agendado leria a thread errada, como mostra o bug do class loader. O `getCopyOfContextMap()` do MDC aloca um mapa
  por captura.
- **Medido antes do merge:** JMH com uma e quatro threads, antes e depois, para os benchmarks assíncronos, e o
  allocation gate sem mudanças sem propagator.

### As integrações :id=context-integrations

- **Spring Boot, Micronaut, Quarkus:** todo bean `ContextPropagator` é registrado, ordenado pela ordenação do próprio
  framework (`@Order`/`Ordered` no Spring Boot, `@Order` no Micronaut, `@Priority` no Quarkus, a maior primeiro). Os
  customizers rodam depois, então ainda podem adicionar um.
- **Propagação de contexto do Micrometer:** `resilience4cata-micrometer` ganha `MicrometerContextPropagator.create()`,
  apoiado no `ContextSnapshotFactory` de `io.micrometer:context-propagation`. Ele carrega todo valor que essa
  biblioteca conhece (MDC através do seu acessor SLF4J, as observations e o tracing do Micrometer) com um único
  propagator. `create(ContextSnapshotFactory)` aceita outro `ContextRegistry` ou `clearMissing(true)`. A dependência
  continua opcional (`compileOnly`, `requires static`), já que aplicações Spring Boot e Micronaut geralmente já a têm.
- **Registrados por conta própria (1.4.0):** o Micronaut declara um propagador do seu `PropagatedContext`, que está
  no seu core, ligado por padrão: quem chama sem contexto captura um snapshot vazio compartilhado, e quem tem contexto
  custa alguns nanossegundos e nenhuma alocação. O Spring Boot declara um bean `MicrometerContextPropagator` quando
  `resilience4cata-micrometer` e `io.micrometer:context-propagation` estão no class path (`@ConditionalOnClass` por
  nome, `@ConditionalOnMissingBean`), mas só com `resilience4cata.spring.context-propagation.enabled=true`: o
  `captureAll()` aloca de 180 a 210 B em toda chamada assíncrona, também nas que dão certo na primeira tentativa, que é
  o caminho de sucesso que as regras dos caminhos quentes protegem ([benchmarks](benchmarks.md#context-defaults)). O do
  Micronaut fica de fora com
  `micronaut.propagation=scoped-value`, onde `PropagatedContext.propagate()` lança uma exceção, para que essas
  aplicações continuem funcionando sem o contexto em vez de falhar em toda chamada. O Quarkus registra um `OpenTelemetryContextPropagator` (de `resilience4cata-opentelemetry`) quando o
  `quarkus-opentelemetry` está presente, ligado por padrão (`quarkus.resilience4cata.context-propagation.enabled`,
  em build): o contexto do OpenTelemetry é o seu tracing, e na nossa thread virtual, que não tem contexto do Vert.x,
  o armazenamento de contexto do Quarkus recorre a um thread-local. O SmallRye Context Propagation não captura e
  restaura por escopo fora da sua SPI, então nada mais é levado. O tracing do Micronaut guarda o contexto do
  OpenTelemetry como um elemento do `PropagatedContext`, então o seu propagador já leva o span.
- **O guia:** uma seção em [métodos assíncronos](guides/async.md) com um propagator de MDC escrito à mão, e o do
  Micrometer.

### Testes :id=context-tests

- Primeiro, um teste que falha hoje: uma chamada assíncrona com retry cujo stage completa em outra thread, verificando
  o class loader da próxima tentativa.
- Testes determinísticos, com `ManualClock` e seams package-private, para cada linha da tabela acima: o valor é
  restaurado para a tentativa, o fallback e os stages dependentes, e removido depois; uma chamada cancelada antes de
  seu trabalho começar nunca restaura; uma falha em cada um dos três métodos.
- O código gerado pelo último release, rodando sobre este core (`-Pr4c.generatedBy=baseline`), também recebe a
  propagação, já que ela vive no core.
- Testes de mutação dos novos caminhos (`:mutation:pitest`).

### Passos :id=context-steps

1. Este design, aprovado (#202).
2. `core`: a API, a captura e a restauração, a correção do class loader, testes e números de JMH. Feito.
3. Os beans das integrações, e o propagator do Micrometer. Feito.
4. O guia, em todos os idiomas. Feito.

## Métricas de chamadas e latência (1.4.0) :id=call-metrics

Status: **aprovado** pelo responsável em 2026-12-04: as três políticas e seus resultados, chaves por instância, uma
contagem e uma duração total por resultado, e os sucessos de um retry síncrono contados só por código gerado pelo
processador 1.4.0 ([roadmap](roadmap.md#call-metrics)). Depois das primeiras medições, o responsável escolheu duas
chaves em vez de uma, para que contar nunca pague o relógio ([custo](#call-metrics-cost)), e, antes dos exportadores, um
contador da duração em vez de um timer ([como é guardado](#call-metrics-storage)). Feito em #209 e #210.

### O que é contado :id=call-metrics-outcomes

| Política | Métrica (Micrometer, OpenTelemetry), tag `outcome` | Resultados |
|---|---|---|
| Circuit breaker | `r4c.circuitbreaker.calls` | `success`, `failure`, `ignored`: como o breaker classificou a chamada |
| Retry | `r4c.retry.calls` | `success_without_retry`, `success_with_retry`, `failure_without_retry`, `failure_with_retry` |
| Timeout | `r4c.timeout.calls` | `success`, `failure`, `timeout` |

- **As rejeições** continuam em `r4c.calls.rejected`: uma chamada rejeitada nunca rodou e não tem duração.
- **A duração do retry** cobre todas as tentativas e as esperas entre elas: o que quem chamou esperou. Um resultado que
  o classifier rejeitou, sem retries restantes, é uma falha, assim como um classifier que lança.
- **Chamadas canceladas** não são contadas, como o breaker já faz com sua janela.
- **Um timeout desativado** não conta nada: não tem camada para medir.
- **Pontos de chamada que compartilham o id de um timeout** têm cada um seu próprio timeout (ao contrário das outras
  políticas, cujas instâncias eles compartilham), mas contam nos contadores do primeiro, para que o handle e os
  exportadores vejam todas as chamadas; as chaves do primeiro ponto de chamada decidem.

### Como ativar :id=call-metrics-switch

- **Duas chaves por instância,** `false` por padrão, herdadas pelos defaults e pelas configurações nomeadas como
  qualquer outra chave, e nos builders (`CircuitBreakerConfig.Builder.recordCalls(true)`):
  - `recordCalls` (`defaults.circuitBreaker.recordCalls`, `instances.<name>.retry.recordCalls`, …) conta as chamadas
    por resultado. Não lê o relógio.
  - `recordLatency` também as conta, e soma sua duração por resultado. Lê o relógio duas vezes por chamada.
- **Os exportadores a seguem:** Micrometer e OpenTelemetry exportam as instâncias que a têm ativada, sem um interruptor
  próprio. Uma instância com ela desativada não exporta nada novo.
- **No código:** `CircuitBreakerHandle.callStats()`, `RetryHandle.callStats()` e `TimeoutHandle.callStats()` retornam
  um `CallStats` (`outcomes()`, `count(outcome)`, `timed()`, `totalNanos(outcome)`), ou `null` quando as duas chaves
  estão desativadas.

### Como é guardado :id=call-metrics-storage

- **Um `LongAdder` por resultado** para a contagem, e com `recordLatency` um segundo para o total de nanossegundos,
  num objeto `CallCounters` que só existe quando alguma chave está ativada. Contadores distribuídos evitam que threads
  que contam ao mesmo tempo escrevam na mesma linha de cache.
- **Exportado como dois contadores, sem histograma:** os módulos de métricas leem os adders na coleta.
  `r4c.<policy>.calls` conta as chamadas (um `FunctionCounter`, um observable counter do OpenTelemetry) de toda
  instância com qualquer uma das chaves, e com `recordLatency` `r4c.<policy>.calls.duration` soma sua duração em
  segundos; a média é a taxa de um sobre a taxa do outro. Um `FunctionTimer` com `recordLatency` foi o primeiro plano,
  mas teria posto as contagens das instâncias com e sem ela em duas séries do Prometheus (`r4c_retry_calls_total` e
  `r4c_retry_calls_seconds_count`), e o OpenTelemetry não pode dar a um nome dois tipos de instrumento. Percentis
  precisariam de buckets, que podem ser adicionados depois sem mudar nada disto.
- **O relógio:** só com `recordLatency`, lido uma vez no início e uma vez no fim de cada chamada, no relógio do
  registry (um `ManualClock` nos testes). O breaker o lê no início só quando a detecção de chamadas lentas ou
  `recordLatency` precisam. Os objetos de deadline assíncronos do timeout guardam o início só então, numa subclasse,
  para não crescer quando está desativada.

### Código gerado :id=call-metrics-generated

O breaker e o timeout veem cada chamada por métodos que o código gerado já chama, então código gerado por um processador
anterior também recebe as contagens. Um retry síncrono que tem sucesso não chama o core: o loop retorna. O processador
1.4.0 adiciona `RetryPolicy.onSuccess(attempts, start)` antes do retorno, e passa o início para `pause` e
`onClassifierFailure`, para que uma espera interrompida e uma falha do classifier sejam contadas. Isso sobe o nível do
código gerado para 3 (`Abi`, `ReactorAbi`). Com código de um processador anterior, um retry síncrono conta suas falhas e
nenhum sucesso: a documentação diz para recompilar com o processador 1.4.0. Retries assíncronos vivem no core e contam
tudo com qualquer código gerado.

### Custo :id=call-metrics-cost

- **Desativado:** uma verificação de `null` num campo `final` por chamada, em cada uma das três políticas. Sem
  alocação, sem leitura do relógio.
- **`recordCalls`:** uma soma distribuída por chamada e política; sem alocação depois que cada adder criou suas
  células.
- **`recordLatency`:** duas leituras do relógio a mais e uma segunda soma distribuída. A primeira medição num notebook
  mostrou que as leituras do relógio custam muito mais que as somas, e mais ainda com quatro threads: daí as duas
  chaves. Os números estão em [benchmarks](benchmarks.md#call-metrics).
- **Medido antes do merge:** JMH com uma e quatro threads, antes e depois, com as chaves desativadas e ativadas
  (`CallStatsBenchmark`), e o allocation gate inalterado com elas desativadas.

### Passos :id=call-metrics-steps

1. Este design; as chaves, a contagem no core, o `onSuccess` do processador, testes e números de JMH.
2. Os exportadores de Micrometer e OpenTelemetry, `contract/metrics.txt` e a documentação: a FAQ, a página de migração
   e os guias de métricas.

## Métricas de tentativas (1.4.0) :id=attempt-metrics

Status: **aprovado** pelo responsável em 2026-12-16 (R2-METRICS-2 no [plano](plan-1.0.md)): as tentativas do retry
contadas por número e resultado, e cronometradas, por instância, ao lado das contagens de chamadas
([acima](#call-metrics)). As tentativas do hedge ficam para a 1.5.

### O que é contado :id=attempt-metrics-outcomes

| Métrica (Micrometer, OpenTelemetry) | Tipo | Tags |
|---|---|---|
| `r4c.retry.attempts` | contador (`{attempt}`) | `name`, `attempt` = `1` \| `2` \| `3` \| `4+`, `outcome` = `success` \| `failure` \| `rejected` |
| `r4c.retry.attempts.duration` | contador, segundos | `name`, `attempt`, `outcome` |

- **Uma contagem por tentativa que rodou**, no seu fim: uma chamada que tem sucesso na terceira tentativa conta a
  tentativa `1` `failure`, a `2` `failure` e a `3` `success`.
- **`rejected`** é uma tentativa que terminou com uma `CallRejectedException`: um circuit breaker, bulkhead, rate
  limiter ou adaptive limit interno a recusou, ou um [prazo](guides/deadlines.md) já tinha passado. Ela não passou tempo
  no método protegido. Toda outra falha é `failure`, assim como um resultado que o classifier rejeitou e um classifier
  que lança.
- **A tag `attempt`** vai até `maxAttempts`, e as tentativas 4 e posteriores compartilham `4+`, então um retry tem no
  máximo doze séries por métrica, seja qual for seu `maxAttempts`.
- **A duração de uma tentativa** é só a tentativa, sem a espera antes da próxima. A duração das contagens de chamadas
  ([acima](#call-metrics-outcomes)) cobre as tentativas e as esperas.
- **Um retry desativado** conta sua única tentativa como tentativa `1`.
- **Uma tentativa assíncrona cancelada** não é contada, como as chamadas canceladas não são.
- **A tentativa de um método `Flux`** cobre seu stream até o primeiro elemento, quando o retry se compromete com ele.

### Como ativar :id=attempt-metrics-switch

- **Uma chave por retry,** `recordAttempts`, `false` por padrão: `defaults.retry.recordAttempts`,
  `instances.<name>.retry.recordAttempts`, uma configuração nomeada, ou `RetryConfig.Builder.recordAttempts(true)`. Não
  há atributo de anotação, como para `recordCalls`.
- **Sozinha ela conta** e não lê nenhum relógio. **Com `recordLatency`** também cronometra cada tentativa; a última
  tentativa compartilha a leitura do relógio do fim da chamada, e cada tentativa seguida de um retry custa mais duas: seu
  fim, e o início da próxima, depois da espera.
- **As chaves são independentes:** `recordLatency` liga as contagens de chamadas (como `recordCalls` faz) mas não as
  tentativas, e `recordAttempts` não liga nenhuma contagem de chamadas.
- **No código:** `RetryHandle.attemptStats()` retorna um `AttemptStats` (`attempts()`, `outcomes()`,
  `count(attempt, outcome)`, `timed()`, `totalNanos(attempt, outcome)`), ou `null` quando a chave está desativada.
- **Os exportadores a seguem**, sem um interruptor próprio: uma instância com `recordAttempts` exporta
  `r4c.retry.attempts`, com uma série por tentativa e resultado desde o início; as séries `.duration` só com
  `recordLatency` também.

### Por que somas, não um histograma :id=attempt-metrics-sums

O Polly informa a duração de cada tentativa como um histograma (`resilience.polly.strategy.attempt.duration`, com o
número da tentativa e se ela foi tratada). Aqui, como para as contagens de chamadas, uma contagem e uma duração total por
série: a média de uma tentativa é a taxa de uma sobre a taxa da outra, e as contagens respondem à pergunta que o plano
faz (alguma terceira tentativa chega a começar?) sem buckets. Um histograma por tentativa e resultado multiplicaria as
doze séries pelos seus buckets, e registrar nele custa mais que uma soma distribuída a cada tentativa. Buckets podem ser
adicionados depois, sob uma chave própria, sem mudar estas métricas.

### Código gerado :id=attempt-metrics-generated

O loop de um retry síncrono está no código gerado, então ele precisa dizer quando cada tentativa começou: o processador
1.4.0 mantém um `r4c$attemptStart` ao lado de `r4c$start`, o define a partir do valor que `pause(delay, attempts, start)`
agora retorna, e o passa para `onSuccess`, `onFailure`, `onFailedResult` e `onClassifierFailure` (três sobrecargas
novas; os métodos da 1.4 que não recebiam o início da tentativa foram mudados no lugar, já que nenhuma versão publicada
os tem). Um início `0` significa "não registrar": os métodos que código gerado mais antigo chama o passam, então um retry
síncrono gerado antes da 1.4.0 não conta tentativas, em vez de contar suas falhas sem seus sucessos. O nível do código
gerado continua 3 (`Abi`): isto sai na mesma versão que as contagens de chamadas. Retries assíncronos, métodos `Mono` e
`Flux` (que passam por `executeAsync`) e `Pipeline` têm seus loops no core e contam tentativas com qualquer código
gerado.

### Como é guardado e quanto custa :id=attempt-metrics-cost

- **Um `LongAdder` por rótulo de tentativa e resultado** (e um segundo para os nanossegundos com `recordLatency`), num
  objeto que só existe com a chave ativada. Os contadores de chamadas e os de tentativas ficam atrás de um só campo,
  então um retry com todas as chaves desativadas ainda paga uma única verificação de `null` por chamada.
- **Desativado:** nada além dessa verificação. O estado por chamada do retry assíncrono mantém seu tamanho: só com
  tentativas cronometradas ele usa uma subclasse que guarda o início da tentativa.
- **Ativado:** uma soma distribuída por tentativa, e com `recordLatency` duas leituras do relógio por tentativa seguida
  de um retry. Sem alocação numa chamada síncrona ([medido](benchmarks.md#attempt-metrics)).

## Half-open automático (1.4.0) :id=auto-half-open

Status: **aprovado** pelo dono em 2026-12-05: uma chave de configuração e um setter do builder, sem atributo de
anotação por enquanto: dá para adicionar um depois sem quebrar nada, enquanto um publicado não poderia ser removido
dentro da 1.x ([roadmap](roadmap.md#auto-half-open)). Feito em #213.

- **A chave:** `autoHalfOpen`, `false` por padrão, por instância como todas as outras
  (`defaults.circuitBreaker.autoHalfOpen`, `instances.<name>.circuitBreaker.autoHalfOpen`), e
  `CircuitBreakerConfig.Builder.autoHalfOpen(true)`. Ela inicia trabalho em segundo plano, que uma aplicação pode
  querer em produção e não nos testes: uma chave, não um valor fixado na compilação.
- **Uma tarefa por abertura, no timer de atrasos.** Cada transição para open, de qualquer estado, agenda uma tarefa com
  `PolicyEnvironment.later`: o scheduled executor compartilhado que já roda os backoffs do retry, ou o `Ticker` do
  registro. O primeiro plano era uma faixa do `TimeoutTimer`, mas a thread dele acorda a cada `duration / 16` (entre
  1 e 50 ms) enquanto a faixa for alcançável, ou seja, durante toda a vida do breaker; aberturas são raras, e uma
  tarefa exata para cada uma não custa nada entre elas.
- **O mesmo compare-and-set.** A tarefa move a fase aberta para a qual foi agendada com `transition(open, halfOpen)`,
  como faz uma chamada. Exatamente uma vence; uma chamada que perde encontra a fase half-open e testa. As fases são
  comparadas por identidade, então uma tarefa cuja abertura acabou (reset, forçado a abrir, desabilitado ou aberto de
  novo) não faz nada, e nunca encurta uma abertura posterior.
- **Os testes começam com a primeira chamada.** A fase half-open da tarefa fica *em espera*: a primeira chamada a
  troca, por compare-and-set e sem evento, por uma fase iniciada da mesma geração, para que `maxWaitInHalfOpen` conte
  a partir do primeiro teste. Contar a partir da tarefa abriria o breaker de novo, e rejeitaria a chamada, na primeira
  chamada depois de um período sem tráfego mais longo que `maxWaitInHalfOpen`.
- **Referência fraca.** A tarefa guarda o breaker com uma `WeakReference`, e a fase aberta, que não aponta para o
  breaker. Um breaker descartado enquanto aberto é coletado; a tarefa dele dispara depois de `waitInOpen`, não faz
  nada, e nada fica na fila.
- **Eventos.** `StateTransition(OPEN, HALF_OPEN)` é publicado na thread da tarefa: uma nova virtual thread com o class
  loader da thread que abriu o breaker, ou a thread que avança um ticker manual. A abertura é publicada antes de a
  tarefa dela ser agendada, então uma espera de zero não pode publicar half-open primeiro.
- **Custo:** nada no caminho de cada chamada: `acquire` e `onSuccess` não mudam, e o caminho half-open lê um campo
  `final` a mais. Com a chave ligada, uma tarefa e três objetos pequenos por abertura.
- **Testes:** as ordens da tarefa e de uma chamada, reproduzidas num ticker que roda as tarefas quando mandado, com um
  seam para uma chamada que leu a fase aberta antes de a tarefa movê-la; as mesmas corridas no jcstress
  (`CircuitBreakerAutoHalfOpenStress`); um breaker coletado enquanto aberto; e o timer real de ponta a ponta. Cada
  teste de corrida passou por uma checagem de mutação.

## Espera crescente no estado open (1.4.0) :id=open-backoff

Status: **aprovado** pelo dono em 2026-12-05: atributos da anotação e chaves de configuração, um multiplicador de `1`
e sem limite por padrão ([roadmap](roadmap.md#open-backoff)). Feito em #214.

- **Dois valores,** como `multiplier` e `maxDelay` do retry: `waitInOpenMultiplier` (finito, no mínimo 1, `1` por
  padrão: a espera fixa de antes) e `maxWaitInOpen` (`0` por padrão: sem limite; senão, não menor que `waitInOpen`).
  Os dois são atributos de `@CircuitBreaker`, chaves de configuração e setters do builder, como `waitInOpen`. O
  processador valida o multiplicador ([R4C-ATR-004](errors.md#r4c-atr-004)); o builder valida os dois.
- **Quando a espera cresce.** Abrir a partir de closed espera `waitInOpen`. Abrir de novo a partir de half-open, porque
  os testes falharam ou demoraram mais que `maxWaitInHalfOpen`, espera a espera anterior vezes o multiplicador, com
  limite. Fechar, e `reset()`, a esquecem. Sem limite, uma espera que transbordaria fica em `Long.MAX_VALUE`
  nanossegundos.
- **Sem jitter.** Muitas instâncias que abrem juntas testam juntas, como hoje; jitter pode ser adicionado depois.
- **Onde fica:** cada fase aberta carrega a própria espera, e a fase half-open seguinte a passa adiante, então o
  estado continua sendo uma fase imutável trocada por compare-and-set: nenhum campo a mais para manter consistente.
  `autoHalfOpen` agenda sua tarefa com a espera da fase aberta.
- **Custo:** nada por chamada. Um breaker aberto compara com a espera da sua fase em vez da do breaker, e abrir a
  partir de closed foi para um método próprio, então o `record` de cada chamada ficou menor.
- **Testes:** o teste de modelo agora sorteia um multiplicador e um limite, e seu modelo dá a cada abertura a espera
  documentada (`wait grew`, `wait capped` e `wait back to waitInOpen` precisam aparecer); testes unitários da
  sequência, `reset`, um half-open que expirou, o transbordamento e a validação; os atributos do processador; jcstress
  do breaker de novo; cada teste passou por uma checagem de mutação nos lugares que carregam a espera.

## Manifesto dos métodos protegidos (1.4.0) :id=manifest

Status: **aprovado** pelo dono em 2026-12-06: desligado por padrão ([roadmap](roadmap.md#manifest)). Feito em #216.

- **Desligado por padrão,** ligado com `-Ar4c.manifest=true`. Um arquivo que ninguém pediu é ruído no jar, e seu uso
  principal, revisar mudanças de policies, exige de qualquer forma que o usuário o commite.
- **Escrito pelo filer na saída de classes,** `META-INF/resilience4cata/manifest/<tipo>.json`, um por tipo protegido,
  com o tipo como único elemento de origem. O processador continua isolating, e a compilação incremental do Gradle
  apaga o manifesto de um tipo removido. Um diretório escolhido pelo usuário foi considerado: escrito fora do filer, o
  Gradle não o rastreia nem o restaura do build cache, e num daemon do Gradle o diretório de trabalho do compilador não
  é o do projeto. Em vez disso, o [guia](guides/configuration.md#manifest) copia os manifestos para o repositório com o
  `Sync` do Gradle ou o `copy-resources` do Maven.
- **O que contém:** os métodos protegidos na ordem de declaração, suas policies da mais externa para a mais interna, e
  só os atributos escritos nas anotações, já combinados, na ordem em que a anotação os declara, um por linha. Valores
  como foram escritos (`"200ms"`), classes pelo nome apagado e constantes de enum pelo nome. Os valores padrão ficam
  de fora: senão uma mudança de padrão reescreveria todos os manifestos, e o diff não mostraria mais o que alguém
  mudou. A configuração externa não aparece; `locked` mostra onde ela não pode mudar um valor.
- **Contrato:** `format` é `1` em toda a 1.x, e `contract/manifest.txt` lista os caminhos, seus tipos JSON e os
  valores de `kind` (o `ContractTest` do processador).
- **Custo:** nenhum em execução, porque nada o lê; o código gerado é o mesmo com ou sem a opção.
- **Testes:** manifestos exatos para cada policy, `@PolicyOrder`, a combinação de atributos de classe, método e
  bundle, um tipo aninhado, e a opção ausente, `false` ou inválida ([R4C-APT-008](errors.md#r4c-apt-008)). O fuzz test
  do processador compila com a opção e verifica que cada manifesto é JSON válido, nomeia sua classe gerada e só lista
  policies que essa classe tem (verificado com mutações). O ECJ escreve os mesmos manifestos que o javac.

## Orçamentos de tempo (1.4.0) :id=time-budgets

Status: **aprovado** pelo dono em 2026-12-06, com a verificação estrita em tempo de compilação
([roadmap](roadmap.md#time-budgets)). Feito em #218.

- **`@TimeBudget("3s")`** num método, num tipo ou num bundle, lido como `@PolicyOrder`: o do método vence o do tipo.
  Num tipo, vale só para os métodos protegidos. Não tem chave de configuração: declara um requisito, e os valores
  configurados são o que ele verifica.
- **O pior caso** é acumulado do método para fora sobre `model.layers()`, então `@PolicyOrder` conta: o método não tem
  limite; um timeout limita tudo o que está dentro dele; um bulkhead ou um rate limiter soma seu `maxWait`; um circuit
  breaker ou um adaptive limit não soma nada; um retry soma `maxAttempts` tentativas e as esperas de backoff entre
  elas antes do jitter, limitado a `maxDuration` mais uma tentativa; um hedge soma `(maxAttempts - 1) × delay`. Uma
  camada desabilitada não soma nada. Somas que estouram não têm limite.
- **Uma classe faz a aritmética,** `dev.resilience4cata.generated.WorstCase` no core, e o retry espera os atrasos que
  essa mesma classe calcula. O processador depende do core para isso (só no processor path), então as duas
  verificações não podem discordar.
- **Em tempo de compilação é estrito:** os valores das anotações, com os padrões embutidos para o resto. Uma config
  nomeada ou a configuração externa podem definir outros valores, que o processador não vê; um orçamento que só vale
  com eles não é um que o código declara. Acima do orçamento é [R4C-BUD-001](errors.md#r4c-bud-001), sem limite é
  [R4C-BUD-002](errors.md#r4c-bud-002), um `Flux` é [R4C-BUD-003](errors.md#r4c-bud-003): seu timeout recomeça a
  cada elemento.
- **Na criação,** o construtor gerado chama `WorstCase.check` com as policies do método, depois de construí-las, e
  falha com [R4C-REG-010](errors.md#r4c-reg-010). Fica no core e não no módulo de configuração porque os valores
  também podem vir do builder do registry. Nada é acrescentado a uma chamada. O nível 3 do código gerado, o nível da
  1.4.0, já cobre a nova chamada.
- **Não contados,** e isso é dito: o tempo do próprio fallback, o atraso do timer do timeout (no máximo cerca de dois
  ticks) e o código síncrono que ignora a interrupção.
- **Manifesto:** `worstCase` para todo método (`null` quando não tem limite), `timeBudget` para um método que tem um.
  Campos novos, `format` continua `1`.
- **Testes:** os erros do processador e suas mensagens, casos de tipo, bundle, classe e `@PolicyOrder`; a aritmética
  camada por camada no core; código gerado num `ManualClock` sobre 400 retries e timeouts aleatórios, nunca mais longo
  que o pior caso e igual a ele quando nada encurta as esperas (verificado com mutações); a verificação na criação; e
  o fuzz test do processador, que acrescenta orçamentos a métodos com timeout, três casos inválidos, e compara o
  manifesto com a verificação gerada (verificado com mutações).

## Histórico de eventos (1.4.0) :id=event-history

O Resilience4j mantém um buffer de eventos recentes por instância e o serve pelos endpoints do Actuator, ligado por
padrão. O resilience4cata só publica eventos quando alguém escuta ([o que os eventos custam](guides/observability.md#cost)),
então um histórico sempre ligado faria toda rejeição, retry e fallback alocar. Por isso `EventHistory` é um listener
comum, e as integrações só o registram quando um tamanho de buffer é definido.

- **Os eventos são guardados como publicados**, records e suas falhas, não como strings: converter no caminho da
  chamada custaria mais que guardar. `toMap` converte quando alguém lê, com um branch por tipo de record e sem
  reflection, então funciona numa native image. O preço é memória: uma falha guardada mantém o seu stack trace, o que
  todo guia diz.
- **Um anel por id de instância**, criado no seu primeiro evento com `computeIfAbsent`, então uma instância barulhenta
  não empurra para fora os eventos de uma quieta. Um anel é um `AtomicReferenceArray` e um contador: um escritor pega
  um slot com `getAndIncrement` e guarda o seu evento com uma escrita release. Nenhum lock, nenhuma alocação além do
  próprio evento, e dois escritores nunca compartilham um slot até o anel dar a volta.
- **As leituras são best effort.** Um leitor copia os slots e os ordena por `nanoTime`; um evento escrito durante a
  cópia pode faltar, e um slot sobrescrito pode mostrar um evento mais novo. Isso basta para uma página que mostra o
  que aconteceu recentemente, e nunca bloqueia uma chamada. O jcstress verifica os primeiros eventos de um anel, uma
  sobrescrita e uma leitura durante uma escrita (`EventHistoryStress`).
- **As integrações verificam que o registry chama o histórico.** Uma aplicação pode construir o seu próprio registry, ao
  qual a integração não consegue adicionar um listener: o endpoint (e o Quarkus na inicialização) registra um aviso
  quando o registry em uso não o chama, via `ResilienceRegistry.hasListener`, `@Internal`.
- **Nenhuma hora do dia é guardada.** Os eventos carregam o `nanoTime` do relógio do registry; a hora é calculada na
  leitura, então um relógio manual a move nos testes.
- **Um endpoint separado, `resilience4cataevents`,** e não um novo caminho de `resilience4cata`: ele só existe com um
  histórico, e o seu JSON tem o seu próprio contrato (`contract/event-json.txt`). O Quarkus também não tem endpoint
  HTTP para o snapshot, então os seus eventos são uma página do Dev UI.

## Prazos (1.4.0) :id=deadlines

Status: **aprovado** pelo responsável em 2026-12-14 ([roadmap](roadmap.md#deadlines)), em dois pull requests: a
API `Deadline` (#293), e depois um prazo declarado no método, `@Timeout(total = ...)` (R2-POLICY-1, #294).

- **`Deadline` no core**, um momento no seu próprio relógio: `after(Duration)` sobre `System.nanoTime()`,
  `after(Duration, Ticker)` para um `ManualClock`. Ele é aberto com um callback, `run(Runnable)` ou `call(Task)` (cujo
  tipo de exceção é um parâmetro, para que o `IOException` de um filtro passe), nunca com um `AutoCloseable` que uma
  virtual thread poderia deixar aberto. É a forma de `ScopedValue.where(...).run(...)`, preview no Java 21, então uma
  versão major posterior pode passar para ele sem mudar a API. Aninhados, vale o que vence primeiro; prazos em relógios
  diferentes são comparados pelo tempo que resta a cada um.
- **Viaja num thread-local** (`dev.resilience4cata.internal.Deadlines`, não exportado), e nas chamadas assíncronas
  dentro do contexto que as políticas já capturam na thread de quem chama ([`CallContext`](#context-design)),
  restaurado em volta do trabalho na thread nova e devolvido depois (um relógio manual roda esse trabalho na thread
  que o avança). Não precisa de um `ContextPropagator`. Um contexto sem propagador nem prazo continua sendo só o class
  loader, então uma chamada não aloca nada a mais.
- **Não custa nada até ser usado.** As políticas chamam `Deadlines.current()`, que lê um campo estático e retorna
  `null` sem tocar o thread-local enquanto nenhuma thread jamais instalou um prazo. O campo é simples: uma thread que
  instala um prazo o escreve antes, na sua própria ordem de programa, e as políticas leem só o thread-local da thread
  em que rodam, então nenhuma escrita de outra thread precisa ficar visível e não há corrida para testar com jcstress.
  Ele nunca é limpo. Um interruptor no registro era a alternativa: nada a pagar sem ele, mas um prazo aberto com ele
  desligado seria ignorado sem aviso.
- **Quem o respeita:** o timeout (o menor entre o seu valor e o tempo que resta; sem tempo,
  `DeadlineExceededException` antes de empilhar ou chamar qualquer coisa), o retry (nenhuma tentativa se a espera
  esgotaria o tempo que resta: `Reason.DEADLINE`, a última falha relançada), o hedge (nenhum hedge depois que passou:
  `SkipReason.DEADLINE`), o rate limiter e o bulkhead (`maxWait` limitado pelo tempo que resta, só quando uma chamada
  esperaria). Um retry ou hedge assíncrono decide com o prazo do contexto capturado da chamada, nunca com o
  thread-local da thread que completou uma tentativa.
- **Nenhuma mudança no código gerado, nenhum nível novo.** Tudo está em métodos do core que o código gerado dos níveis
  1 a 3 já chama. O retry não rejeita uma chamada no começo: o código gerado chama `start()` fora do `try` cujo
  `catch` roda um fallback fundido, então uma rejeição ali pularia o fallback. Quem rejeita é o timeout de dentro, e o
  retry então desiste pelo prazo.
- **`DeadlineExceededException`** entra na hierarquia selada `CallRejectedException`, pré-alocada por timeout e sem
  stack trace, e o breaker nunca a registra, como as rejeições dos limites locais. Um timeout que o prazo cortou
  continua sendo uma `CallTimeoutException`, com `cutByDeadline()` e o tempo que teve como `timeout()`: as políticas
  em volta o tratam como qualquer timeout, o que o guia diz.
- **O fallback roda com o prazo de quem chama**, então uma chamada protegida que ele faz depois do prazo falha na
  hora: quem chama também está esperando esse tempo. O guia diz isso.
- **`@Timeout(total = ...)`** abre um prazo de `total` em volta de cada chamada, no código gerado e no `Pipeline`:
  dentro do fallback e fora de qualquer outra camada, `TimeoutPolicy.openTotal()` e `closeTotal(...)` num `finally`
  (`executeTotalAsync` para um stage). Num método assim o fallback deixa de estar fundido no retry, de modo que uma
  chamada cujo prazo de quem chama já passou é rejeitada ali e ainda chega ao fallback, o que o primeiro pull request
  não conseguia com um fallback fundido. O fallback roda com o prazo de quem chama: o prazo que ele abriu guarda o de
  fora, que o `Pipeline` síncrono e o fallback assíncrono restauram. Com `total` escrito e `value` não, `value` é
  `total`. Um método sem `total` é gerado exatamente como antes. `total` também é uma chave de configuração, lida pela
  política: muda o valor de um total declarado; onde o código gerado não abre um,
  o registro faz a instância falhar ao ser criada com [R4C-REG-011](errors.md#r4c-reg-011), também por
  configurações nomeadas compartilhadas, então nada é verificado por chamada (um `Pipeline` o aplica como está). O pior caso de um
  orçamento de tempo fica limitado por `total`. Não em métodos `Mono` e `Flux` ([R4C-ASY-005](errors.md#r4c-asy-005)).
  O nível do código gerado continua em 3: a 1.4.0 é a primeira versão com o nível 3, então todo core que o executa tem
  `openTotal`.
- **Ainda não:** `Mono` e `Flux` (o contexto do Reactor é o lugar deles), o timeout de streaming de um
  `Flux`, e um evento para uma chamada rejeitada pelo prazo (ainda sem tipo de `r4c.calls.rejected` para ela).
- **Testes:** as linhas do tempo do guia sobre um `ManualClock` através de código gerado, síncronas e assíncronas; um
  retry numa virtual thread nova que vê o prazo de quem chama; cada política sobre os timers de produção; o contexto
  levado com e sem propagador; o contrato de métricas lista os dois motivos novos.

## Questões em aberto :id=open-questions

Nenhuma em aberto. Novas questões são adicionadas aqui.

## Documentos de pesquisa :id=research-documents

| # | Documento | Tema |
|---|---|---|
| 01 | [Panorama](research/01-landscape.md) | Resilience4j em profundidade, concorrentes, oportunidades |
| 02 | [Mecanismos de anotação](research/02-annotation-mechanisms.md) | APT vs proxies vs ByteBuddy vs agentes, com o nosso próprio benchmark JMH |
| 03 | [Detalhes internos de desempenho](research/03-performance-internals.md) | Algoritmos e design lock-free por policy, metodologia de benchmark |
| 04 | [API e configuração](research/04-api-and-configuration.md) | Níveis de recursos, anotações, modelo de configuração |
| 05 | [Arquitetura do projeto](research/05-project-architecture.md) | Módulos, Gradle, JPMS, ferramentas, documentação, versionamento |

**Sobre as evidências.** Cada documento de pesquisa marca suas afirmações: verificada no código-fonte ou na documentação, medida, ou inferida. O documento 04 foi escrito a partir de conhecimento prévio, sem consultar fontes online. Suas referências, especialmente os nomes das anotações do SmallRye e a ordem de execução do MicroProfile, devem ser verificadas antes de se confiar nelas. Afirmações de desempenho sobre o resilience4cata só valem quando medidas; as medições estão em [benchmarks](benchmarks.md).
