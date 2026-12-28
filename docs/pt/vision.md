# Rumo ao 2.0 e ao 3.0: um compilador de policies de resiliência :id=vision

O resilience4cata nasceu como uma biblioteca de resiliência sem proxies: um processador de anotações escreve o código
que um framework construiria em tempo de execução. Como o processador vê todas as policies de um método antes de o
código rodar, ele pode fazer mais que uma biblioteca: verificar as policies, explicar o que elas somam e ligar cada uma
ao que se observa em produção. Esta página planeja essa direção para o 2.0 e a linha 2.x; um 3.0 só existe se esse
trabalho precisar de uma quebra.

O [roadmap](roadmap.md) cobre o que o Resilience4j tem e o trabalho da linha 1.x; esta página cobre o que vem depois.
Cada decisão é uma proposta até que seu pull request comece: o dono a confirma ou a muda ali. Uma tarefa construída é
marcada como feita aqui, com o número do seu pull request. As verificações são ordenadas pela evidência de que evitam
incidentes reais ([fontes](#sources)).

## A ideia :id=idea

Um método protegido passa por seis passos: **declarar → validar → planejar → gerar → provar → observar**. A maioria
existe hoje, mas o plano fica dentro do processador e a telemetria não sabe dele.

| Passo | 1.4.0 (1 de janeiro de 2027) | Estado |
|---|---|---|
| Declarar | Anotações de policies, [bundles](guides/bundles.md), `@PolicyOrder`; uma expectativa, [`@TimeBudget`](policies/README.md#time-budget) | O tempo é a única expectativa que se pode declarar |
| Validar | Erros `R4C-*` em tempo de compilação ([códigos de erro](errors.md)) | Só erros: ainda nenhum aviso nem nota |
| Planejar | A ordem das camadas, o pior caso de um [orçamento de tempo](policies/README.md#time-budget), o [manifesto](guides/configuration.md#manifest) | Opt-in: os atributos escritos e o pior caso |
| Gerar | Código linear por método, `<Type>$Resilient` | Feito |
| Provar | O `testkit` e seu `ManualClock` ([testes](guides/testing.md)) | Cenários sobre código gerado só existem nos testes deste repositório |
| Observar | Métricas do [Micrometer](guides/micrometer.md) e do [OpenTelemetry](guides/opentelemetry.md) | Sem ligação com o plano |

Ser mais que uma biblioteca significa fazer do **plano compilado o produto**: algo que um time lê, compara entre
versões, analisa e confronta com o que roda. Não conhecemos outra biblioteca ou proxy que publique um plano assim a
partir do código: meshes e bibliotecas mostram sua configuração efetiva só em tempo de execução (o dump de configuração
do Envoy, `istioctl proxy-config`, os endpoints do Resilience4j); o handler padrão de resiliência HTTP do .NET verifica
na inicialização que seus timeouts e a janela do seu breaker são coerentes; e os service meshes limitam os retries com
orçamentos em tempo de execução sem analisá-los antes. O runtime do `core` fica, como o motor que executa o plano.

Um time declara duas coisas: o que aplica, as policies, e o que espera delas, um **contrato**: quanto tempo o chamador
pode esperar, quantas tentativas o método pode começar, quantas chamadas podem rodar ao mesmo tempo numa instância e se
é seguro repeti-lo. `@TimeBudget` é a primeira cláusula desse contrato, e o compilador já a verifica contra as policies.
O contrato é a ferramenta do arquiteto: um limite revisado num pull request, verificado pelo build com os valores que
ele conhece e de novo por cada instância com os valores com que ela roda.

## Uma operação, um pull request :id=example

O que o contrato acrescenta, num método. O retry e o timeout, com o seu [`total`](policies/timeout.md#total) para a
operação inteira (R2-POLICY-1), compilam desde a 1.4.0; o contrato (R2-CONTRACT-1) está planejado, e a sua sintaxe é
decidida no seu pull request.

<!-- not-compiled: the contract is planned, not built -->
```java
@ResilienceContract(maxLatency = "500ms", maxAttempts = 2, sideEffects = IDEMPOTENT)
@Retry(maxAttempts = 2, delay = "50ms", backoff = FIXED)
@Timeout(value = "200ms", total = "500ms")   // 200 ms per attempt, 500 ms for the whole operation
Quote quotePrice(String sku);
```

**O contrato se cumpre.** Quanto uma chamada pode durar e quantas tentativas podem começar são duas perguntas,
verificadas em separado.

- *Duração.* Duas tentativas que usam cada uma todo o seu timeout levam 200 + 50 + 200 = 450 ms, dentro de
  `maxLatency`.
- *Tentativas.* O retry permite duas, então no máximo duas podem começar: `maxAttempts = 2` se cumpre.

**Um pull request sobe as tentativas para três.** O deadline ainda limita a duração, mas não as tentativas.

- *Duração.* A sequência que usa todos os timeouts levaria 200 + 50 + 200 + 50 + 200 = 700 ms. O deadline a corta: a
  terceira tentativa começaria em 500 ms, sem nada sobrando, então não começa, e o chamador espera no máximo 500 ms.
  `maxLatency` continua se cumprindo.
- *Tentativas.* Se as duas primeiras tentativas falham em 10 ms cada, a terceira começa em 10 + 50 + 10 + 50 = 120 ms,
  com 380 ms do deadline sobrando. O retry começa uma tentativa enquanto resta tempo depois da sua espera, então o
  deadline permite três tentativas, e `maxAttempts = 2` falha. Uma regra mais estrita, que não começa nenhuma tentativa
  que não possa terminar a tempo, é proposta para depois (R3-ADAPT-1); não mudaria este caso, já que 380 ms é mais que
  o timeout de 200 ms.

**O diagnóstico** nomeia o cenário, não só a soma (sua redação é decidida no pull request do R2-CONTRACT-1):

```text
quotePrice: @ResilienceContract(maxAttempts = 2), but 3 attempts can start:
    attempt 1 fails after 10ms, wait 50ms
    attempt 2 fails after 10ms, wait 50ms
    attempt 3 starts at 120ms, with 380ms of the 500ms deadline left
  An early failure leaves room for a third attempt: the deadline cuts only the slow sequence (700ms).
```

Para contar as tentativas, a verificação supõe que cada tentativa anterior falha tão cedo quanto uma falha repetida
pode falhar, e que cada espera é a mais curta depois do jitter. Uma tentativa só fica fora da contagem quando as regras
a impedem de começar em todos os cenários que elas permitem; um deadline que corta só as sequências lentas não remove
nenhuma.

**Onde a mudança é detectada** depende de onde ela é feita:

- *Numa anotação.* O build falha: na compilação, o contrato é verificado com os valores que o processador conhece, os
  escritos nas anotações e os padrões embutidos.
- *Na configuração de um deployment.* O build não a vê. A verificação do plano (R2-PLAN-2) a mostra no pull request só
  se o CI do projeto roda essa verificação com a configuração desse deployment.
- *Sempre, na criação de uma instância.* O contrato é verificado de novo com a configuração efetiva; um override que o
  quebra faz `Resilient.of` ou `Resilient.create` falhar antes de qualquer chamada, como faz hoje um orçamento de tempo
  ([R4C-REG-010](errors.md#r4c-reg-010)).

**Em produção**, o Micrometer e o OpenTelemetry informam o que acontece; dashboards e alertas sobre eles, no Grafana ou
afins, são do time. As tentativas com o seu número (R2-METRICS-2) mostram se alguma terceira tentativa chegou a
terminar, e a duração das chamadas lógicas dá a sua espera média. Elas informam somas do que foi observado, não o que o
plano permite: não conseguem dizer quanto esperou a chamada mais lenta, nem se uma chamada quebrou uma cláusula
([o que a telemetria pode mostrar](#telemetry-semantics)).

**Retries aninhados.** Um chamador com seu próprio retry de três tentativas chama `quotePrice()` uma vez por tentativa.
Se cada uma das suas tentativas chega a `quotePrice()` uma vez, `quotePrice()` mantém as suas duas tentativas, nenhuma
biblioteca cliente, proxy ou serviço remoto repete por conta própria e nenhum deadline externo as corta, uma chamada do
chamador pode enviar até 3 × 2 = 6 chamadas ao serviço: um limite sob essas condições, não uma medição. As métricas são
agregados: as tentativas de `quotePrice()` divididas pelas chamadas lógicas do chamador dão uma média, e não conseguem
dizer se uma chamada original chegou a seis. Verificar a amplificação por chamada original exige ligar cada tentativa à
chamada que a causou: o contexto em processo dos deadlines leva a chamada externa para a aninhada (R3-ANALYSIS-4), e um
trace coloca cada tentativa sob o span da sua chamada lógica, para que as tentativas possam ser contadas por raiz.

**Ao longo das linhas.** Hoje (1.4.0) não há cláusula de tentativas. Sem `total`, `@TimeBudget("500ms")` faz a mudança
falhar só pelo tempo, já que as três tentativas podem levar 3 × 200 ms + 50 ms + 50 ms = 700 ms
([R4C-BUD-001](errors.md#r4c-bud-001)). Com `total = "500ms"` o pior caso fica limitado a 500 ms, o tempo cabe, e
nada vê a terceira tentativa: só `maxAttempts` a verá. No 2.0 o plano é escrito por padrão com a margem de cada cláusula, então quem revisa vê quanto uma
mudança aproxima a operação dos seus limites; o caso aninhado é informado em tempo de execução pelo R3-ANALYSIS-4.

## O que um contrato conta :id=contract-semantics

Duas implementações do contrato devem dar a mesma resposta sobre o mesmo método. Por isso cada cláusula nomeia a unidade
que conta e o que fica fora dela, e uma cláusula que a verificação não consegue provar falha: nunca passa por padrão. O
R2-CONTRACT-1 implementa esta semântica; a redação dos seus diagnósticos e os seus códigos de erro são decididos no seu
pull request.

### As unidades :id=contract-units

| Unidade | O que é | Limitada por |
|---|---|---|
| Chamada lógica | Uma chamada do método protegido pelo seu chamador, até que retorne ou falhe, incluindo o fallback | — |
| Tentativa | Uma passagem pelas camadas dentro do retry ou do hedge. Conta como começada mesmo quando uma camada dentro dela a rejeita. Um método sem nenhum dos dois faz uma tentativa por chamada lógica | `maxAttempts` |
| Invocação do delegado | Uma tentativa que chega ao método: nenhuma camada a rejeitou | — (no máximo `maxAttempts`) |
| Tentativa em voo | Uma invocação do delegado que um bulkhead ou um adaptive limit ainda conta: desde que toma o seu slot até que o método retorne, o seu estágio complete ou o seu stream termine, ou até que seja cancelada | `maxConcurrency` |
| Espera do chamador | O tempo desde a chamada até que a chamada lógica retorne ou falhe, sem o tempo do próprio fallback | `maxLatency` |

Cada cláusula limita uma unidade, e nada mais:

- **`maxLatency`** limita a espera do chamador, como faz um orçamento de tempo. Fora dela: o tempo do próprio fallback;
  um timer que dispara alguns ticks atrasado; código síncrono que ignora a interrupção do timeout; o tempo que um
  método assíncrono leva antes de retornar o seu estágio, que nenhum timeout cobre
  ([timeout](policies/timeout.md#async-the-future-fails)); e o trabalho que continua rodando depois que um timeout o
  cancelou. Não limita a latência de ponta a ponta de uma requisição, que inclui o trabalho do serviço por trás.
- **`maxAttempts`** limita as tentativas que uma chamada lógica pode começar, com a [regra de contagem](#example). Uma
  tentativa rejeitada conta, já que foi começada, então as invocações do delegado de uma chamada nunca são mais que
  `maxAttempts`, embora possam ser menos.
- **`maxConcurrency`** limita as tentativas em voo numa instância. Só a cumpre um bulkhead ou um adaptive limit
  habilitado que conte tentativas: um dentro do hedge, ou um em qualquer lugar num método sem hedge, já que as
  tentativas de um retry nunca se sobrepõem. Um limitador fora de um hedge conta chamadas lógicas, cada uma das quais
  pode ter todas as tentativas do hedge em voo, então limita o seu limite vezes o `maxAttempts` do hedge. Fora da
  cláusula: o trabalho que um timeout abandonou (um bulkhead dentro do timeout libera o seu slot quando o timeout
  cancela a tentativa), outras instâncias e réplicas, e a concorrência do serviço por trás. Um limitador compartilhado
  por `name` limita os seus métodos em conjunto, então cumpre a cláusula de cada método quando o seu limite não é
  maior.
- **`sideEffects`** é declarado pelo time, nunca inferido: o processador não lê corpos de métodos. O plano o imprime
  como declarado, separado dos valores que a verificação calculou.

### Um hedge e um bulkhead :id=contract-hedge

O mesmo número faz dois limites diferentes, dependendo da ordem:

<!-- not-compiled: the contract is planned, not built -->
```java
@ResilienceContract(maxConcurrency = 5)
@Hedge(maxAttempts = 3, delay = "50ms")
@Bulkhead(maxConcurrent = 5)
CompletableFuture<Quote> quote(String sku);
```

- *Na ordem padrão* o bulkhead fica dentro do hedge e conta tentativas: no máximo 5 estão em voo, e a cláusula se
  cumpre.
- *Com `@PolicyOrder({BULKHEAD, HEDGE})`* o bulkhead conta chamadas lógicas. Cinco chamadas, cada uma com até três
  tentativas sobrepostas (quando o orçamento do hedge as permite), põem até 15 tentativas em voo. A cláusula falha, e o
  diagnóstico nomeia a ordem: `quote: maxConcurrency = 5, but 15 attempts can be in flight: the bulkhead (5) is
  outside the hedge (3 attempts)`.

Um time que quer limitar chamadores em vez de tentativas não escreve `maxConcurrency`; o plano mostra os dois números
de qualquer forma.

### Policies desabilitadas, configuração e ordem :id=contract-inputs

- **Uma policy desabilitada não limita nada.** Um bulkhead ou um adaptive limit com `enabled = false` admite toda
  chamada, e um timeout desabilitado não limita tempo nenhum, então nenhum deles cumpre uma cláusula. Escrito numa
  anotação, o build falha. Um retry ou um hedge desabilitado faz uma tentativa, que `maxAttempts` conta como tal.
- **Configuração.** Na compilação, a verificação usa os valores escritos e os padrões embutidos. Uma policy que a
  configuração ainda pode mudar (um `config` com nome, chaves de configuração, `enabled` não escrito) é marcada no
  plano como verificada de novo na criação da instância, e o seu resultado na compilação não conta como provado para
  um deployment. Na criação da instância, a configuração efetiva decide pelas mesmas regras:
  `defaults.bulkhead.enabled=false` faz `Resilient.of` ou `Resilient.create` falhar quando esse bulkhead era o que
  cumpria `maxConcurrency`. Um valor de anotação [travado](guides/configuration.md) é definitivo.
- **Nomes compartilhados.** Uma policy compartilhada por `name` é verificada com a configuração que tem uma vez criada,
  que é uma só para todos os seus métodos ([R4C-REG-008](errors.md#r4c-reg-008)).
- **Ordem.** A verificação lê a ordem efetiva, incluindo `@PolicyOrder`: a que o código gerado executa.
- **Contradições.** `@TimeBudget` e `maxLatency` no mesmo método são a mesma cláusula escrita duas vezes, e o build
  falha, quaisquer que sejam os seus valores. Um contrato num tipo e um no seu método se combinam cláusula por
  cláusula, com a precedência dos atributos de policy: interface, método da interface, classe, método da classe.

### Métodos suportados :id=contract-support

| Método | `maxLatency` | `maxAttempts` | `maxConcurrency` | `sideEffects` |
|---|---|---|---|---|
| Síncrono | Sim | Sim | Sim, enquanto o método roda | Sim |
| `CompletionStage`, `CompletableFuture` | Sim, sem o tempo que leva para retornar o estágio | Sim | Sim, até que o estágio complete ou seja cancelado | Sim |
| `Mono` | Sim, pelos timeouts das suas tentativas: `total` não está disponível ali ([R4C-ASY-005](errors.md#r4c-asy-005)) | Sim | Sim, até que complete ou seja cancelado | Sim |
| `Flux` | Não: o build falha | Sim: as subscrições que o retry faz | Sim, até que o stream termine ou seja cancelado | Sim |
| `Pipeline` | Ainda não: R2-CONTRACT-3 | | | |

O `@Timeout` de um [`Flux`](guides/reactor.md#flux) limita o tempo sem um elemento, então um stream que continua
emitindo pode rodar sem fim, e nenhuma policy limita o stream inteiro. `maxLatency` não pode ser provado ali e é
recusado, como hoje um orçamento de tempo num `Flux` é ([R4C-BUD-003](errors.md#r4c-bud-003)), até que um
[deadline](guides/deadlines.md) possa limitar um stream inteiro.

### Quando uma cláusula não pode ser provada :id=contract-unproved

Uma cláusula só se cumpre quando a verificação a prova a partir do plano; um valor desconhecido ou ilimitado não a
prova. Um limitador ausente, um desabilitado, uma cláusula que a forma do método não suporta: cada um falha com um
diagnóstico que diz por que a cláusula não pôde ser provada, não só que falhou. Um valor conhecido só na criação da
instância é verificado então, e o plano o diz. Uma cláusula que o time não escreve não é verificada.

### Casos resolvidos :id=contract-cases

Cada caso é um teste de aceitação do R2-CONTRACT-1, e um exemplo em cada idioma desta documentação:

| Caso | Resultado |
|---|---|
| Hedge de três tentativas, bulkhead de 5 na ordem padrão, `maxConcurrency = 5` | Se cumpre: 5 tentativas em voo |
| O mesmo com `@PolicyOrder({BULKHEAD, HEDGE})` | Falha na compilação: 15 tentativas em voo |
| Bulkhead de 5 com `enabled = false`, `maxConcurrency = 5` | Falha na compilação: nenhum limitador |
| Bulkhead de 5 que `defaults.bulkhead.enabled=false` desabilita, `maxConcurrency = 5` | Falha na criação da instância |
| Três tentativas sob um deadline de 500 ms, `maxAttempts = 2` | Falha por uma falha precoce ([acima](#example)) |
| `Flux` com `@Timeout("5s")`, `maxLatency = "10s"` | Falha na compilação: nada limita o stream inteiro |
| Método `CompletableFuture` com `@Timeout("200ms")` e um fallback, `maxLatency = "300ms"` | Se cumpre; o plano nota que o tempo do próprio fallback e o tempo que leva para retornar o estágio não são contados |

## O que uma verificação do plano prova :id=plan-semantics

Uma verificação do plano (R2-PLAN-2) só vale algo quando o mesmo código dá o mesmo plano em todo build, e quando uma
entrada incompleta não pode passar por prova. Estas são as regras que o R2-PLAN-1 ao R2-PLAN-3 implementam; os nomes
dos campos são decididos nos seus pull requests.

### Três tipos de valores :id=plan-values

| Tipo | Onde | O que é |
|---|---|---|
| Declarado | O plano compilado, `attributes` | Os atributos escritos, já combinados com os do tipo e os dos bundles. Os valores padrão ficam de fora, como no manifesto hoje ([design](design.md#manifest)) |
| Calculado | O plano compilado, `worstCase` e campos posteriores | O que o processador deriva por aritmética dos valores declarados e dos padrões embutidos: o pior caso, as tentativas, a margem de cada cláusula |
| Resolvido | O plano resolvido (R2-PLAN-3), em tempo de execução | Os valores que uma instância tem uma vez resolvida a sua configuração. Nunca no plano compilado |

Um valor calculado pode ser reproduzido só a partir do plano. Cada plano nomeia o seu **ruleset**: um número que
identifica a tabela de padrões embutidos e a aritmética que produziu os seus valores calculados, publicado nesta
documentação para cada ruleset. Ele só muda quando muda um padrão ou a aritmética, nunca a cada versão, então uma
atualização que não muda nenhum dos dois não reescreve nenhum plano. Uma que muda altera a linha do ruleset e os valores
calculados que ele afeta, e a verificação informa essas mudanças como vindas do ruleset, separadas das mudanças no
código. Cada policy também lista os nomes dos atributos que tomou dos padrões, sem os seus valores, para que quem lê
veja quais números o código não escolheu.

### A prévia no 1.x e o formato 2 :id=plan-format

Até o 2.0 o plano compilado é o manifesto que `-Ar4c.manifest=true` escreve, com campos novos: `format` continua `1`,
como [compatibilidade](reference/compatibility.md#beyond-java) promete, e um leitor escrito para a 1.4.0 ignora os
campos que não conhece. Os campos ainda marcados como prévia podem mudar entre versões minor; a página do formato diz
quais, e um campo entra em `contract/manifest.txt`, que proíbe mudá-lo, quando sai da prévia. No 2.0 o plano é escrito
por padrão e `format` passa a `2`, só pelo que não pode ser adicionado: o padrão e a remoção ou renomeação de campos. O
guia de migração lista cada um, por exemplo:

```text
// format 1 (1.x, with the preview fields)
{ "format": 1, "ruleset": 1, "type": "com.acme.QuoteClient", "methods": [ … ] }
// format 2 (2.0): written by default; renamed or removed fields are listed in the migration guide
{ "format": 2, "ruleset": 1, "type": "com.acme.QuoteClient", "methods": [ … ] }
```

Uma verificação do plano lê os dois formatos, então uma base guardada no repositório no 1.x pode ser comparada com um
build do 2.0.

### Identidade, ordem e descoberta :id=plan-identity

- **Identidade.** Um plano é identificado pelo seu módulo e pelo nome binário do seu tipo; um método pelo seu nome e
  pelos tipos apagados dos seus parâmetros, como `method` é hoje (`charge(java.lang.String,long)`), então as
  sobrecargas ficam separadas. O módulo é dado pelo build (o caminho do projeto Gradle ou o `groupId:artifactId` do
  Maven), já que o processador não o conhece.
- **Ordem.** Os arquivos são comparados por identidade, nunca por posição: um método movido dentro do seu tipo não é
  uma mudança. Dentro de um arquivo, a ordem continua como no formato 1, e a mesma entrada sempre escreve os mesmos
  bytes, no javac e no ECJ.
- **Descoberta.** A verificação nunca lista um class path. As suas entradas são explícitas: o diretório da base guardada
  no repositório e os diretórios de saída de classes dos módulos que o build nomeia. Em cada saída de classes, toda
  classe `$Resilient` gerada deve ter o seu plano e todo plano a sua classe gerada, então um plano obsoleto é
  encontrado seja o build limpo ou incremental, e seja o `Sync` do Gradle ou o `copy-resources` do Maven, que mantém os
  arquivos dos tipos removidos, quem o copiou.
- **Dependências.** Os planos de uma biblioteca só são entradas quando o build nomeia essa biblioteca. O seu plano diz
  qual ruleset o produziu, então bibliotecas compiladas por processadores 1.x diferentes podem ser verificadas juntas.

### Resultados :id=plan-outcomes

Uma verificação informa o que comparou e o que não pôde comparar. Só uma comparação completa sem nenhuma mudança passa:

| Entrada | Resultado |
|---|---|
| Os mesmos planos, build limpo ou incremental | Passa |
| Um valor declarado mudado | Falha, nomeando a mudança: "`search`: `Retry.maxAttempts` 3 → 5; pior caso 3.6s → 7.2s" |
| Um ruleset mudado | Falha, nomeando o ruleset e cada valor calculado que ele mudou, separados das mudanças no código |
| Um tipo ou método removido | Falha, nomeando-o, até que a base o retire |
| Uma classe gerada sem o seu plano, ou um plano sem a sua classe | Falha: o plano falta ou está obsoleto |
| Um tipo em dois módulos | Falha: o plano está duplicado |
| Um `format` que a verificação não conhece | Falha, nomeando o formato e a versão da verificação necessária |
| Um valor ilimitado ou desconhecido (`worstCase` `null`) | Comparado como um valor; nunca conta como cumprindo uma cláusula ([contratos](#contract-unproved)) |
| Uma classe gerada antes da 1.4.0, que não tem plano | Não coberta: listada, e faz a verificação falhar a menos que o projeto a liste como aceita |
| Nenhum plano | Falha: uma entrada vazia não prova nada |

A cobertura é informada separada das mudanças: quantos tipos protegidos tinham um plano, e quais não.

### Verificar um deployment :id=plan-deployment

Os planos resolvidos de um deployment são calculados num teste, sem iniciar a aplicação: a verificação lê os arquivos
de configuração do deployment e um ambiente dado a ela explicitamente, nunca o da própria máquina, e cria cada
instância sobre uma implementação stub, como `Resilient.of` já permite. Só chaves do resilience4cata são lidas, e
nenhuma delas guarda um segredo, então a verificação não precisa de credenciais de produção; um arquivo que as guarde
não deve ser dado a ela. Um plano resolvido guardado no repositório contém os valores resolvidos e a chave de onde veio
cada um, nunca as outras chaves do arquivo, a sua localização no disco ou valores do ambiente que não são chaves do
resilience4cata. Os endpoints do R2-PLAN-3 seguem a mesma regra.

### Casos resolvidos :id=plan-cases

Cada caso é um teste de aceitação do R2-PLAN-1 ou do R2-PLAN-2, e um exemplo em cada idioma desta documentação:

| Caso | Resultado |
|---|---|
| Dois builds do mesmo código, um limpo e um incremental | Os mesmos bytes; a verificação passa |
| Uma atualização que muda um padrão embutido | O ruleset muda, e a verificação nomeia os valores calculados que ele mudou |
| Um tipo protegido apagado, com o `copy-resources` do Maven | O plano obsoleto é encontrado; a verificação falha |
| Dois módulos, cada um com os seus próprios tipos protegidos | Cada plano é identificado pelo seu módulo; uma mudança é informada uma vez, no seu módulo |
| `instances.search.retry.maxAttempts=5` de um deployment contra `maxAttempts = 3` num contrato | O plano resolvido do deployment quebra a cláusula; a verificação falha no CI antes que a instância falhasse na inicialização |

## O que a telemetria pode mostrar :id=telemetry-semantics

As métricas dizem a um time como uma policy se comporta ao longo do tempo; não provam que cada chamada cumpriu o seu
contrato. Esta seção diz o que liga uma métrica a um plano, o que conta cada contador existente, e o que só um teste ou
um trace completo pode mostrar. Não prescreve nenhuma métrica, tag ou API de tracing nova: isso é decidido nos pull
requests do R2-METRICS-4, do R3-ANALYSIS-4 e do R3-TRACE-2.

### Três identidades :id=telemetry-identity

| Identidade | O que nomeia | Onde se encontra |
|---|---|---|
| Método | Um método protegido: o nome binário do seu tipo e a sua assinatura apagada, como o [plano](#plan-identity) o identifica | O plano. É também o id de instância de uma policy sem `name` ([observabilidade](guides/observability.md)) |
| Instância de policy | Uma policy num registro: o seu tipo e o seu id de instância, o `name` que recebeu ou o id derivado do seu método | O plano, a tag `name` das métricas, os eventos e os snapshots |
| Deployment | O serviço, a réplica e o registro em que uma instância roda | Não nas tags da biblioteca: o exporter o adiciona, como o resource do OpenTelemetry ou os labels `job` e `instance` do Prometheus |

Uma métrica se liga a um plano pela instância de policy: o seu tipo e a sua tag `name`. A ligação é de um para muitos.
Uma policy sem `name` pertence a um método, então as suas métricas pertencem a esse método. Um `name` compartilhado por
vários métodos é uma só instância, e as suas métricas são a soma das suas chamadas:

<!-- not-compiled: an illustration of a shared name -->
```java
@Retry(name = "catalog", maxAttempts = 3)
List<Item> search(String query);

@Retry(name = "catalog", maxAttempts = 3)
List<Item> suggest(String prefix);
```

`r4c.retry.attempts{name="catalog", attempt="3"}` conta as terceiras tentativas dos dois métodos. A ligação leva aos
dois, e nenhuma métrica diz qual deles fez uma dada tentativa: um time que quer cada método separado dá a cada um o seu
próprio `name`. Nenhuma tag com o método é adicionada para isso, nem uma com um id de chamada ou de trace, que cresceria
sem limite. O mesmo `name` em dois serviços, ou em dois registros, só é distinguido pelos labels do deployment, que o
exporter do time define.

### O que os contadores contam :id=telemetry-units

Nas unidades de um [contrato](#contract-units), as métricas da 1.4.0 contam:

| Unidade | Métrica | O que fica de fora |
|---|---|---|
| Chamada lógica, terminada | `r4c.retry.calls`, `r4c.circuitbreaker.calls`, `r4c.timeout.calls`, com `recordCalls` | Chamadas canceladas; um timeout desabilitado não conta nada |
| Chamada lógica, rejeitada por uma camada | `r4c.calls.rejected`, com a camada como `kind` | — |
| Tentativa, terminada | `r4c.retry.attempts`, por `attempt` (`1`, `2`, `3`, `4+`) e `outcome`, com `recordAttempts` | Tentativas assíncronas canceladas; as tentativas de um hedge até a 1.5 |
| Tentativa rejeitada dentro do retry | `r4c.retry.attempts{outcome="rejected"}`: uma camada interna ou um deadline já passado a recusou, então o método não foi chamado | — |
| Invocação do delegado | As tentativas com `outcome` `success` ou `failure` | Tentativas canceladas |
| Tentativa em voo | `r4c.bulkhead.concurrent.calls` e `r4c.adaptivelimit.concurrent.calls`, gauges lidos a cada scrape | O que acontece entre dois scrapes: o pico não é visto |
| Espera do chamador | Os contadores `.duration`, com `recordLatency`: uma soma de segundos | Qualquer chamada isolada: uma soma dá uma média, não um máximo nem um percentil |

Ausente não é zero. Uma instância com a chave desligada não exporta nenhuma série, e uma série que não existe não prova
nada. Código gerado mais antigo fornece menos: um retry síncrono gerado antes da 1.4.0 conta as suas falhas mas não os
seus sucessos, e nenhuma tentativa ([design](design.md#call-metrics-generated)); os retries assíncronos, `Mono`, `Flux`
e `Pipeline` contam tudo com qualquer código gerado. Uma verificação que lê métricas informa essa instância como não
coberta, nunca como passando. Estas métricas ficam como estão: o que falta é adicionado ao lado delas.

### Conformidade por chamada :id=telemetry-conformance

Duas perguntas exigem duas ferramentas:

- **O monitoramento** pergunta como uma policy se comporta ao longo do tempo: taxas, médias, com que frequência uma
  terceira tentativa termina. Somas e contagens respondem, e custam pouco. Nunca provam que cada chamada ficou dentro
  de uma cláusula: uma soma de durações esconde o seu máximo, e uma contagem de tentativas esconde qual chamada as fez.
- **A conformidade** pergunta se uma chamada quebrou o seu contrato. Só um registro completo dessa chamada responde:
  cada tentativa, o seu resultado e o seu tempo, ligados à sua chamada lógica e à chamada original acima dela. Um
  registro completo pode mostrar uma quebra. Não pode certificar as chamadas que não registrou: traces amostrados e
  contexto ausente deixam chamadas sem ver, e uma verificação informa quantas viu, separado do que encontrou.

O que a conformidade por chamada exige, antes que o R3-ANALYSIS-4 e o R3-TRACE-2 possam prometê-la:

- **O contexto chega à chamada aninhada.** O contexto em processo dos deadlines já chega às tentativas assíncronas;
  cada tipo de método (síncrono, assíncrono, `Mono`, `Flux`, `Pipeline`) só é suportado quando um teste o mostra, e
  uma chamada à qual o contexto não chega é contada como não vista, nunca como uma chamada sem aninhamento.
- **A amostragem é declarada.** Um trace amostrado, ou um span que falta, torna essa chamada desconhecida, nunca
  conforme.
- **O seu custo é opt-in.** Contar por chamada original lê e leva estado em cada chamada, então fica desligado por
  padrão e é medido, antes e depois, como qualquer mudança no caminho quente.
- **Um processo.** O contexto não atravessa a rede; a topologia entre serviços vem de traces ou de um mesh, nunca só
  dos arquivos do plano.

Um teste determinístico pode afirmar a conformidade exata, porque registra cada chamada: o `testkit` roda o código
gerado sobre um stub com um `ManualClock`, então cada tentativa, espera e corte é conhecido, como no R3-SIM-1.

### Casos resolvidos :id=telemetry-cases

Cada caso é um teste de aceitação do R2-METRICS-4, do R3-ANALYSIS-4 ou do R3-TRACE-2, e um exemplo em cada idioma desta
documentação:

| Caso | O que pode ser mostrado |
|---|---|
| `search` e `suggest` compartilham o retry `catalog` | As métricas se ligam aos dois métodos; nenhuma métrica atribui uma tentativa a um deles |
| Um breaker interno rejeita a segunda tentativa do retry | Conta como tentativa `2` `rejected`: começada, sem nenhuma chamada do método |
| Um chamador cancela uma chamada assíncrona durante a sua segunda tentativa | Nem a chamada nem essa tentativa são contadas; a primeira tentativa é |
| Um trace perde o span de uma chamada aninhada | Essa chamada original é informada como desconhecida, e a contagem de chamadas vistas cai em um |
| Um teste com um `ManualClock` e um stub que falha duas vezes | A asserção vê exatamente três tentativas e os seus tempos, e falha se o plano permite duas |

## O que um replay prova :id=replay-semantics

Um conjunto finito de cenários não consegue provar um limite sozinho: os momentos das falhas, o jitter e os hedges
sobrepostos são contínuos, e os dois piores casos (a espera mais longa e o maior número de tentativas) vêm de caminhos
diferentes. Esta seção diz o que o R3-SIM-1 afirma, como a sua busca é limitada, e o que nunca afirma. Complementa a
aritmética dos orçamentos de tempo ([design](design.md#time-budgets)) em vez de repeti-la.

### Três ferramentas, três afirmações :id=replay-claims

| Ferramenta | O que mostra | O que não mostra |
|---|---|---|
| O limite aritmético | Um limite superior para toda execução do modelo suportado: `WorstCase` na compilação e quando uma instância é criada | Que alguma execução o atinge: o limite pode ser folgado, por exemplo o teto `maxDuration` de um retry mais uma tentativa |
| Uma testemunha | Uma execução concreta, construída de forma determinística e reproduzida sobre o código gerado com um `ManualClock`, que atinge um valor | Que o limite é justo, quando a testemunha fica abaixo dele; qualquer coisa sobre as execuções que não reproduziu |
| A análise exaustiva | Toda execução de um modelo abstrato finito, abaixo | Qualquer coisa fora desse modelo: outros tempos, outras policies, trabalho que não coopera |

### O modelo :id=replay-model

Cada tentativa termina num resultado de um conjunto finito, num extremo do tempo que pode levar:

- **Sucesso**, ou **uma falha não repetida**: o caminho termina.
- **Uma falha repetida**, o mais cedo possível (na hora) ou o mais tarde possível (logo antes do seu timeout).
- **Um timeout**, no seu valor ou onde o deadline o corta.
- **Uma rejeição** por uma camada interna (breaker, bulkhead, rate limiter, adaptive limit, um deadline já passado),
  que não leva tempo e conta como tentativa.

Cada espera leva o seu valor mais curto ou o mais longo depois do jitter. Uma tentativa cuja espera termina sem tempo
restante no deadline não começa, como mostra o [guia de deadlines](guides/deadlines.md); a igualdade conta como sem
tempo restante. As camadas são lidas na ordem efetiva, `@PolicyOrder` incluído, então um timeout em volta do retry e um
por tentativa dão modelos diferentes. Uma policy cuja decisão depende do histórico (a janela de um breaker, o orçamento
de um hedge, um adaptive limit) é modelada pela admissão que alonga o caminho: admite, ou rejeita na hora onde uma
rejeição é repetida. As tentativas de um hedge começam nos seus atrasos, ou antes depois de uma falha listada em
`hedgeOn`.

Fora do modelo, como para o contrato: o tempo do próprio fallback, o atraso do timer, código síncrono que ignora a
interrupção, o tempo que um método assíncrono leva para retornar o seu estágio, e o trabalho que continua depois de um
cancelamento.

Os extremos bastam para os dois piores casos de um retry com timeouts e um deadline: a espera mais longa vem das falhas
mais tardias e das esperas mais longas, e o maior número de tentativas das falhas mais precoces e das esperas mais
curtas. As duas testemunhas são, portanto, construídas diretamente; a análise exaustiva serve para verificar o próprio
modelo, e para combinações em que o comprimento de um caminho não é monótono nos seus tempos.

### Busca limitada :id=replay-search

Quatro resultados que continuam e duas esperas dão oito escolhas por tentativa repetida, então um retry de N tentativas
tem 8^(N−1) prefixos: 64 para três tentativas, cerca de 134 milhões para dez. Uma busca é, portanto, limitada:

- **Limites** de estados, tentativas e tempo simulado, declarados no relatório.
- **Poda** só onde é correta: um prefixo que passou do deadline termina; prefixos que chegam ao mesmo estado (número da
  tentativa, tempo usado, tempo restante) são unidos.
- **Determinismo:** os resultados são testados numa ordem fixa, e qualquer escolha aleatória vem de uma semente que o
  relatório imprime, então uma execução pode ser reproduzida.
- **Três resultados:** *completa*, todo estado do modelo finito foi visitado; *truncada*, um limite foi atingido, com o
  que foi visitado e qual limite a parou, e nunca é informada como completa; *contraexemplo*, uma execução além do
  limite ou do contrato, com o seu trace.

### O que um teste estabelece :id=replay-oracle

- **Nenhuma execução reproduzida passa do limite aritmético.** O código gerado, sobre um `ManualClock`, é o oráculo;
  uma falha imprime o trace e o primeiro passo em que diverge da linha do tempo do plano. Os orçamentos de tempo já
  testam isso sobre retries e timeouts aleatórios.
- **Cada pior caso tem a sua própria testemunha.** Para o [exemplo](#example), uma vez que as suas tentativas sobem para
  três (um timeout de 200 ms cada, esperas de 50 ms, `total = "500ms"`):

```text
longest wait     attempt 1 times out at 200ms, wait 50ms
                 attempt 2 times out at 450ms, wait 50ms
                 500ms: no time left, attempt 3 does not start              -> 500ms, 2 attempts
most attempts    attempt 1 fails at once, wait 50ms
                 attempt 2 fails at once, wait 50ms
                 attempt 3 starts at 100ms                                  -> 3 attempts
```

- **Um contraexemplo faz o teste falhar.** Um código gerado que começasse uma quarta tentativa, ou segurasse o chamador
  por 520 ms, falharia com o seu trace e o passo em que saiu do plano.

Fora de escopo, como no resto desta página: carga, tempos de rede, previsões de como um algoritmo se comporta, e
garantias para uma frota.

## As regras :id=rules

- **Versões major de verdade, iniciadas por condições e não por data.** O 2.0 é uma major no sentido da
  [compatibilidade](reference/compatibility.md): pode quebrar o que a 1.x mantinha. Uma quebra é listada na seção da
  major, abaixo, antes de o trabalho começar, e vem com um guia de migração. Uma major só começa quando
  [suas condições](#gate-2) são cumpridas, e não é feita sem uma quebra que a exija: o trabalho depois do 2.0 sai em
  versões minor 2.x, e um 3.0 só existe se alguma delas precisar de uma quebra.
- **Primeiro opt-in, padrão na major.** O que uma major liga por padrão sai antes como opt-in numa versão minor da
  linha anterior (marcado `@Experimental` enquanto se estabiliza), para ser usado antes de virar o padrão.
- **Primeiro a evidência.** As verificações são construídas na ordem da evidência de que evitam incidentes. Um achado
  de análise é informado como uma nota: um build só falha por um deles quando o projeto pede, como faz um contrato. Uma
  declaração inválida continua sendo um erro, como todo código `R4C-*` é hoje.
- **O caminho quente continua igual.** Sem alocação no sucesso, sem lock, sem leitura de relógio que a funcionalidade
  não precise, e números de JMH antes e depois de qualquer mudança numa policy. A análise acontece na compilação e na
  criação de uma instância, nunca numa chamada.
- **Verificado, não sintetizado.** O time escolhe as policies e seus números; o compilador os verifica contra o
  contrato e deriva só o que decorre dele por aritmética, impresso no plano como se estivesse escrito. Nunca escolhe um
  número que precise de dados que não tem: a latência, a taxa de erro ou a capacidade do serviço por trás.
- **A adaptação fica dentro do plano.** Em tempo de execução, uma policy pode baixar um limite e devolvê-lo até o seu
  teto, ou abrir mão de trabalho que o plano permite, como uma tentativa que não consegue terminar antes do deadline,
  mas nunca passa do pior caso do plano. Cada uma dessas decisões é um evento e uma métrica, e pode ser observada antes
  de ser aplicada; observar mostra quando um controlador agiria, não onde ele se estabilizaria.
- **Por chamada, não por sistema.** O plano limita o que uma chamada e uma instância podem fazer. As falhas
  metaestáveis dependem de taxas, filas e do número de instâncias, então passar em todas as verificações do plano não
  certifica um sistema contra elas.
- **Medido, não prometido.** Nenhum custo ou velocidade é afirmado antes de ser medido ([benchmarks](benchmarks.md)).
- **A biblioteca termina na telemetria.** Ela emite métricas pelo Micrometer e pelo OpenTelemetry; dashboards e alertas
  são do Grafana e afins.
- **O que um processador de anotações vê.** Um processador que roda no javac e no ecj, como este é testado, vê
  assinaturas, não corpos de métodos, e não consegue listar os recursos das suas dependências. Qual método protegido
  chama qual é descoberto então em tempo de execução, nunca na compilação.

## 1.x: o motor de execução :id=line-1

Feito: as oito policies, sync, async e Reactor ([policies](policies/README.md)); sua semântica fixada por testes (o que
é uma tentativa, o que é repetido, um timeout por tentativa ou em volta do retry, o que é cancelado, o que um breaker
registra); bundles e `@PolicyOrder` (1.3.0); orçamentos de tempo, o manifesto, os deadlines e as tarefas marcadas como
feitas abaixo (1.4.0). *Feito para 1.4.0* quer dizer mesclado na `main` e lançado na 1.4.0, planejada para 1º de
janeiro de 2027; até essa versão estar no Maven Central, está só nos snapshots.

O que resta para a 1.x, compatível com ela. As tarefas das seções abaixo também saem aqui primeiro, como opt-in: a
coluna *Sai* do 2.0 e a introdução da 2.x dizem quando.

| ID | Tarefa | Feita quando |
|---|---|---|
| R1-TEST-1 | **Feito para 1.4.0** (#284). A documentação diz o que os testes provam: cancelar uma chamada async chega ao delegado (`design.md`), o número da camada do timeout e o timeout em volta de todo o retry (`policies/timeout.md`) | As páginas batem com os testes, em todos os idiomas |
| R1-TEST-2 | **Feito para 1.4.0** (#282). Um teste roda a mesma operação com falha com o breaker dentro e fora do retry | Registra três falhas dentro, uma fora |
| R2-METRICS-1 | **Feito para 1.4.0** (#282). O teste de aceitação nos dois módulos de métricas: uma operação falha duas vezes e tem sucesso na terceira tentativa | Uma chamada lógica, três tentativas e um sucesso podem ser lidos nas métricas |
| R2-METRICS-2 | **Feito para 1.4.0** (#298). As tentativas são uma métrica própria, adicionada ao lado das métricas existentes: a duração de cada tentativa com seu número, separada da chamada lógica, como o Polly as informa (o OpenTelemetry não tem convenção para isso além de `http.request.resend_count` no HTTP). Retries síncronos gerados antes desta tarefa não informam tentativas. Assíncronos, Mono/Flux e Pipeline informam. Feito para as tentativas do retry; as tentativas do hedge ficam para a 1.5 ([design](design.md#attempt-metrics)) | O teste de aceitação lê três tentativas sem fórmula; nenhuma métrica muda |
| R2-METRICS-3 | **Feito para 1.4.0** (#283). O contrato de métricas lista cada transição e cada motivo pelo qual um retry ou um hedge desiste | `contract/metrics.txt` os tem |
| R2-POLICY-1 | **Feito para 1.4.0** (#294). Um timeout por tentativa e um limite para a operação inteira no mesmo método: `@Timeout(value, total)`, construído sobre os [deadlines](guides/deadlines.md). Dentro do deadline, um timeout espera o menor entre o seu valor e o tempo que resta, e o retry começa mais uma tentativa enquanto resta tempo depois da sua espera, mesmo menos do que uma tentativa inteira precisa: o deadline então corta essa tentativa. Uma regra que não começa nenhuma tentativa a menos que ela possa terminar a tempo não é da 1.4.0; é proposta no R3-ADAPT-1. `@Retry(maxDuration = …)` continua limitando a operação sem interromper uma tentativa que já começou ([timeout](policies/timeout.md#total)). Não em `Mono` e `Flux` ([R4C-ASY-005](errors.md#r4c-asy-005)) | Testes com um `ManualClock`, e o pior caso do orçamento de tempo o conhece |
| R2-POLICY-2 | **Feito para 1.4.0** (#292). `Pipeline` aceita uma ordem, como `@PolicyOrder` | `Pipeline` e o código gerado se comportam igual em qualquer ordem |
| R2-COMPILER-1 | **Feito para 1.4.0** (#285). Cada erro de compilação diz como corrigi-lo, ou aponta para sua seção na referência de erros | Um teste verifica cada código |
| R2-COMPILER-2 | **Notas.** O processador informa como nota, não como erro, um achado que o projeto não pediu para impor; hoje ele só informa erros. Uma opção, com o nome que seu pull request decidir, transforma as notas em erros | Um teste mostra uma nota com a qual o build passa, e a opção fazendo-o falhar |
| R2-CONTRACT-1 | **O contrato.** `@ResilienceContract(maxLatency, maxAttempts, maxConcurrency, sideEffects)` diz o que um método espera das suas policies, com as unidades e exclusões de [o que um contrato conta](#contract-semantics). É verificado na compilação com os valores que o processador conhece (os escritos e os padrões embutidos), e de novo na criação de uma instância com a sua configuração efetiva, como os orçamentos de tempo ([R4C-REG-010](errors.md#r4c-reg-010)): as configurações que governam o tratamento de falhas muitas vezes nunca são verificadas até que uma falha as execute (PCheck). `@TimeBudget` fica como sua forma curta para `maxLatency`. **`maxLatency`** limita a espera do chamador, não o trabalho que continua depois que um timeout o cancela. **`maxAttempts`** conta as tentativas que o retry ou o hedge do próprio método pode começar; retries numa biblioteca cliente, num proxy ou no serviço por trás não são vistos, e contá-los exige evidência que o plano não tem, como uma declaração do time ou traces. **`maxConcurrency`** conta as tentativas em voo numa instância, não na frota: N réplicas admitem até N vezes o limite. Uma cláusula que não pode ser provada falha, e quebrar uma faz falhar o build ou a criação da instância: o time pediu isso | Os [casos resolvidos](#contract-cases) são testes, entre eles: três tentativas com um deadline de 500 ms quebram `maxAttempts = 2` por uma falha precoce, embora o tempo caiba; um bulkhead fora de um hedge quebra `maxConcurrency`; um `config` com nome que sobe as tentativas falha na criação da instância |
| R2-CONTRACT-2 | **Efeitos colaterais.** `sideEffects` é `NONE`, `IDEMPOTENT`, `NON_IDEMPOTENT` ou, por padrão, `UNKNOWN`, como o `idempotency_level` do protobuf. Um retry ou um hedge num método `NON_IDEMPOTENT` faz o build falhar; um retry num método cujo contrato o deixa `UNKNOWN` recebe uma nota (R2-COMPILER-2). Um hedge já declara o seu método idempotente | Um hedge num método `NON_IDEMPOTENT` falha; um retry num `UNKNOWN` passa com uma nota |
| R2-CONTRACT-3 | **Contratos num `Pipeline`**, com a semântica do R2-CONTRACT-1. Um `Pipeline` é construído em tempo de execução e o processador nunca o vê, então as suas cláusulas só podem ser verificadas quando ele é construído; esta é uma tarefa própria, e até que seja feita um `Pipeline` não tem contrato | Um `Pipeline` e o código gerado com as mesmas camadas dão o mesmo resultado em cada [caso resolvido](#contract-cases) |

## 2.0: o plano como produto :id=line-2

O plano deixa de ser um JSON opt-in e passa a ser o contrato entre o código, o build e a telemetria. Há dois planos: o
que o compilador escreve, com o que as anotações dizem, e o que uma instância tem depois de resolvida sua configuração,
que só existe em tempo de execução.

| ID | Tarefa | Sai | Feita quando |
|---|---|---|---|
| R2-PLAN-1 | **O plano compilado**, escrito para cada tipo protegido: a ordem efetiva, os valores escritos, o pior caso, o contrato e a margem de cada cláusula, a chave de cada policy (seu tipo e sua chave no registro) e se a configuração ainda pode mudar cada policy (um `config` com nome, chaves de configuração). Sem valores padrão: um padrão que muda reescreveria todos os planos numa atualização ([design](design.md#manifest)); em vez disso o plano nomeia o seu ruleset, para que os seus valores calculados possam ser reproduzidos ([três tipos de valores](#plan-values)). Seu formato é documentado para que modelos de filas e simuladores, que estudam o que o plano não estuda, possam lê-lo | 1.x opt-in, 2.0 padrão | O formato do plano é documentado e verificado por um teste de contrato |
| R2-PLAN-2 | **Uma verificação do plano** para qualquer build: uma asserção do `testkit` compara os planos de um projeto com uma base guardada no repositório e nomeia cada mudança ("`search`: pior caso 3.6s → 7.2s"). Um projeto também pode rodá-la no CI sobre os planos resolvidos da configuração de um deployment (R2-PLAN-3), para que uma mudança nessas propriedades seja revisada como uma mudança no código: mudanças de configuração causam falhas que os testes com a configuração padrão não pegam (ctest). Ela só vê as configurações que o CI lhe dá; a verificação na criação de uma instância cobre o resto. Ela nunca lista um class path: as suas entradas são explícitas, e uma entrada incompleta falha ([o que uma verificação do plano prova](#plan-semantics)) | 1.x opt-in, sobre o manifesto atual | Uma mudança de policy no código, ou na configuração de um deployment que o CI verifica, faz a verificação falhar até que a base seja atualizada no mesmo pull request |
| R2-PLAN-3 | **O plano resolvido**: os valores que uma instância tem depois de criada, tirados do seu snapshot, legíveis pelo registro e pelos endpoints, ao lado do plano compilado | 1.x opt-in | Um teste mostra nos dois planos um valor configurado diferente da anotação |
| R2-METRICS-4 | A tag `name` de cada métrica é uma chave do registro que está no plano, ligada por tipo e chave. A ligação é de um para muitos: uma chave compartilhada por `name` leva a cada método que a usa ([três identidades](#telemetry-identity)) | 1.x | Um teste junta as métricas de um exemplo em execução ao seu plano, incluindo dois métodos que compartilham um retry |

O que o 2.0 quebra, a única mudança incompatível com a 1.x:

- O manifesto passa a ser o plano compilado: escrito por padrão, ainda em JSON, com um `format` novo.
  `-Ar4c.manifest=false` continua a desligá-lo, e o guia de migração lista o que muda entre os formatos 1 e 2.

O que o 2.0 mantém, por decisão:

- O código gerado por um processador 1.x roda num runtime 2.x. Isso mantém, durante toda a linha 2.x, os membros de
  `dev.resilience4cata.generated` e os builders de configuração que o código gerado chama. Classes geradas antes da
  1.4.0 não informam contagens de chamadas, retries síncronos gerados antes do R2-METRICS-2 não informam tentativas (os
  assíncronos, Mono/Flux e Pipeline informam), e uma biblioteca sem plano fica fora da análise da 2.x.
- Os nomes e tags das métricas. Métricas novas, como a de tentativas, são adicionadas na 1.x; o 2.0 não remove
  nenhuma, então dashboards e alertas continuam funcionando.
- Todo o resto que a [compatibilidade](reference/compatibility.md) lista: as anotações, as chaves de configuração, a
  API Java, os códigos de erro, o JSON dos endpoints, as propriedades das integrações e o Java 21 como mínimo.

### Quando o 2.0 começa :id=gate-2

O dono revisa o estado do plano cerca de seis meses depois da 1.4.0 (meados de 2027). Isso é uma revisão, não uma data
de release: o 2.0.0 é publicado quando as suas condições são cumpridas, e nunca porque uma data chegou. Três passos têm
os seus próprios pré-requisitos:

| Passo | O que permite | Pré-requisitos |
|---|---|---|
| Trabalho de prévia na 1.x | Campos novos do manifesto, APIs `@Experimental`, verificações opt-in | A semântica desta página, e o design da tarefa aprovado no seu pull request |
| Mudar o padrão, num branch do 2.0 | Escrever o plano por padrão, formato 2 | Todas as condições técnicas abaixo |
| Lançar o 2.0.0 | Publicar a major | As condições técnicas, e a adoção da verificação do plano ou uma decisão registrada do dono ([abaixo](#gate-2-decision)) |

**Condições técnicas.** Todas precisam passar:

- **Migração do formato.** Uma verificação do plano lê os formatos 1 e 2, um teste compara uma base guardada no
  repositório na 1.x com um build do 2.0, e o guia de migração lista cada campo que muda
  ([formato do plano](#plan-format)).
- **O opt-in foi usado.** Os campos do plano saíram numa versão minor 1.x lançada e deixaram a prévia.
- **Verificações reproduzíveis.** Os [casos resolvidos](#plan-cases) da verificação do plano passam: um build limpo e
  um incremental escrevem os mesmos bytes, no javac e no ECJ.
- **Sem regressão com as funcionalidades desligadas.** Com o plano escrito por padrão, o código gerado e o gate de
  alocação não mudam, e os números de JMH das policies, com uma e quatro threads, são medidos antes e depois em ARM e
  em x86 (a comparação em x86 ainda aberta no [plan-1.0](plan-1.0.md#after-10)). Os testes de falhas e cancelamentos
  sob uma carga open-loop, nas duas máquinas, se comportam como antes. Isso é evidência de qualidade, não metas:
  nenhum multiplicador contra outra biblioteca é uma condição.

**Adoção.** Um sinal é obrigatório, os outros informam a revisão:

- *Obrigatório:* pelo menos três projetos de fora deste repositório usam a verificação do plano (R2-PLAN-2), vistos em
  código público ou informados pelo seu time com permissão para contá-los. Um piloto privado pode ficar anônimo ("um
  time de pagamentos"), só com o seu consentimento.
- *Informativos:* organizações que usam o resilience4cata num piloto ou em produção; pessoas que não o dono que abrem
  issues ou discussões, contadas por autor, não por issue, deixando de fora bots e issues automáticas; uma segunda
  pessoa com permissão de merge ou de release; um bug ou incidente informado que o plano ou sua análise teriam
  detectado, numa das classes que os estudos abaixo contam (um timeout ausente ou mal usado, um retry sem limite, um
  retry de uma operação que não é seguro repetir, configurações que se contradizem, um fallback que falha junto com o
  que protege).

#### A decisão :id=gate-2-decision

A decisão é escrita numa issue do GitHub aberta para a revisão, com a evidência vista para cada condição e cada sinal.
Sem as condições técnicas, o 2.0 não começa. Com elas e sem a adoção obrigatória, o dono decide: lançar, com os motivos
escritos nessa issue, ou adiar, com o plano continuando opt-in na 1.x e a próxima revisão marcada ali. Enquanto isso, a
1.x continua recebendo funcionalidades compatíveis; o seu [suporte](reference/support.md) não muda.

### Em que ordem :id=delivery-order

Cada passo precisa dos anteriores. O trabalho fora deste caminho sai em versões minor compatíveis quando a sua própria
evidência o justifica.

| Passo | Tarefas | Precisa de |
|---|---|---|
| 1. Terminar a 1.4.0 | As tarefas marcadas como feitas na [1.x](#line-1) | — |
| 2. Semântica e notas | [Contratos](#contract-semantics), [verificações do plano](#plan-semantics) e [telemetria](#telemetry-semantics), escritos; notas, R2-COMPILER-2 | 1 |
| 3. Contrato opt-in e plano compilado | R2-CONTRACT-1, R2-CONTRACT-2 (as suas notas precisam do R2-COMPILER-2), R2-PLAN-1 | 2 |
| 4. Uma verificação da base no CI | R2-PLAN-2 sobre planos compilados | R2-PLAN-1 |
| 5. Verificações de deployment | R2-PLAN-3, R2-PLAN-2 sobre planos resolvidos, R2-METRICS-4 | 4 |
| 6. Conformidade observada | R3-ANALYSIS-4, R3-TRACE-2, com os seus [pré-requisitos](#telemetry-conformance) | 5 |
| 7. O plano por padrão | 2.0, formato 2 | As [condições](#gate-2) |

A adaptação e o replay (R3-ADAPT-1 ao R3-ADAPT-4), os valores derivados (R3-DERIVE-1) e a simulação (R3-SIM-1) vêm
depois do passo 4 em versões minor 2.x, cada um quando a sua própria evidência o justifica, e nunca seguram o 2.0. Os
contratos num `Pipeline` (R2-CONTRACT-3) vêm depois do passo 3.

## 2.x: raciocinar sobre o sistema :id=line-3

O compilador explica consequências, não só erros. Este trabalho evolui em versões minor 2.x, compatíveis com o 2.0; os
IDs mantêm o seu prefixo `R3`, e um 3.0 só é feito se uma destas tarefas precisar de uma quebra, listada aqui antes de o
seu trabalho começar. As verificações estão listadas na ordem da sua evidência; cada uma sai primeiro como nota opt-in
na 1.x ou na 2.x. Quando um método tem contrato, uma verificação se mede contra a sua cláusula e uma violação faz o
build falhar; sem contrato, a verificação é uma nota.

| ID | Tarefa | Evidência | Feita quando |
|---|---|---|---|
| R3-ANALYSIS-2 | **Carga.** O plano diz quantas chamadas o serviço por trás de um método pode receber por chamada lógica a partir das policies do próprio método: as tentativas do seu retry ou do seu hedge (nunca os dois no mesmo método), contadas como `maxAttempts` as conta. Retries numa biblioteca cliente, num proxy ou no serviço não entram na contagem | Retries em várias camadas se multiplicam: o livro de SRE e a AWS mostram 64× e 243×. Nos incidentes metaestáveis estudados, a policy de retry é o efeito mais comum que mantém uma falha em andamento; uma policy de no máximo dois retries amplifica o trabalho no máximo três vezes, e uma sem limite não deixa ao sistema nenhuma região estável (Huang et al.) | Casos conhecidos dão números conhecidos nos testes do plano, incluindo uma falha precoce que um deadline não corta |
| R3-ANALYSIS-5 | **Orçamentos.** Um retry ou um hedge sem orçamento de carga é informado, antes da falta de jitter: o backoff espalha os retries mas não limita sua carga | Os bugs de retry se dividem quase por igual entre se, quando e como repetir; limites e esperas ausentes são um terço deles, e a maior parte do que os verificadores do WASABI encontram (Stoica et al.). O backoff deteve a maioria dos ciclos viciosos reproduzidos, mas não depois que o seu teto é atingido (Qian et al.), e não reduz a carga quando os clientes são muitos e independentes (Brooker); o gRPC limita os retries com tokens | Um retry sem orçamento recebe uma nota; um com orçamento, não |
| R3-ANALYSIS-1 | **Tempo.** Toda chamada remota tem um timeout; um timeout por tentativa cabe no limite da operação inteira; quando um limite externo corta o que as policies internas poderiam levar, o build diz isso, com a soma e o corte. As configurações que precisam ser coerentes formam um catálogo, cada uma com um ID, um teste e um código de erro: a janela de um breaker pelo menos o dobro do timeout por tentativa, como o handler padrão de resiliência HTTP do .NET verifica; o atraso de um hedge menor que o timeout por tentativa; a espera de um bulkhead ou de um rate limiter menor que o timeout em volta dele; o limiar de chamada lenta de um breaker não maior que o timeout | 78% dos bugs de timeout estudados em sistemas de nuvem são timeouts ausentes ou mal usados (Dai et al.). Dependências entre configurações são comuns e raramente documentadas (cDep); 48% das falhas parciais estudadas deixam uma função travada (Lou et al.) | O exemplo acima informa 700 ms possíveis e um corte em 500 ms, e cada regra do catálogo tem um exemplo que falha |
| R3-ANALYSIS-3 | **Semântica.** O plano diz o que cada policy observa conforme seu lugar: um breaker que registra cada tentativa ou a operação inteira, um fallback que esconde uma rejeição. Um fallback que chama a mesma dependência que o método que protege é informado quando o seu destino é declarado, já que o processador não consegue ler corpos de métodos | A maioria das falhas catastróficas vem de erros não fatais mal tratados (Yuan et al.); fallbacks para o mesmo servidor e timeouts mal configurados em chamadas aninhadas estão entre os bugs que a injeção de falhas no nível de serviço reproduz (Filibuster) | Os valores mudam com `@PolicyOrder` |
| R3-ANALYSIS-4 | **Entre métodos, em tempo de execução.** Com os deadlines da 1.4.0, uma chamada protegida feita dentro de outra é vista quando acontece: o contexto em processo leva a chamada externa, então sua profundidade e as tentativas que ela multiplica são informadas como métrica, e cada tentativa pode ser contada em relação à chamada original. Os seus pré-requisitos estão listados em [conformidade por chamada](#telemetry-conformance): o contexto deve chegar à chamada aninhada, síncrona, assíncrona e Reactor, e a contagem é opt-in com um custo medido. Vê chamadas dentro de um processo; os arquivos do plano sozinhos não dão nenhuma topologia entre serviços, mas o plano pode ser exportado como grafo de chamadas para ferramentas que veem a rede e o mesh | Retries em camadas entre serviços são o caso mais caro acima; o processador não consegue ver qual método chama qual | Um exemplo com dois tipos protegidos informa um retry aninhado em tempo de execução, com as tentativas de uma chamada original |
| R3-DERIVE-1 | **Valores derivados.** Com um contrato, um valor não escrito que decorre dele por aritmética é derivado e impresso no plano como se estivesse escrito: com `maxLatency = "300ms"`, duas tentativas com uma espera de 50 ms dão a um `@Timeout` sem valor (300 − 50) / 2 = 125 ms cada. Um timeout derivado vem com uma nota de que deve ficar acima da latência de cauda medida do serviço: mais tentativas sob o mesmo `maxLatency` o encurtam, e um timeout curto inicia a amplificação mais cedo (Huang et al.). Um valor que precisa de dados, como o atraso de um hedge a partir da latência ou as tentativas a partir de uma meta de disponibilidade, não é derivado | Bons timeouts vêm de percentis medidos, como o p99.9 do serviço (Brooker), que um compilador não vê; a aritmética ele consegue fazer | O plano mostra um valor derivado com a sua nota, e uma mudança no contrato o muda |
| R3-ADAPT-1 | **Adaptação dentro do contrato.** Em tempo de execução, uma policy se move só dentro do que o plano permite: pula uma tentativa que não consegue terminar antes do deadline (mais estrito que o deadline da 1.4.0, que começa uma tentativa enquanto resta algum tempo, R2-POLICY-1), para de tentar de novo quando o seu orçamento acaba, e um adaptive limit se move entre o seu `minLimit` e o seu teto, o `maxConcurrency` do contrato ou, sem contrato, o seu próprio `maxLimit`, com os algoritmos que já tem (Gradient2, com sua média exponencial, e AIMD). Cada decisão é um evento e uma métrica. Um limite vale para uma instância: muitas instâncias nos seus limites ainda podem sobrecarregar o serviço por trás, o que só o controle de admissão nesse serviço limita (Breakwater), e limites guiados pela latência não prometem ser justos entre instâncias (Arun et al.) | O gRPC limita todas as tentativas pelo deadline da chamada; o gRPC, o Finagle e os SDKs da AWS limitam os retries com tokens. A AWS não recomenda o seu modo de retry adaptativo como padrão geral, e breakers podem oscilar (Brooker) | Testes com um `ManualClock`: um adaptive limit nunca passa do seu teto, e uma tentativa pulada não conta como chamada |
| R3-ADAPT-2 | **Modo sombra.** Um adaptive limit calcula o seu limite e o informa sem aplicá-lo: "teria baixado o limite para 60" é um evento e uma métrica, enquanto as chamadas seguem com a policy ativa. Um limite sombra nunca vê o efeito das suas próprias decisões, então mostra quando e em que direção o controlador agiria, não o limite em que se estabilizaria | Um time vê o que um controlador faria antes que ele rejeite uma chamada; decisões avaliadas sem o seu feedback podem diferir muito das mesmas decisões em produção (Lécuyer et al.) | Um teste mostra o limite sombra caindo sob carga sem que nenhuma chamada seja rejeitada |
| R3-ADAPT-3 | **Replay.** O `testkit` executa um algoritmo de limite sobre uma série gravada de observações por janela (latência média e mínima, vazão, chamadas em andamento, quedas), com um `ManualClock`, e lista cada decisão e se ela ficou dentro do contrato. Reexecutar o algoritmo gravado verifica que ele é determinístico. Comparar outro só vale até a primeira janela em que a sua decisão difere da gravada, já que uma decisão diferente teria mudado as observações seguintes; o replay nomeia essa janela. Gravar custa um evento por janela, opt-in. O que uma mudança faria com a latência, e as decisões depois dessa janela, ainda precisam de um teste controlado | A avaliação guiada por traces supõe que o algoritmo não muda o trace, e fica enviesada quando muda (CausalSim); esquemas que pareciam melhores em simulação não superaram uma base simples quando implantados (Puffer) | Um replay do algoritmo gravado reproduz as suas decisões uma a uma; um replay de outro nomeia a primeira janela em que divergem |
| R3-ADAPT-4 | **Algoritmos próprios de um time.** Uma interface pública para algoritmos de limite (`ResilienceAlgorithm`; o nome é decidido no seu pull request), `@Experimental`, chamada uma vez por janela e nunca numa chamada. A biblioteca continua limitando o seu resultado entre `minLimit` e o teto, e mantém o último limite bom quando o algoritmo lança uma exceção ou perde a sua janela, então um time pode testar um PID ou outro controlador sem que a biblioteca o prometa | O concurrency-limits da Netflix expõe seus algoritmos por meio de uma interface `Limit`; controladores aprendidos não podem ser totalmente validados offline, então seus limites são impostos em tempo de execução (SOL) | Um algoritmo escrito num teste roda em modo sombra e num replay, um resultado acima do teto é limitado, e um que lança uma exceção mantém o último limite bom |
| R3-SIM-1 | **O pior caso, reproduzido.** O `testkit` roda o código gerado de um tipo contra uma implementação que falha, escrita pelo teste, com um `ManualClock`, e lista a linha do tempo: cada tentativa, espera e corte. Constrói uma testemunha para cada pior caso, a espera mais longa e o maior número de tentativas, a partir do [modelo](#replay-model) de resultados e esperas, como faz a injeção de falhas no nível de serviço (Filibuster), e pode buscar nesse modelo finito dentro de limites declarados, informando uma execução como completa, truncada ou um contraexemplo ([o que um replay prova](#replay-semantics)). Uma testemunha mostra que um valor é atingido; só o limite aritmético cobre toda execução. Não simula carga nem quedas, que dependem de um tráfego que o plano não tem | Falhas metaestáveis dependem da carga, do número de clientes e de ciclos entre serviços, e acontecem sem nenhum bug no código (Isaacs et al.) | Para o exemplo acima, duas testemunhas separadas: 500 ms com duas tentativas, e três tentativas; nenhuma execução reproduzida passa do limite aritmético; uma busca que atinge o seu limite se informa como truncada |
| R3-TRACE-1 | **Rastreabilidade.** Para uma operação de `examples`: a policy declarada, o que o compilador verificou, o plano, o código gerado, o teste e as métricas, ligados pela sua chave no registro | — | Um teste cruza os seis passos |
| R3-TRACE-2 | **Conformidade.** Uma asserção do `testkit` de que as tentativas e a latência observadas ficam dentro do que o plano permite; em produção, a mesma comparação sobre métricas e traces encontra amplificação que nenhum orçamento limita. As métricas dão totais, que não conseguem provar um máximo nem um percentil; um limite por chamada original exige as suas tentativas correlacionadas, como no R3-ANALYSIS-4, e só um teste ou um trace completo pode mostrá-lo ([conformidade por chamada](#telemetry-conformance)) | O que os chamadores observam pode diferir do que os health checks informam (gray failure) | Um limite ultrapassado faz o teste falhar com os números do plano e o primeiro passo que saiu do plano; um teste que viu só algumas chamadas diz quantas |

O que o 3.0 quebraria: nada planejado. O trabalho acima sai em versões minor 2.x, e o 3.0 só é feito se alguma delas
precisar de uma quebra.

## Fora de escopo :id=out-of-scope

- Dashboards e alertas.
- Mudar a configuração em tempo de execução ([não planejado](roadmap.md#not-planned)).
- Proxies, agentes, weaving de bytecode ou reflexão.
- Ler corpos de métodos ou construir um grafo de chamadas na compilação.
- Simular carga ou quedas: as ferramentas de caos e de teste de carga fazem isso com tráfego real.
- Policies sintetizadas a partir de objetivos, como uma meta de disponibilidade: quando as falhas são correlacionadas,
  os retries acrescentam carga e não disponibilidade, e bons valores precisam da latência, da taxa de erro e da
  capacidade do serviço por trás. Os números próprios de um time vão em [bundles](guides/bundles.md).
- Uma adaptação que acrescenta trabalho ou se ajusta sozinha rumo a um objetivo, como a chance estimada de uma
  tentativa dar certo.
- Escolher um conjunto de policies em tempo de execução: as camadas são compiladas, e a configuração muda só os seus
  valores.
- Controladores PID ou preditivos por modelo embutidos. O controle por realimentação de um limite de concorrência está
  publicado (Diao et al., Hellerstein et al.), mas cada projeto depende de um modelo identificado para um sistema, e as
  suas garantias valem perto desse modelo; a biblioteca não tem nenhum, e por isso controladores de sobrecarga como o
  do SEDA escolheram AIMD (Welsh e Culler). Um time pode conectar o seu (R3-ADAPT-4).
- Um solver de restrições: as cláusulas do contrato são verificadas com aritmética.
- Modelos de filas, Monte Carlo e simulação de um sistema. São a ferramenta para as falhas metaestáveis (Isaacs et
  al.), mas os seus resultados dependem de taxas e distribuições que a biblioteca não tem. O formato documentado do
  plano é a sua entrada (R2-PLAN-1); o R3-SIM-1 enumera o pior caso de uma chamada.

## Fontes :id=sources

Indústria:

- Google, *Site Reliability Engineering*, "Addressing Cascading Failures":
  https://sre.google/sre-book/addressing-cascading-failures/
- M. Brooker, "Timeouts, retries and backoff with jitter", Amazon Builders' Library:
  https://builder.aws.com/content/3EumjoZascWd1oZiEgL8ORlv3qE/timeouts-retries-and-backoff-with-jitter
- M. Brooker, "Fixing retries with token buckets and circuit breakers" e "What is backoff for?":
  https://brooker.co.za/blog/2022/02/28/retries.html e https://brooker.co.za/blog/2022/08/11/backoff.html
- gRPC A6, retries do cliente e a sua limitação: https://github.com/grpc/proposal/blob/master/A6-client-retries.md
- A telemetria do Polly e o handler de resiliência HTTP do .NET: https://www.pollydocs.org/advanced/telemetry.html
  e https://learn.microsoft.com/en-us/dotnet/core/resilience/http-resilience
- As verificações do handler padrão de resiliência HTTP do .NET, no seu código:
  https://source.dot.net/Microsoft.Extensions.Http.Resilience/Resilience/Internal/Validators/HttpStandardResilienceOptionsCustomValidator.cs.html
- protobuf, `MethodOptions.idempotency_level`:
  https://protobuf.dev/reference/java/api-docs/com/google/protobuf/DescriptorProtos.MethodOptions.IdempotencyLevel.html
- Os modos de retry dos SDKs da AWS, e quando o modo adaptativo não é recomendado:
  https://docs.aws.amazon.com/sdkref/latest/guide/feature-retry-behavior.html e
  https://docs.aws.amazon.com/general/latest/gr/api-retries.html
- concurrency-limits da Netflix, Gradient2, AIMD e a interface `Limit`: https://github.com/Netflix/concurrency-limits
- Finagle, orçamentos de retries e timeouts: https://twitter.github.io/finagle/guide/Clients.html
- Convenções semânticas HTTP do OpenTelemetry (`http.request.resend_count`):
  https://opentelemetry.io/docs/specs/semconv/http/http-spans/

Pesquisa:

- L. Huang et al., "Metastable Failures in the Wild", OSDI 2022:
  https://www.usenix.org/conference/osdi22/presentation/huang-lexiang
- R. Isaacs, P. Alvaro et al., "Analyzing Metastable Failures", HotOS 2025:
  https://doi.org/10.1145/3713082.3730380
- B. Stoica et al., "If At First You Don't Succeed, Try, Try, Again…?" (WASABI), SOSP 2024: https://doi.org/10.1145/3694715.3695971 e
  https://github.com/bastoica/wasabi
- Y. Qian, W. Fan, L. Tan, Y. Zhang, "Vicious Cycles in Distributed Software Systems", ASE 2023:
  https://www.cs.purdue.edu/homes/lintan/publications/vc-ase23.pdf
- T. Dai, J. He, X. Gu, S. Lu, "Understanding Real-World Timeout Problems in Cloud Server Systems", IC2E 2018:
  https://tingdai.github.io/files/understanding_IC2E18.pdf
- J. He, T. Dai, X. Gu, TFix+, bugs de timeout corrigidos por uma análise drill-down: https://arxiv.org/abs/2110.04101
- C. Lou, P. Huang, S. Smith, "Understanding, Detecting and Localizing Partial Failures in Large System Software",
  NSDI 2020: https://www.usenix.org/conference/nsdi20/presentation/lou
- P. Huang et al., "Gray Failure: The Achilles' Heel of Cloud-Scale Systems", HotOS 2017:
  https://doi.org/10.1145/3102980.3103005
- D. Yuan et al., "Simple Testing Can Prevent Most Critical Failures", OSDI 2014:
  https://www.usenix.org/conference/osdi14/technical-sessions/presentation/yuan
- T. Xu et al., "Early Detection of Configuration Errors to Reduce Failure Damage" (PCheck), OSDI 2016:
  https://www.usenix.org/conference/osdi16/technical-sessions/presentation/xu
- X. Sun et al., "Testing Configuration Changes in Context to Prevent Production Failures" (ctest), OSDI 2020:
  https://www.usenix.org/conference/osdi20/presentation/sun
- Q. Chen et al., "Understanding and Discovering Software Configuration Dependencies in Cloud and Datacenter Systems"
  (cDep), ESEC/FSE 2020: https://tianyin.github.io/pub/cdep.pdf
- C. S. Meiklejohn et al., "Service-Level Fault Injection Testing" (Filibuster), SoCC 2021:
  https://doi.org/10.1145/3472883.3487005
- I. Cho et al., "Overload Control for µs-scale RPCs with Breakwater", OSDI 2020:
  https://www.usenix.org/conference/osdi20/presentation/cho
- V. Arun, M. Alizadeh, H. Balakrishnan, "Starvation in End-to-End Congestion Control", SIGCOMM 2022:
  https://people.csail.mit.edu/venkatar/cc-starvation.pdf
- M. Welsh, D. Culler, "Adaptive Overload Control for Busy Internet Servers", USITS 2003:
  https://www.usenix.org/legacy/event/usits03/tech/full_papers/welsh/welsh_html/usits.html
- Y. Diao et al., "Using MIMO Feedback Control to Enforce Policies for Interrelated Metrics With Application to the
  Apache Web Server", NOMS 2002: https://cs.uwaterloo.ca/~brecht/servers/readings-new/noms2002_MIMO.pdf
- J. L. Hellerstein, Y. Diao, S. Parekh, D. M. Tilbury, *Feedback Control of Computing Systems*, Wiley-IEEE Press, 2004.
- M. Lécuyer et al., "Harvesting Randomness to Optimize Distributed Systems", HotNets 2017:
  https://sidsen.azurewebsites.net/papers/harvest-hotnets17.pdf
- A. Alomar et al., "CausalSim: A Causal Framework for Unbiased Trace-Driven Simulation", NSDI 2023:
  https://www.usenix.org/conference/nsdi23/presentation/alomar
- F. Y. Yan et al., "Learning in situ: a randomized experiment in video streaming" (Puffer), NSDI 2020:
  https://www.usenix.org/conference/nsdi20/presentation/yan
- Y. Wang et al., "SOL: Safe On-Node Learning in Cloud Platforms", ASPLOS 2022: https://arxiv.org/abs/2201.10477
