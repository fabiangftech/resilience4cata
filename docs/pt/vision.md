# Rumo ao 2.0 e ao 3.0: um compilador de policies de resiliência :id=vision

O resilience4cata nasceu como uma biblioteca de resiliência sem proxies: um processador de anotações escreve o código
que um framework construiria em tempo de execução. Como o processador vê todas as policies de um método antes de o
código rodar, ele pode fazer mais que uma biblioteca: verificar as policies, explicar o que elas somam e ligar cada uma
ao que se observa em produção. Esta página planeja essa direção nas duas próximas versões major.

O [roadmap](roadmap.md) cobre o que o Resilience4j tem e o trabalho da linha 1.x; esta página cobre o que vem depois.
Cada decisão é uma proposta até que seu pull request comece: o dono a confirma ou a muda ali. Uma tarefa construída é
marcada como feita aqui, com o número do seu pull request. As verificações são ordenadas pela evidência de que evitam
incidentes reais ([fontes](#sources)).

## A ideia :id=idea

Um método protegido passa por seis passos: **declarar → validar → planejar → gerar → provar → observar**. A maioria
existe hoje, mas o plano fica dentro do processador e a telemetria não sabe dele.

| Passo | Hoje (1.4.0) | Estado |
|---|---|---|
| Declarar | Anotações de policies, [bundles](guides/bundles.md), `@PolicyOrder`; uma expectativa, [`@TimeBudget`](policies/README.md#time-budget) | Publicado; o tempo é a única expectativa que se pode declarar |
| Validar | Erros `R4C-*` em tempo de compilação ([códigos de erro](errors.md)) | Publicado |
| Planejar | A ordem das camadas, o pior caso de um [orçamento de tempo](policies/README.md#time-budget), o [manifesto](guides/configuration.md#manifest) | Opt-in: os atributos escritos e o pior caso |
| Gerar | Código linear por método, `<Type>$Resilient` | Publicado |
| Provar | O `testkit` e seu `ManualClock` ([testes](guides/testing.md)) | Publicado; cenários sobre código gerado só existem nos testes deste repositório |
| Observar | Métricas do [Micrometer](guides/micrometer.md) e do [OpenTelemetry](guides/opentelemetry.md) | Sem ligação com o plano |

Ser mais que uma biblioteca significa fazer do **plano compilado o produto**: algo que um time lê, compara entre
versões, analisa e confronta com o que roda. Nenhuma outra biblioteca ou proxy publica um plano assim a partir do
código: o handler de resiliência HTTP do .NET verifica na inicialização que seus timeouts e a janela do seu breaker são
coerentes, e os service meshes limitam os retries com orçamentos em tempo de execução sem analisá-los antes. O runtime
do `core` fica, como o motor que executa o plano.

Um time declara duas coisas: o que aplica, as policies, e o que espera delas, um **contrato**: quanto a operação pode
levar, quantas chamadas pode enviar ao serviço por trás, quantas podem rodar ao mesmo tempo e se é seguro repeti-la.
`@TimeBudget` é a primeira cláusula desse contrato, e o compilador já a verifica contra as policies. O contrato é a
ferramenta do arquiteto: um limite revisado num pull request e mantido por cada build.

## As regras :id=rules

- **Versões major de verdade, iniciadas por condições e não por data.** 2.0 e 3.0 são majors no sentido da
  [compatibilidade](reference/compatibility.md): cada uma pode quebrar o que a linha anterior mantinha. Uma quebra é
  listada na seção da sua versão, abaixo, antes de o trabalho começar, e vem com um guia de migração. Uma major só
  começa quando [suas condições](#gate-2) são cumpridas, e não é feita sem uma quebra que a exija.
- **Primeiro opt-in, padrão na major.** O que uma major liga por padrão sai antes como opt-in numa versão minor da
  linha anterior (marcado `@Experimental` enquanto se estabiliza), para ser usado antes de virar o padrão.
- **Primeiro a evidência.** As verificações são construídas na ordem da evidência de que evitam incidentes, e cada
  achado é informado como uma nota: um build só falha por um achado quando o projeto pede, como faz um contrato.
- **O caminho quente continua igual.** Sem alocação no sucesso, sem lock, sem leitura de relógio que a funcionalidade
  não precise, e números de JMH antes e depois de qualquer mudança numa policy. A análise acontece na compilação e na
  criação de uma instância, nunca numa chamada.
- **Verificado, não sintetizado.** O time escolhe as policies e seus números; o compilador os verifica contra o
  contrato e deriva só o que decorre dele por aritmética, impresso no plano como se estivesse escrito. Nunca escolhe um
  número que precise de dados que não tem: a latência, a taxa de erro ou a capacidade do serviço por trás.
- **A adaptação fica dentro do plano.** Em tempo de execução, uma policy pode baixar um limite e devolvê-lo até o teto
  do contrato, ou abrir mão de trabalho que o plano permite, como uma tentativa que não consegue terminar antes do
  deadline, mas nunca passa do pior caso do plano. Cada uma dessas decisões é um evento e uma métrica, e pode ser
  observada antes de ser aplicada.
- **Medido, não prometido.** Nenhum custo ou velocidade é afirmado antes de ser medido ([benchmarks](benchmarks.md)).
- **A biblioteca termina na telemetria.** Ela emite métricas; dashboards e alertas são do Grafana e afins.
- **O que um processador de anotações vê.** Um processador que roda no javac e no ecj, como este é testado, vê
  assinaturas, não corpos de métodos, e não consegue listar os recursos das suas dependências. Qual método protegido
  chama qual é descoberto então em tempo de execução, nunca na compilação.

## 1.x: o motor de execução :id=line-1

Feito: as oito policies, sync, async e Reactor ([policies](policies/README.md)); sua semântica fixada por testes (o que
é uma tentativa, o que é repetido, um timeout por tentativa ou em volta do retry, o que é cancelado, o que um breaker
registra); bundles e `@PolicyOrder` (1.3.0); orçamentos de tempo e o manifesto (1.4.0).

O que resta para a 1.x, compatível com ela. As tarefas do 2.0 e do 3.0 também saem aqui primeiro, como opt-in: a coluna
*Sai* diz quando.

| ID | Tarefa | Feita quando |
|---|---|---|
| R1-TEST-1 | A documentação diz o que os testes provam: cancelar uma chamada async chega ao delegado (`design.md`), o número da camada do timeout e o timeout em volta de todo o retry (`policies/timeout.md`) | As páginas batem com os testes, em todos os idiomas |
| R1-TEST-2 | Um teste roda a mesma operação com falha com o breaker dentro e fora do retry | Registra três falhas dentro, uma fora |
| R2-METRICS-1 | O teste de aceitação nos dois módulos de métricas: uma operação falha duas vezes e tem sucesso na terceira tentativa | Uma chamada lógica, três tentativas e um sucesso podem ser lidos nas métricas |
| R2-METRICS-2 | As tentativas são uma métrica própria, adicionada ao lado das métricas existentes: a duração de cada tentativa com seu número, separada da chamada lógica, como o Polly as informa (o OpenTelemetry não tem convenção para isso além de `http.request.resend_count` no HTTP). O código gerado antes da 1.4.0 não informa tentativas | O teste de aceitação lê três tentativas sem fórmula; nenhuma métrica muda |
| R2-METRICS-3 | O contrato de métricas lista cada transição e cada motivo pelo qual um retry ou um hedge desiste | `contract/metrics.txt` os tem |
| R2-POLICY-1 | Um timeout por tentativa e um limite para a operação inteira no mesmo método, pelos [deadlines](roadmap.md#deadlines) planejados para a 1.5.0; uma tentativa que não consegue terminar antes do deadline não começa | Testes com um `ManualClock`, e o pior caso do orçamento de tempo o conhece |
| R2-POLICY-2 | `Pipeline` aceita uma ordem, como `@PolicyOrder` | `Pipeline` e o código gerado se comportam igual em qualquer ordem |
| R2-COMPILER-1 | Cada erro de compilação diz como corrigi-lo, ou aponta para sua seção na referência de erros | Um teste verifica cada código |
| R2-COMPILER-2 | **Notas.** O processador informa como nota, não como erro, um achado que o projeto não pediu para impor; hoje ele só informa erros. Uma opção, com o nome que seu pull request decidir, transforma as notas em erros | Um teste mostra uma nota com a qual o build passa, e a opção fazendo-o falhar |
| R2-CONTRACT-1 | **O contrato.** `@ResilienceContract(maxLatency, maxAttempts, maxConcurrency, sideEffects)` diz o que um método espera das suas policies. É verificado contra elas na compilação, com os valores escritos e os padrões, e de novo na criação de uma instância, com a sua configuração resolvida, como os orçamentos de tempo ([R4C-REG-010](errors.md#r4c-reg-010)). `@TimeBudget` fica como sua forma curta para `maxLatency`. `maxAttempts` conta as tentativas que podem começar: as do retry ou do hedge do método, menos quando o seu deadline as corta (R2-POLICY-1); `maxConcurrency` só é cumprido por um bulkhead ou um adaptive limit que não seja maior. Quebrar uma cláusula faz o build falhar: o time pediu isso | Testes: três tentativas quebram `maxAttempts = 2` mesmo quando o tempo cabe; um `config` com nome que sobe as tentativas falha na criação da instância |
| R2-CONTRACT-2 | **Efeitos colaterais.** `sideEffects` é `NONE`, `IDEMPOTENT`, `NON_IDEMPOTENT` ou, por padrão, `UNKNOWN`, como o `idempotency_level` do protobuf. Um retry ou um hedge num método `NON_IDEMPOTENT` faz o build falhar; um retry num método cujo contrato o deixa `UNKNOWN` recebe uma nota (R2-COMPILER-2). Um hedge já declara o seu método idempotente | Um hedge num método `NON_IDEMPOTENT` falha; um retry num `UNKNOWN` passa com uma nota |

## 2.0: o plano como produto :id=line-2

O plano deixa de ser um JSON opt-in e passa a ser o contrato entre o código, o build e a telemetria. Há dois planos: o
que o compilador escreve, com o que as anotações dizem, e o que uma instância tem depois de resolvida sua configuração,
que só existe em tempo de execução.

| ID | Tarefa | Sai | Feita quando |
|---|---|---|---|
| R2-PLAN-1 | **O plano compilado**, escrito para cada tipo protegido: a ordem efetiva, os valores escritos, o pior caso, o contrato e a margem de cada cláusula, a chave de cada policy (seu tipo e sua chave no registro) e se a configuração ainda pode mudar cada policy (um `config` com nome, chaves de configuração). Sem valores padrão: um padrão que muda reescreveria todos os planos numa atualização ([design](design.md#manifest)) | 1.x opt-in, 2.0 padrão | O formato do plano é documentado e verificado por um teste de contrato |
| R2-PLAN-2 | **Uma verificação do plano** para qualquer build: uma asserção do `testkit` compara os planos de um projeto com uma base guardada no repositório e nomeia cada mudança ("`search`: pior caso 3.6s → 7.2s"). Como ela encontra os planos é decidido no seu pull request, já que listar recursos num class path não é portável | 1.x opt-in, sobre o manifesto atual | Uma mudança de policy não chega a uma versão sem aparecer no seu pull request |
| R2-PLAN-3 | **O plano resolvido**: os valores que uma instância tem depois de criada, tirados do seu snapshot, legíveis pelo registro e pelos endpoints, ao lado do plano compilado | 1.x opt-in | Um teste mostra nos dois planos um valor configurado diferente da anotação |
| R2-METRICS-4 | A tag `name` de cada métrica é uma chave do registro que está no plano, ligada por tipo e chave | 1.x | Um teste junta as métricas de um exemplo em execução ao seu plano |

O que o 2.0 quebra, a única mudança incompatível com a 1.x:

- O manifesto passa a ser o plano compilado: escrito por padrão, ainda em JSON, com um `format` novo.
  `-Ar4c.manifest=false` continua a desligá-lo, e o guia de migração lista o que muda entre os formatos 1 e 2.

O que o 2.0 mantém, por decisão:

- O código gerado por um processador 1.x roda num runtime 2.x. Isso mantém, durante toda a linha 2.x, os membros de
  `dev.resilience4cata.generated` e os builders de configuração que o código gerado chama. Classes geradas antes da
  1.4.0 não informam contagens de chamadas nem de tentativas, e uma biblioteca sem plano fica fora da análise do 3.0.
- Os nomes e tags das métricas. Métricas novas, como a de tentativas, são adicionadas na 1.x; o 2.0 não remove
  nenhuma, então dashboards e alertas continuam funcionando.
- Todo o resto que a [compatibilidade](reference/compatibility.md) lista: as anotações, as chaves de configuração, a
  API Java, os códigos de erro, o JSON dos endpoints, as propriedades das integrações e o Java 21 como mínimo.

### Quando o 2.0 começa :id=gate-2

O 2.0 torna o plano compilado o padrão depois que seu opt-in foi usado. O dono revisa estes sinais cerca de seis meses
depois da 1.4.0 (meados de 2027); enquanto a maioria não for cumprida, o plano continua opt-in na 1.x:

- Três ou mais organizações de fora do projeto usam o resilience4cata num piloto ou em produção.
- Dez ou mais issues ou discussões abertas por pessoas que não o dono, algumas sobre planos ou análise.
- Uma segunda pessoa com permissão de merge ou de release.
- Projetos que usam a verificação do plano (R2-PLAN-2), contados por issues ou busca de código.
- Pelo menos um bug ou incidente informado que o plano ou sua análise teriam detectado.

## 3.0: raciocinar sobre o sistema :id=line-3

O compilador explica consequências, não só erros. As verificações estão listadas na ordem da sua evidência; cada uma
sai primeiro como nota opt-in na 1.x ou na 2.x. Quando um método tem contrato, uma verificação se mede contra a sua
cláusula e uma violação faz o build falhar; sem contrato, a verificação é uma nota.

| ID | Tarefa | Evidência | Feita quando |
|---|---|---|---|
| R3-ANALYSIS-2 | **Carga.** O plano diz quantas chamadas o serviço por trás de um método pode receber por chamada lógica: as tentativas do seu retry ou do seu hedge (nunca os dois no mesmo método), e menos quando um limite externo as corta | Retries em várias camadas se multiplicam: o livro de SRE e a AWS mostram 64× e 243×, e tempestades de retries aparecem em mais da metade dos incidentes metaestáveis estudados | Casos conhecidos dão números conhecidos nos testes do plano |
| R3-ANALYSIS-5 | **Orçamentos.** Um retry ou um hedge sem orçamento de carga é informado, antes da falta de jitter: o backoff espalha os retries mas não limita sua carga | A maioria dos bugs de retry encontrados em sistemas open source são limites e esperas ausentes (WASABI); o backoff não limita a carga sob sobrecarga (Brooker); o gRPC limita retries com um token bucket | Um retry sem orçamento recebe uma nota; um com orçamento, não |
| R3-ANALYSIS-1 | **Tempo.** Toda chamada remota tem um timeout; um timeout por tentativa cabe no limite da operação inteira; a janela de um breaker é pelo menos o dobro do timeout por tentativa, como o handler de resiliência HTTP do .NET verifica; quando um limite externo corta o que as policies internas poderiam levar, o build diz isso, com a soma e o corte | 81% dos bugs de timeout estudados em sistemas de nuvem são timeouts ausentes ou mal usados (TFix) | O exemplo abaixo informa 700 ms possíveis e um corte em 500 ms |
| R3-ANALYSIS-3 | **Semântica.** O plano diz o que cada policy observa conforme seu lugar: um breaker que registra cada tentativa ou a operação inteira, um fallback que esconde uma rejeição | Documentação de bibliotecas, nenhum estudo de incidentes: um lint, não um destaque | Os valores mudam com `@PolicyOrder` |
| R3-ANALYSIS-4 | **Entre métodos, em tempo de execução.** Com os deadlines da 1.5.0, uma chamada protegida feita dentro de outra é vista quando acontece: sua profundidade e as chamadas que ela multiplica são informadas como métrica. O plano também pode ser exportado como grafo de chamadas para ferramentas que veem a rede e o mesh, que o plano não vê | Retries em camadas entre serviços são o caso mais caro acima; o processador não consegue ver qual método chama qual | Um exemplo com dois tipos protegidos informa um retry aninhado em tempo de execução |
| R3-DERIVE-1 | **Valores derivados.** Com um contrato, um valor não escrito que decorre dele por aritmética é derivado e impresso no plano como se estivesse escrito: com `maxLatency = "300ms"`, duas tentativas com uma espera de 50 ms dão a um `@Timeout` sem valor (300 − 50) / 2 = 125 ms cada. Um valor que precisa de dados, como o atraso de um hedge a partir da latência ou as tentativas a partir de uma meta de disponibilidade, não é derivado | Bons timeouts vêm de percentis medidos, como o p99.9 do serviço (Brooker), que um compilador não vê; a aritmética ele consegue fazer | O plano mostra um valor derivado, e uma mudança no contrato o muda |
| R3-ADAPT-1 | **Adaptação dentro do contrato.** Em tempo de execução, uma policy se move só dentro do que o plano permite: pula uma tentativa que não consegue terminar antes do deadline, para de tentar de novo quando o seu orçamento acaba, e um adaptive limit se move entre o seu `minLimit` e o teto do contrato com os algoritmos que já tem (Gradient2, com sua média exponencial, e AIMD). Cada decisão é um evento e uma métrica | O gRPC para as tentativas no deadline e limita os retries com tokens, como o Finagle e os SDKs da AWS; os modos adaptativos que reorganizam o trabalho são marcados como experimentais (o modo adaptativo dos SDKs da AWS, a concorrência adaptativa do Envoy), e breakers podem oscilar (Brooker) | O pior caso do plano limita cada execução do R3-SIM-1 |
| R3-ADAPT-2 | **Modo sombra.** Um adaptive limit calcula o seu limite e o informa sem aplicá-lo: "teria baixado o limite para 60" é um evento e uma métrica, enquanto as chamadas seguem com a policy ativa | A concorrência adaptativa é marcada como experimental onde é oferecida (Envoy); um time vê o que um controlador faria antes que ele rejeite uma chamada | Um teste mostra o limite sombra caindo sob carga sem que nenhuma chamada seja rejeitada |
| R3-ADAPT-3 | **Replay.** O `testkit` executa um algoritmo de limite sobre uma série gravada de observações por janela (latência média, chamadas em andamento, quedas), com um `ManualClock`, e lista cada decisão e se ela ficou dentro do contrato. Gravar custa um evento por janela, opt-in. O que uma mudança faria com a latência ainda precisa de um teste controlado | A reação de um controlador depende da sequência que ele vê; uma sequência gravada a torna reproduzível | Um replay reproduz as decisões de uma execução gravada, uma a uma |
| R3-ADAPT-4 | **Algoritmos próprios de um time.** Uma interface pública para algoritmos de limite (`ResilienceAlgorithm`; o nome é decidido no seu pull request), `@Experimental`, chamada uma vez por janela e nunca numa chamada. A biblioteca continua limitando o seu resultado entre `minLimit` e o teto do contrato, então um time pode testar um PID ou outro controlador sem que a biblioteca o prometa | O concurrency-limits da Netflix expõe seus algoritmos por meio de uma interface `Limit` | Um algoritmo escrito num teste roda em modo sombra e num replay, e um resultado acima do teto é limitado |
| R3-SIM-1 | **O pior caso, reproduzido.** O `testkit` roda o código gerado de um tipo contra uma implementação que falha, escrita pelo teste, com um `ManualClock`, e lista a linha do tempo: cada tentativa, espera e corte. Ele enumera o pior caso; não simula carga nem quedas, que dependem de um tráfego que o plano não tem | Falhas metaestáveis dependem da carga, do número de clientes e de ciclos entre serviços | A linha do tempo bate com o pior caso do plano, por teste |
| R3-TRACE-1 | **Rastreabilidade.** Para uma operação de `examples`: a policy declarada, o que o compilador verificou, o plano, o código gerado, o teste e as métricas, ligados pela sua chave no registro | — | Um teste cruza os seis passos |
| R3-TRACE-2 | **Conformidade.** Uma asserção do `testkit` de que as tentativas e a latência observadas ficam dentro do que o plano permite; em produção, a mesma comparação encontra amplificação que nenhum orçamento limita | — | Um limite ultrapassado faz o teste falhar com os números do plano |

O que o 3.0 quebra: nada planejado ainda. Seu trabalho sai em versões minor 2.x, e o 3.0 só é feito se alguma delas
precisar de uma quebra.

## Uma operação pelas três linhas :id=example

`quotePrice()` faz três tentativas, dá 200 ms a cada uma, espera 50 ms entre elas, e a operação inteira deve terminar
em 500 ms.

- **Hoje (1.4.0).** Os dois timeouts não podem ser declarados juntos. Com `@TimeBudget("500ms")` no lugar, o build
  falha com [R4C-BUD-001](errors.md#r4c-bud-001) e mostra a soma: 3 × 200 ms + 50 ms + 50 ms = 700 ms. Com
  `@PolicyOrder({TIMEOUT, RETRY})` o pior caso é o timeout externo, e os 700 ms não aparecem.
- **Versões 1.x seguintes, opt-in.** O deadline permite declarar a policy como se quer. Uma nota explica que as
  tentativas poderiam levar 700 ms, que o deadline as corta em 500 ms e que a terceira tentativa nunca começa
  (200 + 50 + 200 + 50 = 500 ms): o serviço por trás recebe no máximo duas chamadas por cotação. Se o retry não tem
  orçamento, outra nota diz isso. Com `@ResilienceContract(maxLatency = "500ms", maxAttempts = 2)` o build passa, e um
  pull request posterior que baixa o tempo por tentativa para 100 ms o faz falhar: 100 + 50 + 100 + 50 + 100 = 400 ms,
  então a terceira tentativa cabe e o serviço poderia receber três chamadas, embora o tempo ainda caiba.
- **2.0.** O plano é escrito por padrão, com o contrato e a margem de cada cláusula, então quem revisa vê no pull
  request quanto uma mudança aproxima a operação dos seus limites.
- **3.0.** Quando um chamador com seu próprio retry de três chama `quotePrice()`, a verificação em tempo de execução
  informa o aninhamento: até seis chamadas ao serviço por uma chamada do chamador, o triplo do que o contrato do método
  permite sozinho. As métricas confirmam em produção.

## Fora do escopo :id=out-of-scope

- Dashboards e alertas.
- Mudar a configuração em tempo de execução ([não planejado](roadmap.md#not-planned)).
- Proxies, agentes, weaving de bytecode ou reflexão.
- Ler corpos de métodos ou montar um grafo de chamadas na compilação.
- Simular carga ou quedas: ferramentas de caos e de teste de carga fazem isso com tráfego real.
- Policies sintetizadas a partir de objetivos, como uma meta de disponibilidade: quando as falhas são correlacionadas,
  os retries acrescentam carga e não disponibilidade, e bons valores precisam da latência, da taxa de erro e da
  capacidade do serviço por trás. Os números próprios de um time vão em [bundles](guides/bundles.md).
- Uma adaptação que acrescenta trabalho ou se ajusta sozinha rumo a um objetivo, como a chance estimada de uma
  tentativa dar certo.
- Escolher um conjunto de policies em tempo de execução: as camadas são compiladas, e a configuração só muda seus
  valores.
- Controladores embutidos sem evidência publicada para limites de concorrência, como PID ou controle preditivo por
  modelo: o MPC precisa de um modelo do sistema que a biblioteca não tem. Um time pode conectar o seu (R3-ADAPT-4).
- Um solver de restrições: as cláusulas do contrato são verificadas com aritmética.
- Monte Carlo sobre distribuições de latência e de falhas: seus resultados são as distribuições que alguém supôs. O
  R3-SIM-1 enumera o pior caso no lugar disso.

## Fontes :id=sources

- Google, *Site Reliability Engineering*, "Addressing Cascading Failures":
  https://sre.google/sre-book/addressing-cascading-failures/
- M. Brooker, "Timeouts, retries and backoff with jitter", Amazon Builders' Library:
  https://builder.aws.com/content/3EumjoZascWd1oZiEgL8ORlv3qE/timeouts-retries-and-backoff-with-jitter
- M. Brooker, "Fixing retries with token buckets and circuit breakers" e "What is backoff for?":
  https://brooker.co.za/blog/2022/02/28/retries.html e https://brooker.co.za/blog/2022/08/11/backoff.html
- L. Huang et al., "Metastable Failures in the Wild", OSDI 2022:
  https://www.usenix.org/conference/osdi22/presentation/huang-lexiang
- B. Stoica et al., bugs de retry e a ferramenta WASABI, SOSP 2024: https://github.com/bastoica/wasabi
- T. Dai et al., TFix+ e o estudo de bugs de timeout em sistemas de nuvem: https://arxiv.org/abs/2110.04101
- gRPC A6, retries do cliente e sua limitação: https://github.com/grpc/proposal/blob/master/A6-client-retries.md
- A telemetria do Polly e as verificações do handler de resiliência HTTP do .NET:
  https://www.pollydocs.org/advanced/telemetry.html e https://learn.microsoft.com/en-us/dotnet/core/resilience/http-resilience
- As verificações do handler de resiliência HTTP do .NET, no seu código:
  https://source.dot.net/Microsoft.Extensions.Http.Resilience/Resilience/Internal/Validators/HttpStandardResilienceOptionsCustomValidator.cs.html
- protobuf, `MethodOptions.idempotency_level`:
  https://protobuf.dev/reference/java/api-docs/com/google/protobuf/DescriptorProtos.MethodOptions.IdempotencyLevel.html
- Os modos de retry dos SDKs da AWS, e o adaptativo marcado como experimental:
  https://docs.aws.amazon.com/sdkref/latest/guide/feature-retry-behavior.html e
  https://docs.aws.amazon.com/general/latest/gr/api-retries.html
- O filtro de concorrência adaptativa do Envoy:
  https://www.envoyproxy.io/docs/envoy/latest/configuration/http/http_filters/adaptive_concurrency_filter
- concurrency-limits da Netflix, Gradient2, AIMD e a interface `Limit`: https://github.com/Netflix/concurrency-limits
- Finagle, orçamentos de retry e timeouts: https://twitter.github.io/finagle/guide/Clients.html
- Convenções semânticas HTTP do OpenTelemetry (`http.request.resend_count`):
  https://opentelemetry.io/docs/specs/semconv/http/http-spans/
