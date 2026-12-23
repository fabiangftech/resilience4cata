# Como é testado

O que é verificado antes e depois de uma mudança chegar a `main`, o que cada verificação confirma e o que os pipelines relataram. Cada número desta página vem de uma execução do GitHub Actions, da análise de `main` no SonarCloud ou de uma execução de benchmarks na AWS. Nenhum vem da máquina de um desenvolvedor. Os dados são de 2026-12-01.

Cada verificação é um comando do Gradle que também roda localmente. Os arquivos de workflow em `.github/workflows/` trazem o comando no início.

## Visão geral :id=summary

| Verificação | O que confirma | Quando |
|---|---|---|
| [build](#build) | Os testes de cada módulo no JDK 21 e 25, o javadoc, e o código gerado pelo processador da última versão sobre o runtime novo | Cada PR e merge |
| [alloc-gate](#alloc-gate) | Os bytes alocados por chamada ficam dentro do orçamento (0 B/op nos caminhos síncronos de sucesso e de rejeição) | Cada PR e merge |
| [sonar](#sonar) | Cobertura e análise estática | Cada PR e merge |
| [consumer](#consumer) | Os artefatos publicados, instalados como um usuário faria, com Gradle e com Maven | PRs e merges que mudam o que é publicado |
| [native](#native) | Quatro aplicações compiladas para native images do GraalVM, com os testes executados dentro das imagens | PRs que tocam o runtime, cada merge, toda noite |
| [stress](#stress) | As políticas lock-free sob jcstress, em x86 e ARM | Cada merge, toda noite; execuções mais longas toda semana |
| [fuzz](#fuzz) | Os testes de modelo e de fuzz com seed, com seeds novas | Toda noite |
| [platforms](#platforms) | O build completo no Windows (e no macOS à mão), no JDK mais recente e no próximo JDK early-access | Toda semana |
| [canary](#canary) | Os checks dos módulos de frameworks nas releases mais novas de Spring Boot, Micronaut e Quarkus, antes que o projeto as adote | Toda semana |
| [mutation](#mutation) | Se os testes do core, do processor, do config e do reactor detectam as mudanças que o PIT faz no código deles | Toda semana |
| [soak](#soak) | Duas horas de carga sobre as políticas, e uma hora sobre uma aplicação Spring Boot, uma Micronaut e uma Quarkus, procurando qualquer coisa que cresça | Toda semana |
| [Benchmarks na AWS](#aws) | Tempo e alocação por chamada contra o Resilience4j, caudas sob contenção, serviços com limite de CPU | Antes de uma versão, ou quando uma mudança toca um caminho quente |

## Em cada pull request e merge :id=per-change

### build :id=build

`./gradlew build -PtestJdk=<21|25>` compila cada módulo com `-Xlint:all -Werror` (inclusive o código gerado), executa os testes e gera o javadoc, uma vez no JDK 21 e outra no JDK 25. Um terceiro job, `generated code (last release)`, compila os testes de exemplo com o processador de anotações da última versão e os executa sobre o runtime novo. É a regra de [compatibilidade](reference/compatibility.md): o código gerado por `1.a` roda sobre `1.b`.

Os pipelines publicam os relatórios JUnit só quando um job falha. O conjunto completo mais recente é do job JDK 28 early-access de `platforms` em 2026-12-01 (commit `bd2ee17`), que executou todas as tarefas de teste (`--continue`). Testes por módulo:

| Módulo | Testes | O que cobrem |
|---|---:|---|
| `examples` | 2 150 | De ponta a ponta, com código gerado de verdade: cada política, `Mono` e `Flux`, os snippets da documentação, o TCK do Reactive Streams para os publishers gerados, BlockHound |
| `reactor` | 905 | Suporte a `Mono` e `Flux`, os operadores de `Pipeline`, o teste diferencial de um `Flux` de um elemento contra `Mono` |
| `core` | 484 | Cada política, incluindo os testes de modelo que comparam cada uma com um pequeno modelo de referência, seed após seed |
| `processor` | 222 | Geração de código, erros em tempo de compilação, o fuzz do processador |
| `spring` | 155 | Integração com Spring Boot |
| `config` | 146 | Propriedades, variáveis de ambiente e propriedades do sistema, o fuzz de configuração |
| `quarkus/it` | 116 | Extensão e aplicação Quarkus |
| `micronaut` | 105 | Integração com Micronaut |
| `testkit`, `junit`, `micrometer`, `opentelemetry`, `site`, `stress`, `native/*` | 146 | Utilitários de teste, métricas, o site de documentação, Lincheck e as aplicações nativas na JVM |
| **Total** | **4 429** | |

`reactor`, `spring`, `micronaut`, `junit` e `opentelemetry` executam seus testes uma segunda vez contra a versão mais antiga suportada do seu framework, o que leva a execução a 5 630 execuções de testes. 132 dos testes de `examples` são regras que o TCK do Reactive Streams declara não verificáveis, então são ignorados. Esses números são de antes de [#164](https://github.com/fabiangftech/resilience4cata/pull/164) e [#165](https://github.com/fabiangftech/resilience4cata/pull/165), que adicionaram 4 e 41 testes.

### alloc-gate :id=alloc-gate

`./gradlew :benchmark:allocationCheck` executa cada benchmark listado em `benchmark/allocation-budgets.properties` com o profiler de GC do JMH, em três forks (cinco para um benchmark cujos forks se dividem), e falha se um benchmark alocar seu orçamento ou mais por chamada. O tempo em runners compartilhados é ruído; os bytes por chamada não, então só os bytes bloqueiam. São 64 orçamentos, e 33 deles são de 0 B/op: todos os caminhos síncronos de sucesso e de rejeição. Os caminhos assíncronos alocam seus futures e têm orçamentos medidos. Como o gate funciona e por que usa três forks: [Gate de alocação](benchmarks.md#allocation-gate).

### sonar :id=sonar

`./gradlew classes :examples:testCodeCoverageReport sonar -Pcoverage` mede a cobertura dos testes unitários e de ponta a ponta e a envia ao [SonarCloud](https://sonarcloud.io/project/overview?id=fabiangftech_resilience4cata). A análise de `main` em `51bf47a` (2026-12-01):

| Medida | Valor |
|---|---:|
| Cobertura | 90,8 % |
| Cobertura de linhas | 94,5 % |
| Cobertura de branches | 84,7 % |
| Vulnerabilidades | 0 |
| Security hotspots | 0 |
| Quality gate | Aprovado |
| Linhas de código | 21 757 |

### consumer :id=consumer

`consumer/check.sh` publica cada módulo num diretório de staging local e verifica que o BOM lista exatamente o que é publicado. Depois compila e executa uma pequena aplicação que depende desses artefatos, com Gradle (class path e module path) e com Maven, com `-Xlint:all -Werror`. Os testes do build usam dependências de projeto, então esta é a única verificação que lê os POMs, os metadados de módulo do Gradle e o BOM. `release.yml` executa o mesmo script sobre o bundle antes de enviá-lo.

### native :id=native

Native images do GraalVM de quatro aplicações, com os testes executados dentro da imagem:

- a aplicação do guia do Quarkus (`quarkus:it`);
- uma aplicação Spring Boot e uma Micronaut (`native:spring`, `native:micronaut`): uma classe anotada, uma interface envolvida, configuração YAML, health, métricas, o endpoint, e métodos `Mono` e `Flux`;
- uma aplicação Java sem framework (`native:java`), que funciona só com os metadados da própria biblioteca.

Um quinto job, `native (footprint)`, mede o que a biblioteca acrescenta a uma imagem. Ele inicia cada imagem 10 vezes, ao lado da mesma aplicação compilada sem o resilience4cata. A execução noturna de 2026-11-30 (medianas):

| Aplicação | Imagem | Inicialização | RSS após iniciar | RSS após 2 000 requisições |
|---|---:|---:|---:|---:|
| Spring Boot, com menos sem | +1,9 MB | +16 ms | +9,2 MB | +7,0 MB |
| Micronaut, com menos sem | +1,9 MB | +10 ms | +4,7 MB | +2,6 MB |

O footprint é um relatório, não um gate. O que a medição inclui: [Footprint em native image](benchmarks.md#native-footprint).

### Outras verificações :id=other-checks

- **actionlint** verifica cada arquivo de workflow quando algum muda.
- **site** gera a documentação e verifica que cada página de cada idioma é renderizada e que cada link gerado aponta para uma página que existe.
- No `build`, o `DocsTest` verifica que cada bloco Java das páginas de usuário é compilado a partir de uma região marcada dos testes de exemplo, e que cada tradução tem as páginas e os ids dos títulos em inglês.

## Depois de cada merge e toda noite :id=nightly

### stress :id=stress

As políticas lock-free têm testes jcstress: 68 testes que executam as mesmas operações em várias threads ao mesmo tempo e verificam cada resultado que o modelo de memória permite. Eles rodam em x86 e em ARM. No x86, que é TSO, uma ordem de memória enfraquecida não pode falhar; o ARM reordena mais, e a biblioteca é ajustada para ele. Depois de cada merge em `main` e toda noite, em modo quick:

| Execução | Máquina | Resultados | Falhas |
|---|---|---:|---:|
| `main` em `8a88a39`, 2026-12-01 | x64 | 2 406 | 0 |
| | arm64 | 1 092 | 0 |

O `stress-default` executa o modo padrão toda semana, em três partes por máquina: cerca de 170 minutos por parte no x64 e 60 no ARM. A execução de 2026-11-28 teve 5 994 resultados no x64 e 2 700 no ARM, nenhum com falha. O `stress-mutants`, executado à mão depois de mudar uma política lock-free, enfraquece uma proteção do core por vez e verifica que um grupo do jcstress detecta isso.

`./gradlew :stress:test` também executa model checking com Lincheck, como parte do `build`.

### fuzz :id=fuzz

Os testes com seed rodam no `build` com seeds fixas. Toda noite eles rodam de novo a partir de uma seed nova (o horário da execução em ms), com muito mais casos:

| Suíte | O que cada seed faz | Por noite | Duração (2026-11-29) |
|---|---|---|---:|
| models | Leva uma política e um pequeno modelo de referência pelas mesmas operações aleatórias, comparando-os após cada passo | 100 × as seeds do build | 10,5 min |
| processor fuzz | Compila fontes anotadas aleatórias e verifica o resultado | 30 000 fontes | 15,5 min |
| config fuzz | Lê valores aleatórios de fontes aleatórias, compara-os com um modelo, e os corrompe | 1 000 000 seeds | 5,0 min |
| flux fuzz | Envia 300 callers sobrepostos por um pipeline `Flux` aleatório cujo rate limiter e bulkhead podem esperar; os callers pedem pouco e cancelam | 10 000 seeds | a partir de 2026-12-02 |

Uma falha informa sua seed e o comando que a repete. Uma seed que encontra um bug vira um teste fixo, para que o build o mantenha.

## Toda semana :id=weekly

### platforms :id=platforms

O build completo no Windows, no JDK mais recente (27) e no próximo build early-access (28-ea), e no macOS quando disparado à mão com *Include macOS*. Lá mudam os caminhos, os finais de linha, as variáveis de ambiente, o relógio e o escalonamento das threads. O macOS não está na execução semanal: o GitHub inicia as execuções agendadas com horas de atraso, e então seus runners de macOS muitas vezes nunca pegam o job (cancelado após 15 minutos em 2026-11-23 e 2026-12-07). Os mantenedores compilam no macOS em Apple silicon, como o runner `macos-15`, e ele é disparado à mão antes de cada release. O job do JDK 28-ea mostra seu resultado sem fazer o workflow falhar. Suas falhas vêm de ferramentas de teste que ainda não o suportam (BlockHound, os proxies CGLIB do Spring, o dev mode do Quarkus), enquanto os testes da própria biblioteca passam.

### canary :id=canary

Os checks de `spring`, `spring-boot3`, `micronaut`, `micronaut4` e `quarkus/it` na release mais nova de cada linha de framework: Spring Boot 4 e 3.5, as plataformas Micronaut 5 e 4.10, e Quarkus. O projeto adota uma release só quando ela tem duas semanas, pelo Dependabot, e as linhas Spring Boot 3.5 e Micronaut 4.10 são atualizadas à mão, então esta execução vê uma release que quebra um módulo antes que o projeto passe para ela. As versões vêm do Maven Central e substituem as fixadas só durante a execução: `./gradlew :micronaut:check -Pr4c.canary.micronautPlatform=<version>` faz o mesmo localmente. Uma falha abre uma issue, ou comenta na que estiver aberta, e uma execução em que todas as releases passam a fecha. O milestone ou release candidate mais novo das linhas mais recentes, quando existe, também roda e mostra seu resultado sem fazer o workflow falhar nem abrir uma issue: uma pre-release pode quebrar por motivos próprios. As suítes nas versões mínimas suportadas, que fazem parte de cada `check`, mantêm suas versões fixadas.

### mutation :id=mutation

O PIT muda o código compilado do core com uma pequena mudança por vez (uma condição invertida, um valor de retorno substituído, uma chamada removida) e executa os testes do core contra cada mudança. Cada mudança que nenhum teste detecta aparece no resumo do job. A execução semanal de 2026-11-29 levou 10 minutos:

| Medida | Valor |
|---|---:|
| Mutantes | 2 053 |
| Detectados por um teste | 1 664 (81,1 %) |
| Não detectados | 297 |
| Não alcançados por nenhum teste | 92 |
| Detectados entre os mutantes que os testes alcançam (test strength) | 84,9 % |
| Cobertura de linhas das classes mutadas | 92 % (3 719 de 4 038) |
| Testes executados | 12 017 |

Um segundo job faz o mesmo com o processor, contra seus testes exceto os de fuzz, do compilador Eclipse e do Lombok, que compilam demais para rodar uma vez por mudança (`-Pmutation.module=processor`). Mais dois fazem o mesmo com o `config` (sem seu teste de atualização, que precisa da última versão do Maven Central) e o `reactor`. O código do reactor que só roda quando threads competem é verificado pelo jcstress, que o PIT não vê.

É um relatório, não um gate. Testes novos de condições de corrida também são verificados à mão contra mutantes do código que protegem, como as regras do projeto exigem.

### soak :id=soak

`./gradlew :examples:soakTest` executa todas as políticas por duas horas com relógios reais, no JDK 21 e 25: síncronas, assíncronas, `Mono`, `Flux` e um `Pipeline`, com backends que respondem, falham, respondem tarde ou nunca, uma tempestade de falhas em um segundo de cada quatro, e callers que cancelam. Cerca de 60 vezes durante a execução ele mede o heap após um GC completo, as threads da biblioteca, as tarefas de timer, os meters e as instâncias do registry. O que ele verifica: [Teste de soak](benchmarks.md#soak-test). A execução de 2026-11-29:

| | JDK 21 | JDK 25 |
|---|---:|---:|
| Chamadas | 44 030 992 | 44 012 184 |
| Eventos | 55 419 386 | 55 021 950 |
| Heap após GC, início → fim | 9,6 → 9,6 MB | 9,9 → 10,0 MB |
| Verificações aprovadas | todas | todas |

Entre as verificações: cada chamada assíncrona terminou, não sobrou nenhuma tarefa de timer, slot do bulkhead ou permissão do adaptive limit, o watchdog do timeout esqueceu cada thread morta, não apareceu nenhuma thread nova da biblioteca nem instância nova do registry, cada meter e cada série do OpenTelemetry pertence a uma instância do registry, e o Reactor não descartou nenhum erro.

O mesmo job executa uma aplicação Spring Boot, uma Micronaut e uma Quarkus por uma hora cada sob carga HTTP (`:spring:soakTest`, `:micronaut:soakTest`, `:quarkus:it:soakTest`). Ele procura o que o framework acrescenta: beans com escopo de requisição que têm políticas, o registro de métricas do framework, seu contexto levado aos retries, e seus endpoints lidos uma vez por segundo. O que ele verifica, e uma primeira execução: [Nas aplicações dos frameworks](benchmarks.md#soak-frameworks).

## Medido na AWS :id=aws

O tempo por chamada é medido com JMH na AWS e não nos runners compartilhados de CI, cujos tempos são ruído. `infra/bench.sh` executa cada benchmark em máquinas `c7g.xlarge` temporárias (4 núcleos Graviton3 com clock fixo) e compara duas revisões na mesma máquina. Uma execução completa leva cerca de 20 minutos e é destruída no fim. Como funciona: [Execuções em paralelo na AWS](benchmarks.md#parallel-runs-on-aws-infra). O que um serviço HTTP vê é medido à parte por `infra/loadtest.sh`: carga k6 contra 14 serviços, cada um nas suas próprias máquinas ([Teste de carga HTTP](benchmarks.md#http-load-test)).

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 21, contra Resilience4j 2.4.0 com configuração equivalente, nanossegundos por chamada com quatro threads. De [Circuit breaker com taxas de falha realistas (2026-11-02)](benchmarks.md#failure-rates) e [Percentis sob contenção (2026-11-12)](benchmarks.md#percentiles).

| Cenário, quatro threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|
| Circuit breaker, toda chamada tem sucesso | 1,9 ns | 807,8 ns |
| Circuit breaker, uma chamada em 1 000 falha | 11,2 ns | 1 024,8 ns |
| Rate limiter, permissões livres, p99.9 | 110 µs | 910 µs |
| Bulkhead, slots livres, p99.9 | 555 ns | 1,8 µs |

[Serviços sob um limite de CPU](benchmarks.md#cpu-limit) executou serviços Spring Boot, Micronaut e Quarkus sobre a 1.0.0-RC4 durante 10 minutos de carga a 1 500 pedidos por segundo, com o backend fora do ar por um minuto e lento por outro. Eles rodaram sem limite e limitados a 1 e a 0,5 núcleo. Em todas as execuções nenhum timeout disparou antes da hora e as políticas respeitaram seus limites. Cada resultado, com sua configuração: [Desempenho](performance.md) e [Benchmarks em detalhe](benchmarks.md).

## Histórico dos pipelines :id=record

Execuções de 2026-11-01 a 2026-12-01, da API do GitHub Actions. Uma execução cancelada foi substituída por outra mais nova; ela não falhou. A duração é a mediana das execuções com sucesso; uma execução que encontra suas tarefas no build cache do Gradle leva menos.

| Workflow | Execuções | Com sucesso | Com falha | Canceladas | Duração mediana |
|---|---:|---:|---:|---:|---:|
| build | 271 | 254 | 5 | 11 | 7,5 min |
| alloc-gate | 271 | 259 | 2 | 9 | 5,7 min |
| sonar | 272 | 258 | 4 | 9 | 4,4 min |
| native | 245 | 227 | 9 | 8 | 3,9 min |
| stress | 158 | 88 | 1 | 68 | 61 min |
| consumer | 95 | 92 | 2 | 1 | 1,4 min |
| site | 76 | 75 | 1 | 0 | 1,1 min |
| actionlint | 56 | 56 | 0 | 0 | 0,2 min |
| fuzz | 21 | 18 | 3 | 0 | 13,5 min |
| platforms | 14 | 6 | 8 | 0 | 20 min |
| release | 9 | 9 | 0 | 0 | 21,4 min |
| mutation | 6 | 6 | 0 | 0 | 6,5 min |
| soak | 6 | 6 | 0 | 0 | 121 min |
| stress-default | 5 | 4 | 0 | 1 | 171 min |
| stress-mutants | 4 | 3 | 1 | 0 | 36 min |

- O **stress** é cancelado sempre que um push mais novo em `main` o inicia de novo, o que explica a maioria dos seus 68 cancelamentos.
- **platforms**: o job do JDK 28 early-access falhou nas 8 execuções com falha, pelos motivos [acima](#platforms). Desde 2026-12-01 esse job não faz mais o workflow falhar. O macOS falhou em 5 delas e o Windows em 3. A última falha do macOS (2026-11-30) foi um teste cujo timeout também contava a espera por um slot do bulkhead, e [#162](https://github.com/fabiangftech/resilience4cata/pull/162) a corrigiu.
- **fuzz**: as 3 falhas foram o Gradle sem conseguir baixar um plugin que só os projetos de teste nativos usam, antes de qualquer teste rodar. O workflow não depende dele desde [#162](https://github.com/fabiangftech/resilience4cata/pull/162).
- **native**: 6 das 9 falhas foram no job do relatório de footprint.

Todas as execuções são públicas na aba [Actions](https://github.com/fabiangftech/resilience4cata/actions) do repositório.
