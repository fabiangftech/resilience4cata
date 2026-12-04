# Roadmap: o que o Resilience4j tem :id=roadmap

O que o Resilience4j oferece e o resilience4cata não, o que decidimos para cada item e a ordem do trabalho. A
[página de migração](migrate/from-resilience4j.md#when) aponta para cá. Ela também planeja o que o Resilience4j não
consegue fazer, porque decide tudo em tempo de execução: verificações sobre o conjunto de policies de um método em
tempo de compilação ([além do Resilience4j](#beyond)).

Cada decisão é uma proposta até que seu pull request comece: o dono a confirma ou a muda ali. Um item construído é
marcado como feito aqui, e no [plano](plan-1.0.md#after-10), no pull request que o constrói, com seu número.

## As regras que todo item segue :id=rules

- **Compatível dentro da 1.x.** Só adições: novos atributos, chaves de configuração, métricas e módulos. Os padrões não
  mudam, então uma aplicação se comporta igual depois de uma atualização até optar pelo recurso
  ([compatibilidade](reference/compatibility.md)).
- **O hot path fica como está quando um recurso está desligado.** Nenhuma alocação no sucesso, nenhum lock, nenhuma
  leitura de relógio de que o recurso não precise. Um item que mexe em uma policy traz números de JMH antes e depois,
  com uma e quatro threads, e passa no gate de alocação.
- **Medido, não prometido.** Nenhum item afirma um custo ou uma velocidade até ser medido
  ([benchmarks](benchmarks.md)).
- **Documentado e testado como o resto:** todos os idiomas, snippets que compilam e rodam, uma linha na
  [referência de configuração](reference/configuration.md) para cada novo atributo.

## Resumo :id=summary

| Resilience4j | resilience4cata hoje | Decisão |
|---|---|---|
| Decorators do Feign (`resilience4j-feign`) | `Resilient.of` envolve o cliente Feign | Coberto ([Feign](guides/http-calls.md#feign)) |
| `TimeLimiter` para qualquer future | `Pipeline` com `timeout(...)` e `executeAsync` | Coberto ([Pipeline](guides/pipeline.md)) |
| O `initialState` de um breaker | `enabled = false`, ou `forceOpen()` / `disable()` do handle na inicialização | Coberto ([handle](policies/circuit-breaker.md#handle)) |
| Spring Boot 3 | `resilience4cata-spring-boot3` (1.3.0) | Coberto ([Spring Boot 3](guides/spring.md#spring-boot-3)) |
| Métricas de sucesso e de latência para cada chamada | Não contadas | [Fase 1](#phase-1): opt-in |
| Propagadores de contexto (`ContextPropagator`) | `ContextPropagator` no registry (1.4.0) | Coberto ([métodos assíncronos](guides/async.md#context)) |
| Decorators de Retrofit e Vert.x | `Resilient.of` envolve o cliente | Coberto ([Retrofit](guides/http-calls.md#retrofit), [Vert.x](guides/http-calls.md#vertx)) |
| Open → half-open automático | Half-open na próxima chamada | [Fase 2](#phase-2): opt-in |
| `waitIntervalFunctionInOpenState` | Um `waitInOpen` fixo | [Fase 2](#phase-2) |
| Endpoints de eventos (`/actuator/circuitbreakerevents`, …) | Eventos só por listeners | [Fase 2](#phase-2): opt-in |
| Hedge de chamadas bloqueantes | Um erro de compilação (`R4C-HDG-001`) | [Sob demanda](#on-request) |
| Um atraso de hedge a partir da latência medida | Um `delay` fixo | [Sob demanda](#on-request) |
| Operadores de RxJava 2 e 3 | Erro de compilação para seus tipos | [Sob demanda](#on-request) |
| CDI (Jakarta EE, Helidon, Open Liberty) | Só Quarkus | [Sob demanda](#on-request) |
| Implementação do Spring Cloud CircuitBreaker | Nenhuma | [Sob demanda](#on-request) |
| Bulkhead justo, `drainPermissionsOnResult`, `transitionOnResult` | Nenhum | [Sob demanda](#on-request) |
| Bulkhead com pool de threads | Bulkhead de semáforo em virtual threads | [Não planejado](#not-planned) |
| Cache (`resilience4j-cache`) | Nenhum | [Não planejado](#not-planned) |
| Mudar a configuração em tempo de execução | Resolvida uma vez | [Não planejado](#not-planned) |
| Coroutines Kotlin e `Flow` | Nenhum | [Não planejado](#not-planned) |
| AspectJ, Java anterior à 21 | Nenhum | [Não planejado](#not-planned) |

Fora do Resilience4j:

| Recurso | Decisão |
|---|---|
| Um manifesto de cada método protegido, escrito em tempo de compilação | [Fase 2](#manifest) |
| Orçamentos de tempo verificados em tempo de compilação e na inicialização | [Fase 2](#time-budgets) |
| Um deadline que passa para as chamadas protegidas aninhadas | [Fase 3](#deadlines) |

## Fase 1: o que quem migra sente falta primeiro (1.4.0) :id=phase-1

### Métricas de chamadas e de latência, opt-in :id=call-metrics

O Resilience4j conta cada chamada por resultado e mede seu tempo; os dashboards construídos sobre ele precisam dessas
séries. O resilience4cata conta só o que dá errado, porque um contador em cada chamada é uma escrita em memória
compartilhada no hot path ([por quê](faq.md#success-metrics)).

- **O quê:** um opt-in por instância (uma chave de configuração, e um switch no Micrometer e no OpenTelemetry) que
  conta as chamadas por resultado (sucesso, falha, rejeitada) e registra sua duração.
- **Como:** desligado por padrão, custa um branch em um campo `final`. Ligado, os sucessos vão para um contador
  distribuído em faixas por instância, e o relógio é lido uma vez no início e uma vez no fim, só para as instâncias
  que medem o tempo das chamadas.
- **Pronto quando:** JMH com e sem ele, uma e quatro threads, antes e depois; o gate de alocação inalterado com ele
  desligado; novas linhas em `contract/metrics.txt`; o FAQ e a página de migração dizem como ligá-lo.

### Contexto para inícios assíncronos :id=context

**Feito** em #204, #205 e #207, para a 1.4.0: [métodos assíncronos](guides/async.md#context).

Retries assíncronos com atraso, hedges, esperas do rate limiter e chamadas enfileiradas no bulkhead começam em uma nova
virtual thread, sem os `ThreadLocal`s nem o MDC do chamador ([métodos assíncronos](guides/async.md)). O Resilience4j
tem `ContextPropagator`s para o seu bulkhead com pool de threads e o seu hedge.

- **O quê:** um propagador registrado no builder do registry: ele captura um valor na thread do chamador, o restaura
  em volta da tentativa na nova thread e o limpa depois.
- **Como:** no `core`, sem dependência. Sem propagador nada é capturado, então o custo é uma verificação. Uma ponte
  `micrometer` para a biblioteca context-propagation do Micrometer levaria o MDC, o tracing e tudo o mais que essa
  biblioteca conhece, sem um propagador por valor.
- **Pronto quando:** testes determinísticos para cada caminho que inicia uma virtual thread (retry, hedge, rate
  limiter, bulkhead), incluindo uma chamada cancelada, e uma seção de guia com um exemplo de MDC.

### Retrofit e Vert.x :id=retrofit-vertx

**Feito** em #208: [Retrofit](guides/http-calls.md#retrofit) e [Vert.x](guides/http-calls.md#vertx), cada um com um tipo de retorno que não funciona e o porquê.

Ambos são clientes de interface ou tipos de future que a integração existente talvez já cubra, como foi o caso do
Feign em #199.

- **Retrofit:** envolver com `Resilient.of` um cliente cujos métodos retornam `CompletableFuture`. Um método que
  retorna o `Call` do Retrofit seria protegido só enquanto constrói o `Call`, então o guia tem de dizer quais tipos de
  retorno funcionam.
- **Vert.x:** um `Future` se converte com `toCompletionStage()`; verificar as policies sobre ele, e se o event loop
  precisa de algo.
- **Pronto quando:** testes em `examples` contra um servidor HTTP real, e uma seção no
  [guia de chamadas HTTP](guides/http-calls.md) para cada um, ou um motivo escrito de por que um deles não funciona.

## Fase 2: o breaker e os endpoints (1.5.0) :id=phase-2

### Transição automática para half-open :id=auto-half-open

Hoje a primeira chamada depois de `waitInOpen` move um breaker aberto para half-open, e um snapshot tirado antes dessa
chamada diz `OPEN` ([comportamento](migrate/from-resilience4j.md#half-open)). Dashboards e health checks então mostram
um breaker aberto muito depois de ele poder ter se recuperado.

- **O quê:** um atributo, desligado por padrão, que move o breaker para half-open quando `waitInOpen` termina, sem
  nenhuma chamada.
- **Como:** uma tarefa no timer já existente da biblioteca para cada transição para open, não uma por chamada; a
  transição continua sendo o mesmo compare-and-set de hoje, então o timer e uma chamada não podem ganhar os dois.
- **Pronto quando:** a corrida entre o timer e uma chamada é testada de forma determinística e com jcstress, e o
  breaker aberto que é coletado não deixa nenhuma tarefa de timer para trás.

### Espera crescente no estado open :id=open-backoff

O Resilience4j pode alongar o estado open cada vez que o breaker abre de novo (`waitIntervalFunctionInOpenState`).

- **O quê:** `waitInOpenMultiplier` e `maxWaitInOpen`, como o `multiplier` e o `maxDelay` do retry. A espera volta a
  `waitInOpen` quando o breaker fecha.
- **Pronto quando:** testes de modelo sobre uma sequência de aberturas, e os novos atributos na referência de
  configuração.

### Endpoints de histórico de eventos :id=event-endpoints

Os endpoints do Actuator do Resilience4j listam eventos recentes (`/actuator/circuitbreakerevents`, `retryevents`, …).

- **O quê:** um buffer opt-in dos últimos eventos de cada instância, limitado, mostrado pelos endpoints do Spring Boot,
  do Micronaut e do Quarkus que já listam as instâncias.
- **Como:** o buffer é um listener: os eventos só são criados quando alguém escuta, então essa configuração é a única
  coisa que os faz alocar. Desligado por padrão.
- **Pronto quando:** os arquivos de contrato dos endpoints têm os novos caminhos, e os guias dizem quanto custa
  ligá-lo.

## Além do Resilience4j :id=beyond

O processador de anotações vê todas as policies de um método, sua ordem e seus valores antes de o código rodar. O
Resilience4j configura cada policy separadamente, em tempo de execução, então não consegue somá-las. Estes itens
aproveitam isso.

### Um manifesto dos métodos protegidos (fase 2, 1.5.0) :id=manifest

- **O quê:** o processador escreve um recurso JSON para cada tipo protegido: cada método, suas policies na sua ordem
  e os valores dos atributos das anotações.
- **Por quê:** um pull request que sobe um retry de 3 tentativas para 5 aparece num arquivo que dá para revisar, sem
  ler o código gerado; ferramentas e endpoints podem listar as policies sem rodar a aplicação.
- **Como:** escrito pelo processador junto das classes geradas, então não custa nada em tempo de execução. Seu
  formato entra no [contrato](reference/compatibility.md): dentro da 1.x só se acrescentam campos.
- **Pronto quando:** os testes do processador comparam o manifesto de cada combinação de anotações, e uma seção de um
  guia o mostra.

### Orçamentos de tempo (fase 2, 1.5.0) :id=time-budgets

Um retry de 4 tentativas com um timeout de 2 segundos e backoff exponencial pode levar muito mais do que quem chama
espera, e nada avisa até a produção. Os valores das policies bastam para calcular o máximo que uma chamada pode levar.

- **O quê:** o processador calcula o pior caso de cada método a partir das suas policies: as tentativas, as esperas
  de backoff mais longas (limitadas por `maxDelay` e `maxDuration`), os hedges, as esperas do rate limiter e do
  bulkhead, e o timeout de cada tentativa. Um método sem timeout não tem limite, e é isso que a verificação informa.
  Uma anotação (por exemplo `@Budget("3s")`) num método, ou no seu tipo, declara quanto uma chamada pode levar; um
  pior caso acima disso é um erro de compilação com seu próprio código `R4C-`, que mostra a soma termo a termo.
- **Na inicialização:** a configuração externa pode mudar os valores, então a mesma soma é verificada quando a
  instância é criada, com um erro `R4C-CFG`.
- **Como:** o processador e o runtime compartilham a aritmética; nada é acrescentado a uma chamada. O manifesto traz
  o pior caso de cada método.
- **Pronto quando:** a soma é testada contra os testes de modelo das policies (uma execução com `ManualClock` nunca a
  ultrapassa), com um teste de fuzzing sobre combinações de atributos, uma seção em [erros](errors.md) para cada
  código novo, e o atributo na referência de configuração.

### Deadlines entre chamadas (fase 3, 1.6.0) :id=deadlines

Hoje um método protegido que chama outro lhe dá todo o seu próprio orçamento.

- **O quê:** uma chamada com orçamento inicia um deadline, e uma chamada protegida dentro dela recebe só o que resta:
  um retry não começa uma tentativa que não pode terminar a tempo, e um timeout usa o menor entre o seu valor e o
  tempo que resta.
- **Como:** transportado como o [contexto para inícios assíncronos](#context), então as tentativas assíncronas o
  mantêm. Lê o relógio nas chamadas que têm deadline, então precisa ser medido no hot path antes e depois, e não custa
  nada sem um.
- **Pronto quando:** testes determinísticos de chamadas aninhadas, síncronas e assíncronas, com um `ManualClock`,
  números de JMH com e sem deadline, e um guia que mostra como passar um deadline que chega num cabeçalho da
  requisição.

## Sob demanda :id=on-request

Construídos quando um usuário pede um deles com um caso de uso, já que cada um adiciona API ou um módulo a manter por
toda a linha 1.x.

- **Hedge de chamadas bloqueantes.** As tentativas 2 em diante precisam de uma thread própria e de uma forma de parar
  de esperar pelas perdedoras; hoje um método síncrono com `@Hedge` é [`R4C-HDG-001`](errors.md#r4c-hdg-001).
- **Um atraso de hedge a partir da latência medida**, como um percentil das chamadas recentes. Precisa antes da medição
  de tempo das [métricas de chamadas](#call-metrics).
- **RxJava 3**, como um módulo `resilience4cata-rxjava3` construído como o `resilience4cata-reactor`. O RxJava 2 não
  é mais mantido.
- **CDI**, como uma extensão portável para runtimes Jakarta EE. O Quarkus é coberto pela sua própria extensão de tempo
  de build.
- **Uma implementação do Spring Cloud CircuitBreaker**, para que código escrito contra o `CircuitBreakerFactory` do
  Spring Cloud (e o switch de circuit breaker do Spring Cloud OpenFeign) use o breaker do resilience4cata. Hoje esse
  switch deve ficar desligado ([OpenFeign](guides/spring.md#openfeign)).
- **Pequenas opções de policy:** uma espera justa no bulkhead para chamadores síncronos, `drainPermissionsOnResult` no
  rate limiter, um resultado que move o breaker para um estado (`transitionOnResult`).

## Não planejado :id=not-planned

- **Mudar a configuração em tempo de execução.** A configuração é resolvida uma vez e mantida em campos `final` no hot
  path; uma mudança significa um restart ([design](design.md)).
- **Bulkhead com pool de threads.** Sua função é limitar as threads de plataforma que o trabalho bloqueante ocupa. Aqui
  o trabalho assíncrono começa em virtual threads, e `@Bulkhead` em um método que retorna um `CompletableFuture`
  limita as chamadas e enfileira o resto ([bulkhead assíncrono](policies/bulkhead.md#async)). Trabalho que precisa
  rodar em um pool próprio ainda pode ser submetido a esse executor dentro do método protegido.
- **Cache.** Cache é uma preocupação à parte, com bibliotecas maduras (Caffeine, JCache, os caches dos frameworks);
  coloque o cache na frente da chamada protegida.
- **Coroutines Kotlin e `Flow`.** O annotation processor é um processador Java, que fontes Kotlin só alcançam por meio
  do kapt, e o build não tem Kotlin por regra. Código Kotlin pode usar interfaces envolvidas e `Pipeline` para chamadas
  que não suspendem.
- **AspectJ e Java anterior à 21.** A biblioteca existe para dispensar a tecelagem, e suas policies assíncronas iniciam
  virtual threads.
