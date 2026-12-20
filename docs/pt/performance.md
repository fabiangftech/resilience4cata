# Desempenho

Quanto o resilience4cata custa por chamada, medido contra o Resilience4j 2.4.0 com configuração equivalente, e como reproduzir isso.

Baixo overhead é a razão de o resilience4cata existir: o processador de anotações gera código em linha reta para cada método, então uma chamada bem-sucedida passa por algumas leituras de campo e, na maioria das políticas, sem alocação, sem lock e sem leitura de relógio. Esta página resume as medições; [Benchmarks em detalhe](benchmarks.md) tem cada execução, sua configuração e como cada número foi obtido.

## O que é medido, e com que equidade :id=method

- **JMH 1.37**, 3 forks × 5 × 1 s de aquecimento e 5 × 1 s de medição, com `-prof gc` para os bytes alocados por chamada. JMH puro, sem plugin do Gradle.
- **Configuração equivalente nas duas bibliotecas**: mesmas tentativas, atrasos, tamanhos de janela, limiares e limites; sem listeners de eventos; as falhas são exceções pré-alocadas e sem stack trace, para que nenhuma das bibliotecas pague por criá-las. As exceções de rejeição do Resilience4j recebem `writableStackTraceEnabled(false)`.
- **Os ajustes feitos por equidade estão documentados** no Javadoc de cada benchmark. O principal: o Resilience4j 2.4.0 chama `Thread.sleep` entre as tentativas mesmo com atraso zero, então a comparação de retry usa uma variante sem esse sleep (`resilience4jRetryOnceNoSleep`), que é o melhor caso do Resilience4j.
- **Diferenças de comportamento que os números incluem**: o breaker do Resilience4j sempre mede o tempo das chamadas (o resilience4cata só quando `slowCallDuration` está definido); o `TimeLimiter` do Resilience4j precisa de um `Future`, então uma chamada síncrona tem que ir para outra thread (o resilience4cata aplica o timeout na thread de quem chama).
- **Duas máquinas, nunca misturadas**: uma AWS `c7g.xlarge` (4 núcleos Graviton3, sem SMT, clock fixo, Amazon Corretto 21) e um laptop Apple M1 (JDK 21) para rodadas anteriores. Números de máquinas diferentes não são comparáveis.
- Um benchmark com um único método decorado é o melhor caso do Resilience4j: o JIT vê um único tipo em cada ponto de chamada. Aplicações reais têm muitos.
- **Tempo médio por chamada, em loop fechado** (JMH `AverageTime`): cada thread chama de novo assim que a última chamada retorna. Isso esconde as caudas: sob contenção o rate limiter estaciona as threads que perdem uma corrida, e com quatro threads saturando um limiter entre 0.1 % e 1 % das chamadas esperam 110 µs ou mais (o do Resilience4j: 910 µs no p99.9). O bulkhead não tem essa cauda. Percentis: [benchmarks](benchmarks.md#percentiles).
- **Só ARM até agora**: Graviton3 e Apple M1. x86-64 ainda não foi medido; lá os atômicos são barreiras completas e o relógio é barato, então a ordem de alguns resultados pode ser diferente.

## Resultados principais :id=headline

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 21, contra Resilience4j 2.4.0, nanossegundos e bytes alocados por chamada, o código da 1.4.0, todas as linhas de uma única execução: [1.4.0 contra Resilience4j (2026-12-07)](benchmarks.md#release-1-4), exceto as linhas do rate limiter, medidas de novo depois da correção em [o rate limiter sob contenção (2026-12-07)](benchmarks.md#rate-limiter-clock-first). O breaker do Resilience4j no modo `SYNCHRONIZED`, o mais rápido nestas execuções.

| Cenário | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Retry, a primeira tentativa tem sucesso | 1 | **1.3 ns**, 0 B | 22.9 ns, 0 B |
| Retry, falha uma vez e depois tem sucesso (Resilience4j sem seu `sleep(0)`) | 1 | **6.7 ns**, 0 B | 62.7 ns, 16 B |
| Circuit breaker, toda chamada tem sucesso | 1 | **1.9 ns**, 0 B | 90.5 ns, 0 B |
| Circuit breaker, toda chamada tem sucesso | 4 | **1.9 ns**, 0 B | 841 ns, 2 B |
| Circuit breaker, uma chamada em 1 000 falha | 4 | **10.8 ns**, 0 B | 992 ns, 18 B |
| Circuit breaker, uma chamada em 100 falha | 4 | **71.7 ns**, 0 B | 1052 ns, 26 B |
| Circuit breaker, uma chamada em dez falha | 4 | **239 ns**, 0 B | 881 ns, 2 B |
| Rate limiter, permissões livres | 4 | **184 ns**, 0 B | 268 ns, 40 B |
| Rate limiter, esgotado (toda chamada rejeitada) | 4 | **68.1 ns**, 0 B | 1623 ns, 497 B |
| Bulkhead, vagas livres | 1 | **17.3 ns**, 0 B | 20.0 ns, 0 B |
| Bulkhead, vagas livres | 4 | **194 ns**, 0 B | 379 ns, 0 B |
| Bulkhead, cheio (toda chamada rejeitada) | 1 | **2.3 ns**, 0 B | 136 ns, 416 B |
| Timeout, chamada síncrona que termina a tempo (Resilience4j: `TimeLimiter` + executor) | 1 | **22.6 ns**, 0 B | 8463 ns, 176 B |
| Timeout async, stage ainda pendente | 1 | **155 ns**, 176 B | 602 ns, 239 B |
| Timeout async, stage ainda pendente | 4 | **461 ns**, 192 B | 1586 ns, 234 B |

Lendo a tabela com honestidade:

- **Os 1.9 ns do circuit breaker valem enquanto sua janela não tem nenhuma falha.** Nesse caso uma chamada só lê um campo. Quando as últimas `windowSize` chamadas incluem uma falha ou uma chamada lenta, cada chamada escreve o cursor compartilhado da janela. Com quatro threads isso custa 10.8 ns a 0.1 % de falhas, 71.7 ns a 1 % e 239 ns a 10 %, contra cerca de 1 000 ns do Resilience4j em qualquer taxa: 92×, 15× e 3.7× em vez de 440× ([taxas de falha realistas](benchmarks.md#failure-rates)).
- **O Resilience4j faz trabalho por chamada que o resilience4cata não faz**: seu retry conta cada chamada em suas métricas embutidas (contadores `LongAdder`), e seu breaker sempre mede o tempo das chamadas. O resilience4cata não mantém nenhum contador por chamada fora da janela do breaker ([por que não há métricas de sucesso](faq.md#success-metrics)).
- **O bulkhead com vagas livres em uma thread era um empate** (20.5 contra 20.4 ns, ambos um atômico para pegar e outro para devolver) até que a vaga passou a ser devolvida com um add volatile, que mediu mais rápido que um só com release no Graviton3: 17.3 ns.
- **Caminhos com contenção custam centenas de nanossegundos nas duas bibliotecas.** O caso misto do breaker com quatro threads (239 ns) é dominado por um único cursor de janela compartilhado que cada chamada avança; o bulkhead e o rate limiter com quatro threads pagam por um contador compartilhado, e o rate limiter estaciona as threads que perdem uma corrida nele.
- **O timeout síncrono é a política síncrona mais cara** (22.6 ns em uma thread). A comparação do Resilience4j não é equivalente: seu `TimeLimiter` entrega a chamada a outra thread, que é onde vai a maior parte dos seus 8.5 µs.
- **Chamadas async alocam nas duas bibliotecas**: cada camada devolve um novo future. Os caminhos async do resilience4cata não são livres de alocação; só os síncronos são.
- **O rate limiter lê o relógio uma vez por chamada admitida**, nas duas bibliotecas, e o resilience4cata duas vezes por rejeição; essa leitura é a maior parte do seu custo (no Apple Silicon, `System.nanoTime()` sozinho custa cerca de 21 ns em uma thread e 163 ns com quatro; veja [Rate limiter, 1 e 4 threads](benchmarks.md#rate-limiter-1-and-4-threads-2026-10-24)).

### Classifiers, Pipeline e classes anotadas :id=more

> [!MEASURED]
> Mesma máquina e rodada que acima ([conclusão do MVP](benchmarks.md#mvp-completion-classifier-pipeline-events-testkit-2026-10-24-aws-graviton3), [classes anotadas](benchmarks.md#annotated-classes-generics-config-overrides-ticker-bulkhead-2026-10-24-aws-graviton3)), toda chamada tem sucesso, 0 B do lado do resilience4cata.

| Cenário | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Circuit breaker + classifier de resultado | 1 | **2.4 ns** | 102 ns, 24 B (`recordResult`) |
| Circuit breaker + classifier de resultado | 4 | **2.4 ns** | 902 ns, 18 B |
| Retry + circuit breaker + classifier | 1 | **2.7 ns** | 148 ns, 104 B |
| Retry + circuit breaker, código gerado | 1 | **2.3 ns** | 175 ns, 288 B |
| Retry + circuit breaker, `Pipeline` programático | 1 | **2.9 ns** | (mesma pilha Resilience4j) |
| Retry, classe anotada (subclasse) vs wrapper de interface | 1 | 1.0 vs 1.2 ns | — |

- Um `Pipeline` cujo único ponto de chamada `call.call()` já viu outros cinco pipelines mediu **7.9 ns** em vez de 2.9 ns: com muitos pipelines em uma aplicação esse ponto de chamada fica megamórfico. O código gerado tem um ponto de chamada por método e não paga isso.

### Métodos Mono e Flux (Project Reactor) :id=reactor

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 21, contra os operadores do resilience4j-reactor 2.4.0 com a mesma configuração, toda chamada tem sucesso. De [1.4.0 contra Resilience4j (2026-12-07)](benchmarks.md#release-1-4).

Métodos `Mono`, com o valor já disponível na assinatura, salvo indicação:

| Cenário | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Circuit breaker | 1 | **106 ns**, 176 B | 244 ns, 248 B |
| Circuit breaker | 4 | **107 ns**, 176 B | 1399 ns, 234 B |
| Retry, a primeira tentativa tem sucesso | 1 | **112 ns**, 176 B | 726 ns, 1000 B |
| Timeout | 1 | **105 ns**, 176 B | 3154 ns, 1344 B |
| Timeout, o valor chega depois | 1 | **442 ns**, 488 B | 3746 ns, 1800 B |
| Bulkhead | 1 | **124 ns**, 176 B | 158 ns, 200 B |
| Retry + breaker + timeout + bulkhead | 1 | **172 ns**, 280 B | 4339 ns, 2624 B |

Métodos `Flux`, um stream inteiro de dez elementos, salvo indicação:

| Cenário | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Circuit breaker | 1 | **188 ns**, 264 B | 272 ns, 216 B |
| Circuit breaker | 4 | **186 ns**, 272 B | 1356 ns, 218 B |
| Retry, a primeira tentativa tem sucesso | 1 | **227 ns**, 288 B | 1199 ns, 1024 B |
| Timeout (reiniciado a cada elemento) | 1 | **669 ns**, 360 B | 28988 ns, 3964 B |
| Timeout, mil elementos | 1 | **45 µs**, 360 B | 2656 µs, 241594 B |
| Retry + breaker + timeout + bulkhead | 1 | **704 ns**, 408 B | 31692 ns, 5104 B |

- Assinar sem nenhuma política custa 52 ns e 88 B para um `Mono.just`, 56 ns e 96 B para dez elementos, nesta máquina; todas as linhas o incluem.
- O caso mais próximo: um rate limiter em volta de um `Flux` em uma thread (228 vs 233 ns). Com quatro threads, o rate limiter em volta de um `Flux` mediu 977 contra 869 ns antes da [correção](benchmarks.md#rate-limiter-clock-first) e não foi medido de novo; em volta de um `Mono`, 398 contra 689 ns depois dela. Um timeout de `Flux` custa cerca de 45 ns por elemento, sem timer por elemento; o do Resilience4j agenda um por elemento. Métodos reativos alocam, como todo caminho async; o gate de alocação acompanha seus bytes.

### Muitos serviços em uma aplicação :id=many-services

> [!MEASURED]
> Apple M1, JDK 21, quatro serviços sem relação entre si, cada um com seu próprio retry, uma chamada a cada um por operação. De [Retry, quatro serviços](benchmarks.md#retry-four-services-2026-10-23).

| Por chamada | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|
| Overhead, a primeira tentativa tem sucesso | **0.6 ns**, 0 B | 21.3 ns, 80 B |
| Overhead, falha uma vez e depois tem sucesso | **9.4 ns**, 0 B | 273 ns, 16 B (sem seu `sleep(0)`) |

Com quatro suppliers decorados compartilhando o ponto de chamada do Resilience4j, seu caminho de sucesso começa a alocar 80 B por chamada; as classes geradas do resilience4cata têm cada uma seu próprio ponto de chamada e continuam em 0 B.

### Num serviço HTTP :id=http-service

> [!MEASURED]
> AWS Graviton3, JDK 21, 14 serviços (Java puro, Spring Boot, Micronaut e Quarkus; sem resiliência, com resilience4cata, com Resilience4j 2.4.0 e com a do próprio framework) chamando um stub através de um retry, um circuit breaker, um timeout e um bulkhead, 2 000 requisições por segundo a partir do k6, duas execuções. De [Teste de carga HTTP](benchmarks.md#http-load-test).

Onde uma requisição custa 2,4 ms e de 220 a 320 µs de CPU, os nanossegundos das políticas não aparecem: com resilience4cata a mediana, o p99 e a CPU por requisição ficam dentro do ruído entre execuções do mesmo serviço sem resiliência, e a alocação sobe no máximo 1 200 bytes por requisição. O que aparece é como uma integração chega à chamada: as integrações do Resilience4j para Spring Boot e Micronaut a rodam num future próprio para o seu time limiter, e custam de 0,06 a 0,16 ms a mais de CPU por requisição que o serviço sem resiliência. A API core do Resilience4j, em Java puro e no Quarkus, fica dentro do ruído do resilience4cata em CPU. A maior taxa sustentável (de 12 000 a 22 000 requisições por segundo com 4 núcleos) não separa os serviços além do seu ruído.

| Spring Boot, stub saudável | p99, execução A | CPU por requisição, execução A / B | Alocado, execução A / B |
|---|---:|---:|---:|
| Sem resiliência | 2.59 ms | 0.274 / 0.315 ms | 55.4 / 57.9 MB/s |
| resilience4cata | 2.57 ms | 0.263 / 0.275 ms | 57.8 / 57.5 MB/s |
| Resilience4j, `@TimeLimiter` sobre um future | 2.84 ms | 0.438 / 0.374 ms | 73.0 / 69.9 MB/s |

> [!MEASURED]
> As mesmas máquinas e serviços, sem o downstream: o método protegido é uma busca em memória, ou o stub responde sem latência adicional, a uma taxa fixa abaixo do limite do serviço mais lento, com quatro células executadas duas vezes. De [A chamada protegida barata](benchmarks.md#http-cheap-call).

Quando a chamada protegida é barata, uma requisição custa de 0.04 a 0.06 ms de CPU, e a diferença aparece, embora não do lado do resilience4cata: os serviços com resilience4cata ficam entre −0.005 e +0.003 ms de CPU por requisição do serviço sem resiliência, mais ou menos o ruído entre duas células do mesmo serviço (0.001 a 0.003 ms), enquanto o Resilience4j custa de 0.023 a 0.065 ms a mais (+54 a +103 %) em todos os frameworks, com um p99 maior em três dos quatro. A causa mais provável, que esta execução não isolou, é como o Resilience4j aplica um timeout, um future noutra thread por chamada, mais do que os nanossegundos das políticas. Só `spring-r4j` sustentou uma taxa menor (30 000 requisições por segundo, contra o limite do gerador de carga, cerca de 45 600, nos outros). Com o stub a 0 ms o cliente HTTP leva a CPU de volta a 0.20 a 0.34 ms por requisição, e o Resilience4j custa cerca de 5 % a mais em Java puro, de 0.04 a 0.09 ms a mais no Micronaut e no Spring Boot, e o mesmo no Quarkus.

| Sem downstream, CPU por requisição | Java puro | Spring Boot | Micronaut | Quarkus |
|---|---:|---:|---:|---:|
| Sem resiliência | 0.050 ms | 0.063 ms | 0.040 ms | 0.041 ms |
| resilience4cata | 0.051 / 0.052 ms | 0.061 / 0.058 ms | 0.041 ms | 0.044 ms |
| Resilience4j | 0.077 ms | 0.128 / 0.126 ms | 0.077 ms | 0.064 ms |

## O gate de alocação zero :id=allocation-gate

A alocação é verificada em cada pull request. `./gradlew :benchmark:allocationCheck` executa os benchmarks listados em `benchmark/allocation-budgets.properties` com `-prof gc` e falha se algum alocar seu orçamento + 1 B por chamada. **Todo caminho síncrono de sucesso e de rejeição tem orçamento de 0 B**: retry, circuit breaker (janelas por contagem e por tempo, aberto), rate limiter, bulkhead, timeout, classifiers, código gerado e `Pipeline` (também com uma lambda que captura). Os caminhos async têm orçamentos para seus futures (48 B para um retry, 24 B para outra política cujo stage já está concluído). Uma exceção que o gate não vê: a primeira chamada com timeout em uma thread nova registra essa thread no watchdog do timeout, cerca de 270 B, o que importa com uma virtual thread nova por requisição ([um timeout por virtual thread nova](benchmarks.md#review-fixes)). Detalhes em [Gate de alocação](benchmarks.md#allocation-gate).

Os eventos só alocam quando alguém escuta: um tipo de evento sem listeners custa uma verificação de null no caminho de falha ou de rejeição, o que mediu 0.3 ns em um bulkhead cheio.

## O contrato de desempenho :id=contract

As metas que o projeto se impõe, e como cada uma é verificada:

| Meta | Como é verificada |
|---|---|
| **0 B/op** no caminho de sucesso de cada política e de uma pilha completa (a primeira chamada com timeout de uma thread: cerca de 270 B, uma vez) | JMH `-prof gc` no CI: `./gradlew :benchmark:allocationCheck` reprova um pull request se um benchmark listado chega ao seu orçamento + 1 B/op (0 para todo caminho síncrono; valores medidos para os futures async) |
| Sem locks e sem `synchronized` nos hot paths | revisão de código, cenários JMH de contenção |
| Código gerado monomórfico e em linha reta por método; sem cadeias de lambdas compartilhadas | JMH com um perfil de JIT poluído, `-XX:+PrintInlining` |
| Nenhuma leitura de relógio em um caminho de sucesso, a menos que uma funcionalidade precise (rate limiting, detecção de chamadas lentas, janelas de tempo, a latência do adaptive limit, o `maxDuration` de um retry); cada uma dessas políticas lê o relógio ela mesma, então uma pilha delas o lê mais de uma vez | revisão de código |
| Exceções de rejeição pré-alocadas e sem stack trace; eventos alocados só se alguém escuta | cenários JMH de rejeição (breaker aberto, bulkhead cheio, rate limiter esgotado), controlados em 0 B/op no CI |
| Estruturas lock-free corretas | jcstress, no CI em x86 e ARM depois de cada push para main e todas as noites, e semanalmente em seu modo padrão mais longo em ARM |
| Comparação publicada e reproduzível com o Resilience4j 2.4.0 | o módulo `benchmark`, com configuração equivalente do Resilience4j e notas de equidade ([Benchmarks em detalhe](benchmarks.md)) |

A maioria das chamadas reais é limitada por I/O (milissegundos), então o objetivo é um overhead perto de zero que se mantenha com muitas threads, não só velocidade bruta.

## O que o torna barato :id=why

- **Código gerado, por método, em linha reta**: sem lambda decoradora compartilhada, então o JIT faz inline de cada ponto de chamada com um único tipo receptor.
- **Nada alocado no sucesso**, e as rejeições lançam uma única exceção pré-alocada e sem stack trace por instância.
- **Sem locks** em nenhum caminho de chamada, e atômicos escolhidos por medição: um compare-and-set com acquire em vez de uma barreira completa para pegar uma vaga levou o bulkhead livre de 23.2 a 9.3 ns no Apple M1 ([Bulkhead, 1 e 4 threads](benchmarks.md#bulkhead-1-and-4-threads-2026-10-23)), enquanto devolvê-la com um add volatile mediu mais rápido que um add só com release no Graviton3 ([contadores com release](benchmarks.md#release-counters)).
- **Nenhuma escrita compartilhada enquanto tudo está saudável**: um breaker cuja janela só tem sucessos rápidos é verificado com uma leitura por chamada.
- **Nenhuma leitura de relógio** a menos que uma funcionalidade precise (detecção de chamadas lentas, janelas de tempo, rate limiting, a latência do adaptive limit, o `maxDuration` de um retry). Os timeouts usam uma thread watchdog compartilhada em vez de ler o relógio a cada chamada.

## Reproduza :id=reproduce

A partir de um clone do repositório (JDK 17 ou posterior para executar o Gradle; ele usa um toolchain Java 21):

```bash
./gradlew :benchmark:jmh -Pjmh="RetryBenchmark -prof gc"                 # one benchmark class
./gradlew :benchmark:jmh -Pjmh="CircuitBreakerBenchmark -t 4 -prof gc"   # four threads
./gradlew :benchmark:jmh -PjmhJdk=25                                     # every benchmark on another JDK
./gradlew :benchmark:allocationCheck                                     # the allocation gate
```

Os resultados são escritos em `benchmark/build/jmh/results.json`. Os fontes estão em `benchmark/src/main/java/dev/resilience4cata/benchmark/`, cada um com sua contraparte Resilience4j e os ajustes feitos por equidade no seu Javadoc. Meça em uma máquina ociosa, com vários forks, e compare apenas números da mesma máquina.
