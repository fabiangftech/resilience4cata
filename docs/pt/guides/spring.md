# Spring Boot

Use o resilience4cata em uma aplicação Spring Boot 4: beans anotados são protegidos pelo código gerado, o
registry é configurado a partir do `application.yml`, e o Actuator ganha um health indicator, um endpoint e métricas.

O módulo `resilience4cata-spring` (disponível desde 0.4.0) é uma auto-configuração do Spring Boot. Ele não adiciona
nada ao caminho da chamada: não há proxies, aspectos nem interceptors. Um bean protegido *é* a classe que o
annotation processor gerou, então uma chamada custa o que custaria sem o Spring.

**Requisitos:** Spring Boot 4.1 ou mais recente (testado na 4.1.0, a mais antiga suportada, e na versão 4.1
mais recente) e Java 21. Para o Spring Boot 3.5, veja [Spring Boot 3](#spring-boot-3).

## Neste guia :id=pages

- [Beans anotados](spring-beans.md): classes anotadas, interfaces, clientes e beans reativos.
- [Cada política](spring-policies.md): cada política sobre um bean realista, ajustada pela configuração.
- [Configuração](spring-configuration.md): de onde vêm as configurações, customizers, listeners e interruptores.
- [Métricas e saúde](spring-observability.md): métricas, saúde e o endpoint de gerenciamento.
- [Testes e imagens nativas](spring-testing.md): como testar os beans protegidos, e imagens nativas.

## Instalação :id=install

Adicione o módulo e, como em qualquer uso das anotações, o annotation processor
([instalação](../start/installation.md)). O módulo traz `resilience4cata-core` e
`resilience4cata-config`.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.4.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.4.0')

    implementation 'dev.resilience4cata:resilience4cata-spring'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.4.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-spring")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}
```

#### **Maven**

```xml
<!-- with resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-spring</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>

<!-- in the maven-compiler-plugin configuration -->
<annotationProcessorPaths>
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.4.0</version>
  </path>
  <!-- annotationProcessorPaths replaces discovery: list the other processors you use too,
       for example Spring Boot's configuration processor if you have @ConfigurationProperties.
       Its version comes from Spring Boot's dependency management (maven-compiler-plugin 3.12+;
       older versions of the plugin need a <version>). -->
  <path>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-configuration-processor</artifactId>
  </path>
