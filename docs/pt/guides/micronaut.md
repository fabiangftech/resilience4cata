# Micronaut

Use o resilience4cata em uma aplicação Micronaut 5: os beans anotados são protegidos pelo código gerado, o
registry é configurado a partir do `application.yml`, e o módulo de gerenciamento do Micronaut ganha um health
indicator, um endpoint e métricas.

O módulo `resilience4cata-micronaut` (disponível desde 0.5.0) não adiciona nada ao caminho da chamada: não há
advice `@Around` nem interceptor. Um bean protegido *é* a classe que o processador de anotações gerou, então
uma chamada custa o que custa sem o Micronaut.

**Requisitos:** Micronaut 5.2 ou mais recente (o módulo é compilado contra o Micronaut core 5.2.0, e seus testes rodam tanto
no core 5.2.0 quanto na plataforma 5.2.2) e **Java 25**, que o próprio Micronaut 5 exige. Este módulo é a única exceção à
baseline Java 21 do resilience4cata: ele é compilado com `--release 25`; todos os outros módulos continuam no Java 21.
Para o Micronaut 4 e o Java 21, veja [Micronaut 4](#micronaut-4).

## Neste guia :id=pages

- [Beans anotados](micronaut-beans.md): classes anotadas, interfaces, clientes e beans reativos.
- [Cada política](micronaut-policies.md): cada política sobre um bean realista, ajustada pela configuração.
- [Configuração](micronaut-configuration.md): de onde vêm as configurações, customizers, listeners e interruptores.
- [Métricas e saúde](micronaut-observability.md): métricas, saúde e o endpoint de gerenciamento.
- [Testes e imagens nativas](micronaut-testing.md): como testar os beans protegidos, e imagens nativas.

## Instalação :id=install

Adicione o módulo e, como para qualquer uso das anotações, o processador de anotações
([instalação](../start/installation.md)). O módulo traz `resilience4cata-core` e
`resilience4cata-config`. A opção de compilador `-Ar4c.inject=micronaut` torna as subclasses geradas das
classes anotadas beans do Micronaut ([classes anotadas](micronaut-beans.md#classes)); ela não é necessária se você só anota
interfaces.

<!-- tabs:start -->

#### **Gradle**

```groovy
plugins {
    id 'io.micronaut.application' version '5.0.2' // adds micronaut-inject-java to the processor path
}

dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.4.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.4.0')

    implementation 'dev.resilience4cata:resilience4cata-micronaut'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics
    implementation 'io.micronaut:micronaut-management'                // optional: health and endpoint
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}

tasks.withType(JavaCompile).configureEach {
    options.compilerArgs.add('-Ar4c.inject=micronaut') // annotated classes become Micronaut beans
}
```

#### **Gradle (Kotlin)**

```kotlin
plugins {
    id("io.micronaut.application") version "5.0.2" // adds micronaut-inject-java to the processor path
}

dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.4.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-micronaut")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics
    implementation("io.micronaut:micronaut-management")                // optional: health and endpoint
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Ar4c.inject=micronaut") // annotated classes become Micronaut beans
}
```

#### **Maven**

```xml
<!-- with micronaut-parent as the parent, and resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micronaut</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>

<!-- in the maven-compiler-plugin configuration -->
<annotationProcessorPaths combine.children="append">
  <!-- micronaut-parent already lists micronaut-inject-java: append ours -->
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.4.0</version>
  </path>
</annotationProcessorPaths>
<compilerArgs combine.children="append">
  <arg>-Ar4c.inject=micronaut</arg>
</compilerArgs>
```

<!-- tabs:end -->

O que as métricas, o health e o endpoint precisam está em [O que adicionar](micronaut-observability.md#dependencies).

Sem o plugin Gradle do Micronaut, coloque você mesmo `io.micronaut:micronaut-inject-java` em `annotationProcessor`,
com o BOM da plataforma Micronaut. **A ordem dos dois processadores não importa**: o do Micronaut nunca reivindica
anotações e o nosso reivindica apenas as suas, então cada um vê tudo (o build do módulo compila as mesmas fontes
nas duas ordens e compara a saída). O Lombok, se você o usa, vai primeiro, como diz a própria documentação do
Micronaut ([com Lombok](annotated-classes.md#with-lombok)).

> Sem o processador de anotações nada é gerado, então criar um bean de uma classe anotada falha com
> [`R4C-MN-007`](../errors.md#r4c-mn-007), e um `@ResilientBean` com [`R4C-RT-003`](../errors.md#r4c-rt-003), em vez
> de executá-los sem proteção. A verificação lê arquivos de classe (as anotações têm retenção `CLASS`), então ela não
> roda em uma native image. `resilience4cata.micronaut.allow-missing-processor=true` a desliga.

### Micronaut 4 :id=micronaut-4

Para uma aplicação Micronaut 4.10 no Java 21, dependa de `resilience4cata-micronaut4` (desde a 1.3.0) em vez de
`resilience4cata-micronaut`; a BOM gerencia os dois. É a mesma integração, compilada a partir das mesmas fontes para
o Micronaut 4.10 e o Java 21, então este guia vale igual: os mesmos pacotes, propriedades, beans, códigos de erro,
indicador de saúde e endpoint. Coloque só um dos dois módulos no classpath.

```groovy
implementation 'dev.resilience4cata:resilience4cata-micronaut4'   // in place of resilience4cata-micronaut
```

Duas diferenças, ambas pelo que falta ao Micronaut 4:

- O compilador do Micronaut 4 não pega o tipo de bean que `@ResilientBean` define, então escreva-o ao lado com
  `@Bean(typed = ...)`; sem ele, a inicialização falha com [`R4C-MN-001`](../errors.md#r4c-mn-001), que diz isso.

<!-- not-compiled: só Micronaut 4; os testes do resilience4cata-micronaut4 compilam assim as suas fixtures -->
```java
@Singleton
@Bean(typed = Payments.class)        // Micronaut 4: next to @ResilientBean
@ResilientBean(Payments.class)
final class HttpPayments implements Payments { ... }
```

- Quando uma classe anotada e uma subclasse anotada dela são beans, buscar a classe base sem qualificador é ambíguo
  (o Micronaut 5 resolve para a subclasse gerada da base). Marque a classe base com `@Primary`, que a sua subclasse
  gerada também carrega, ou injete-a com qualificador.

É testado na plataforma Micronaut 4.10.0, a mais antiga suportada, e na 4.10 mais recente, com os próprios testes do
módulo do Micronaut 5. A CI do projeto também constrói uma aplicação Micronaut 4 como imagem nativa e testa nela os
cenários compartilhados, as interfaces com `@ResilientBean`, a configuração vinda do YAML e os métodos `Mono` e `Flux`.

## Custo por chamada :id=cost

Um bean de uma classe anotada é a sua subclasse gerada, e uma interface anotada é alcançada pelo seu wrapper gerado:
nenhum interceptador roda na chamada.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 25, Micronaut 5.2.2, resilience4cata 0.13.0 contra os interceptadores do
> resilience4j-micronaut 2.4.0 com configuração equivalente, nanossegundos por chamada com 1 / 4 threads.
> O resilience4cata aloca 0 B em todas as linhas. De
> [Beans de frameworks e uma comparação completa (2026-11-01)](../benchmarks.md#frameworks).

| Chamada | resilience4cata | resilience4j-micronaut |
|---|---:|---:|
| Retry, a primeira tentativa tem sucesso | 1.1 / 1.0 | 104.8 / 100.4 |
| Circuit breaker | 1.5 / 1.5 | 304.5 / 1500.7 |
| Bulkhead | 20.7 / 279.9 | 490.2 / 2797.8 |
| Retry, breaker, rate limiter e bulkhead | 62.1 / 268.2 | 1117.9 / 3474.8 |

Os próprios `@Retryable` e `@CircuitBreaker` do Micronaut, medidos na mesma execução, custam de 1,0 a 1,8 µs e de 2,3
a 3,6 KB por chamada.

## Limites :id=limits

- O Micronaut tem seus próprios `@Retryable`, `@CircuitBreaker` e `@Fallback` em `io.micronaut.retry.annotation`: verifique
  os imports, uma IDE pode escolher o errado. Não os combine com os do resilience4cata em um mesmo método.
- Interfaces anotadas: injete a interface; as chamadas em `this` dentro da implementação não são protegidas; uma
  interface anotada por `@ResilientBean`.
- As classes anotadas precisam de `-Ar4c.inject=micronaut` para serem criadas pelo Micronaut, ou de uma factory. Apenas a própria
  definição de bean da classe fica de fora: os beans de subclasses, os beans da classe vindos de métodos `@Factory` e o `@MockBean` de um teste
  continuam. Classes `@Factory` não podem ser anotadas.
- Mantenha as políticas fora das classes de configuração (`@ConfigurationProperties`, `@EachProperty`). O processador do Micronaut escreve
  seus metadados de configuração uma vez por rodada de compilação, e ele vê a subclasse gerada uma rodada depois, então
  avisa `Error occurred writing configuration metadata`, o que faz um build com `-Werror` falhar. Coloque a configuração em sua
  própria classe e as políticas em um bean que a recebe: `@EachBean(BackendConfig.class)` dá um bean protegido
  por entrada `@EachProperty`.
- Com classes anotadas, a AOP do Micronaut roda fora das políticas; um método transacional com retry ou hedge falha
  ([`R4C-MN-005`](../errors.md#r4c-mn-005)) a menos que seja permitido.
- Os métodos que o construtor chama em `this` rodam antes de as políticas serem configuradas
  ([classes anotadas](annotated-classes.md)).
- A única operação de escrita do endpoint é a de um breaker (`force-open`, `reset`); nenhum refresh da configuração. O
  [histórico de eventos](micronaut-observability.md#events) fica desligado por padrão. Micronaut 4 e Java 21: [Micronaut 4](#micronaut-4).

**Comparado com `micronaut-retry` e resilience4j-micronaut.** Ambos funcionam através da AOP `@Around` do Micronaut: toda
chamada com advice passa por uma cadeia de interceptadores de método em tempo de execução, e a configuração é buscada por método.
As políticas do resilience4cata são código gerado que o Micronaut apenas instancia. [Custo por chamada](#cost) as
compara com o resilience4j-micronaut e com as anotações do próprio Micronaut.
