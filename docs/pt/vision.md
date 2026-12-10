# Rumo ao 2.0 e ao 3.0: um compilador de policies de resiliência :id=vision

O resilience4cata nasceu como uma biblioteca de resiliência sem proxies: um processador de anotações escreve o código
que um framework construiria em tempo de execução. Como o processador vê todas as policies de um método antes de o
código rodar, ele pode fazer mais que uma biblioteca: verificar as policies, explicar o que elas somam e ligar cada uma
ao que se observa em produção. Esta página planeja essa direção nas duas próximas versões major.

O [roadmap](roadmap.md) cobre o que o Resilience4j tem e o trabalho da linha 1.x; esta página cobre o que vem depois.
Cada decisão é uma proposta até que seu pull request comece: o dono a confirma ou a muda ali. Uma tarefa construída é
marcada como feita aqui, com o número do seu pull request.

## A ideia :id=idea

Um método protegido passa por seis passos: **declarar → validar → planejar → gerar → provar → observar**. A maioria
existe hoje, mas o plano fica dentro do processador e a telemetria não sabe dele.

| Passo | Hoje (1.4.0) | Estado |
|---|---|---|
| Declarar | Anotações de policies, [bundles](guides/bundles.md), `@PolicyOrder` | Publicado |
| Validar | Erros `R4C-*` em tempo de compilação ([códigos de erro](errors.md)) | Publicado |
| Planejar | A ordem das camadas, o pior caso de um [orçamento de tempo](policies/README.md#time-budget), o [manifesto](guides/configuration.md#manifest) | Opt-in, só os atributos escritos |
| Gerar | Código linear por método, `<Type>$Resilient` | Publicado |
| Provar | Testes de ponta a ponta com um `ManualClock` | Só dentro deste repositório |
| Observar | Métricas do [Micrometer](guides/micrometer.md) e do [OpenTelemetry](guides/opentelemetry.md) | Sem ligação com o plano |

Ser mais que uma biblioteca significa fazer do **plano compilado o produto**: algo que um time lê, compara entre
versões, analisa e confronta com o que roda. O runtime do `core` fica, como o motor que executa o plano.

## As regras :id=rules

- **Versões major de verdade.** 2.0 e 3.0 são majors no sentido da [compatibilidade](reference/compatibility.md): cada
  uma pode quebrar o que a linha anterior mantinha. Uma quebra é listada na seção da sua versão, abaixo, antes de o
  trabalho começar, e vem com um guia de migração.
- **Primeiro opt-in, padrão na major.** O que uma major liga por padrão sai antes como opt-in numa versão minor da
  linha anterior (marcado `@Experimental` enquanto se estabiliza), para ser usado antes de virar o padrão.
- **O caminho quente continua igual.** Sem alocação no sucesso, sem lock, sem leitura de relógio que a funcionalidade
  não precise, e números de JMH antes e depois de qualquer mudança numa policy. A análise acontece na compilação e na
  criação de uma instância, nunca numa chamada.
- **Medido, não prometido.** Nenhum custo ou velocidade é afirmado antes de ser medido ([benchmarks](benchmarks.md)).
- **A biblioteca termina na telemetria.** Ela emite métricas; dashboards e alertas são do Grafana e afins.
- **O que um processador de anotações vê.** Um processador que roda no javac e no ecj, como este é testado, vê
  assinaturas, não corpos de métodos. A análise entre métodos vem então de combinar planos e dos deadlines em tempo de
  execução, nunca de ler o grafo de chamadas.

## 1.x: o motor de execução :id=line-1

Feito: as oito policies, sync, async e Reactor ([policies](policies/README.md)); sua semântica fixada por testes (o que
é uma tentativa, o que é repetido, um timeout por tentativa ou em volta do retry, o que é cancelado, o que um breaker
registra); bundles e `@PolicyOrder` (1.3.0); orçamentos de tempo e o manifesto (1.4.0).

O que resta para a 1.x, compatível com ela:

| ID | Tarefa | Feita quando |
|---|---|---|
| R1-TEST-1 | A documentação diz o que os testes provam: cancelar uma chamada async chega ao delegado (`design.md`), o número da camada do timeout e o timeout em volta de todo o retry (`policies/timeout.md`) | As páginas batem com os testes, em todos os idiomas |
| R1-TEST-2 | Um teste roda a mesma operação com falha com o breaker dentro e fora do retry | Registra três falhas dentro, uma fora |
| R2-METRICS-1 | O teste de aceitação nos dois módulos de métricas: uma operação falha duas vezes e tem sucesso na terceira tentativa | Uma chamada lógica, três tentativas e um sucesso podem ser lidos nas métricas |
| R2-METRICS-2 | As tentativas são uma métrica própria, separada das chamadas lógicas, adicionada ao lado das métricas existentes | O teste de aceitação lê três tentativas sem fórmula; nenhuma métrica muda |
| R2-METRICS-3 | O contrato de métricas lista cada transição e cada motivo pelo qual um retry ou um hedge desiste | `contract/metrics.txt` os tem |
| R2-POLICY-1 | Um timeout por tentativa e um limite para a operação inteira no mesmo método, pelos [deadlines](roadmap.md#deadlines) planejados para a 1.5.0 | Testes com um `ManualClock`, e o pior caso do orçamento de tempo o conhece |
| R2-POLICY-2 | `Pipeline` aceita uma ordem, como `@PolicyOrder` | `Pipeline` e o código gerado se comportam igual em qualquer ordem |
| R2-COMPILER-1 | Cada erro de compilação diz como corrigi-lo, ou aponta para sua seção na referência de erros | Um teste verifica cada código |

## 2.0: o plano como produto :id=line-2

O plano deixa de ser um JSON opt-in e passa a ser o contrato entre o código, o build e a telemetria.

| ID | Tarefa | Feita quando |
|---|---|---|
| R2-PLAN-1 | O plano é escrito para cada tipo protegido, com a ordem efetiva, cada valor (escrito, padrão, ou resolvido na criação da instância, cada um marcado como tal) e o id de instância de cada policy | O formato do plano é documentado e verificado por um teste de contrato |
| R2-PLAN-2 | Uma verificação do plano para qualquer build: uma asserção do `testkit` compara os planos do class path com uma base guardada no repositório e nomeia cada mudança ("`search`: pior caso 3.6s → 7.2s"; "o breaker agora registra uma vez por operação") | Uma mudança de policy não chega a uma versão sem aparecer no seu pull request |
| R2-METRICS-4 | A tag `name` de cada métrica é um id de instância que está no plano | Um teste junta as métricas de um exemplo em execução ao seu plano |

O que o 2.0 quebra, a única mudança incompatível com a 1.x:

- O manifesto passa a ser o plano: escrito por padrão, ainda em JSON, com um `format` novo. `-Ar4c.manifest=false`
  continua a desligá-lo, e o guia de migração lista o que muda entre os formatos 1 e 2.

O que o 2.0 mantém, por decisão:

- O código gerado por um processador 1.x roda num runtime 2.x, que o distingue pelo seu nível de ABI. Essas classes
  rodam sem plano e ficam fora da análise do 3.0 até que sua biblioteca seja compilada de novo.
- Os nomes e tags das métricas. Métricas novas, como a de tentativas, são adicionadas na 1.x; o 2.0 não remove
  nenhuma, então dashboards e alertas continuam funcionando.
- Todo o resto que a [compatibilidade](reference/compatibility.md) lista: as anotações, as chaves de configuração, a
  API Java, os códigos de erro, o JSON dos endpoints, as propriedades das integrações e o Java 21 como mínimo.

## 3.0: raciocinar sobre o sistema :id=line-3

O compilador explica consequências, não só erros.

| ID | Tarefa | Feita quando |
|---|---|---|
| R3-ANALYSIS-1 | **Tempo.** Quando um limite externo corta o que as policies internas poderiam levar, o build diz isso, com a soma e o corte, em vez de falhar ou ficar calado | O exemplo abaixo informa 700 ms possíveis e um corte em 500 ms |
| R3-ANALYSIS-2 | **Carga.** O plano diz quantas chamadas o serviço por trás de um método pode receber por chamada lógica, com tentativas e hedges | Casos conhecidos dão números conhecidos nos testes do plano |
| R3-ANALYSIS-3 | **Semântica.** O plano diz o que cada policy observa conforme seu lugar: um breaker que registra cada tentativa ou a operação inteira, um fallback que esconde uma rejeição | Os valores mudam com `@PolicyOrder` |
| R3-ANALYSIS-4 | **Entre métodos.** Combinar os planos de uma aplicação e das suas bibliotecas mostra chamadas protegidas aninhadas, como um retry de três chamando um retry de três: nove chamadas | Um exemplo com dois módulos o informa |
| R3-SIM-1 | **Simulação.** A partir de um plano, o `testkit` reproduz um cenário com um `ManualClock` ("o serviço fica fora 30 s") e informa as chamadas feitas, quando o breaker abre e quando se recupera | A simulação e o código gerado real concordam, por teste |
| R3-TRACE-1 | **Rastreabilidade.** Para uma operação de `examples`: a policy declarada, o que o compilador verificou, o plano, o código gerado, o teste e as métricas, ligados pelo seu id de instância | Um teste cruza os seis passos |
| R3-TRACE-2 | **Conformidade.** Uma asserção do `testkit` de que as tentativas e a latência observadas ficam dentro do que o plano permite | Um limite ultrapassado faz o teste falhar com os números do plano |

O que o 3.0 pode quebrar, cada item a confirmar no seu pull request:

- Os achados da análise passam a ser erros por padrão onde a 2.x os informava como notas.
- Combinar planos exige planos no formato do 2.0 de cada biblioteca que tenha métodos protegidos.

## Uma operação pelas três linhas :id=example

`quotePrice()` faz três tentativas, dá 200 ms a cada uma, espera 50 ms entre elas, e a operação inteira deve terminar
em 500 ms.

- **1.x.** Os dois timeouts não podem ser declarados juntos. Com `@TimeBudget("500ms")` no lugar, o build falha com
  [R4C-BUD-001](errors.md#r4c-bud-001) e mostra a soma: 3 × 200 ms + 50 ms + 50 ms = 700 ms. Com
  `@PolicyOrder({TIMEOUT, RETRY})` o pior caso é o timeout externo, e os 700 ms não aparecem.
- **2.0.** A policy pode ser declarada como se quer. O plano mostra os 700 ms e o corte em 500 ms, e a verificação do
  plano aponta o pull request que sobe as tentativas para cinco.
- **3.0.** O build explica que a terceira tentativa nunca começa (200 + 50 + 200 + 50 = 500 ms), que o serviço por trás
  recebe no máximo três chamadas por cotação, e que um chamador com seu próprio retry de três levaria a nove. Uma
  simulação mostra isso, e as métricas confirmam em produção.

## Fora do escopo :id=out-of-scope

- Dashboards e alertas.
- Mudar a configuração em tempo de execução ([não planejado](roadmap.md#not-planned)).
- Proxies, agentes, weaving de bytecode ou reflexão.
- Ler corpos de métodos ou montar um grafo de chamadas.