</annotationProcessorPaths>
```

<!-- tabs:end -->

O que as métricas, o health e o endpoint precisam está em [O que adicionar](spring-observability.md#dependencies).

> Sem o annotation processor nada é gerado, então a inicialização falha com
> [`R4C-SPR-006`](../errors.md#r4c-spr-006): um bean cuja classe ou interface tem anotações do resilience4cata mas nenhuma
> classe gerada rodaria sem proteção. A verificação lê os class files dos tipos dos beans (as anotações têm
> retenção `CLASS`). Para uma native image ela roda durante o processamento AOT do Spring, no build, que falha do
> mesmo jeito (a partir da 1.2.0); a imagem em si não consegue ler class files.
> `resilience4cata.spring.allow-missing-processor=true` a desliga.

### Spring Boot 3 :id=spring-boot-3

Para uma aplicação Spring Boot 3.5, dependa de `resilience4cata-spring-boot3` (desde a 1.3.0) em vez de
`resilience4cata-spring`; a BOM gerencia os dois. É a mesma auto-configuração, compilada a partir das mesmas fontes
para o Spring Boot 3.5 e o Java 21, então tudo neste guia vale igual: os mesmos pacotes, propriedades, beans,
códigos de erro e endpoint. O indicador de saúde é o do Spring Boot 3 (`spring-boot-actuator`), e o Spring Boot 3 não tem
grupos de serviços HTTP: crie você mesmo os clientes `@HttpExchange` ([Clientes de serviço HTTP](spring-beans.md#http-service-clients)).
Coloque só um dos dois módulos no classpath.

```groovy
implementation 'dev.resilience4cata:resilience4cata-spring-boot3'   // in place of resilience4cata-spring
```

É testado no Spring Boot 3.5.0, o mais antigo suportado, e na versão 3.5 mais recente, com os próprios testes do
módulo do Spring Boot 4, e a CI do projeto roda os cenários compartilhados de imagem nativa numa aplicação Spring
Boot 3.

## Custo por chamada :id=cost

Um bean protegido é a subclasse ou o wrapper gerado, então uma chamada pelo Spring custa o mesmo que a política sem
ele: nenhum aspecto nem proxy roda na chamada.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), Spring Boot 4.1.2, resilience4cata 0.13.0 contra os aspectos do
> resilience4j-spring-boot4 2.4.0 com configuração equivalente, nanossegundos por chamada com 1 / 4 threads.
> O resilience4cata aloca 0 B em todas as linhas. De
> [Beans de frameworks e uma comparação completa (2026-11-01)](../benchmarks.md#frameworks).

| Chamada | resilience4cata | Aspectos do Resilience4j |
|---|---:|---:|
| Retry, a primeira tentativa tem sucesso | 1.1 / 1.1 | 1346.0 / 1530.9 |
| Circuit breaker | 1.5 / 1.4 | 1737.0 / 2142.5 |
| Bulkhead | 20.4 / 280.4 | 1687.7 / 4411.2 |
| Retry, breaker, rate limiter e bulkhead | 62.1 / 289.6 | 6104.4 / 8317.4 |

Os aspectos do Resilience4j também alocam de 1,6 a 6,3 KB por chamada: o pointcut deles é dinâmico, e avaliá-lo
carrega uma classe pelo nome a cada chamada.

Quanto custa uma requisição HTTP inteira, quando a chamada protegida vai a um downstream que responde em 2 ms:

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3, apenas ARM), JDK 21, Spring Boot 4.2.0, Resilience4j 2.4.0, um retry, um circuit
> breaker, um timeout e um bulkhead na chamada, 2 000 requisições por segundo, duas execuções (A / B). De
> [Teste de carga HTTP](../benchmarks.md#http-load-test).

| Serviço | CPU por requisição, execução A / B |
|---|---:|
| Sem resiliência | 0.274 / 0.315 ms |
| resilience4cata | 0.263 / 0.275 ms |
| Anotações do Resilience4j | 0.438 / 0.374 ms |

O resilience4cata usou de 26 a 40 % menos CPU por requisição que o Resilience4j, e ficou dentro do ruído entre execuções
do serviço sem resiliência. A causa mais provável, que o teste não isolou, é o `@TimeLimiter`: ele só se aplica a um
método que devolve um future, então uma chamada bloqueante precisa rodar num future próprio. O `@Timeout` deixa a
chamada na sua thread. Um serviço sem timeout não foi medido.

## Limites :id=limits

- Interfaces anotadas mudam o tipo do bean para o wrapper: injete a interface. Chamadas em `this` dentro da
  implementação não são protegidas. Uma interface anotada por bean.
- Métodos `@Bean` devem devolver a própria classe gerada; uma classe `@Configuration` completa com métodos `@Bean`
  não pode ser anotada ([`R4C-SPR-002`](../errors.md#r4c-spr-002)).
- Com classes anotadas, proxies baseados em classe como `@Transactional` rodam fora das policies; um método transacional com retry ou
  hedge faz a inicialização falhar ([`R4C-SPR-004`](../errors.md#r4c-spr-004)) a menos que permitido. A
  verificação lê os class files, então uma native image a pula: ela roda no build e nos testes na JVM.
- Métodos que o construtor chama em `this` rodam antes de as policies serem configuradas
  ([classes anotadas](annotated-classes.md)).
- Sem observações por chamada, sem hot reload da configuração. O [histórico de eventos](spring-observability.md#events) fica desligado por padrão.
- Os restarts do Spring Boot DevTools funcionam: cada restart usa as classes geradas do novo class loader de restart, e
  o trabalho que a biblioteca executa depois (a próxima tentativa de um retry, um timeout assíncrono) roda com esse loader. Um restart constrói um
  novo registry, então as policies recomeçam (breakers fechados, janelas vazias). Uma mudança nas anotações passa a valer
  quando o build que o DevTools observa roda o annotation processor de novo (o build do Gradle ou do Maven faz isso).
