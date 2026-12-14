# Quarkus

Use o resilience4cata em uma aplicação Quarkus: beans anotados são protegidos pelo código gerado, o registry
é configurado a partir do `application.properties`, e o SmallRye Health e o Micrometer o enxergam.

A extensão `resilience4cata-quarkus` (disponível desde 0.5.0) é uma extensão Quarkus comum, com um módulo de runtime e
um de deployment. Ela não adiciona nada ao caminho da chamada: não há interceptors CDI. Suas build steps fazem das
classes que o annotation processor gerou os beans que a sua aplicação recebe, então uma chamada custa o que custaria
sem o Quarkus, mais o client proxy do ArC quando o bean tem escopo normal.

**Requisitos:** Quarkus 3.40 ou mais recente, Quarkus 4 incluído (a extensão é compilada contra a 3.40.1, a linha
LTS atual, e seus testes rodam na 3.40.1 e no Quarkus 4.0) e Java 21.

## Neste guia :id=pages

- [Beans anotados](quarkus-beans.md): classes anotadas, interfaces, clientes e beans reativos.
- [Cada política](quarkus-policies.md): cada política sobre um bean realista, ajustada pela configuração.
- [Configuração](quarkus-configuration.md): de onde vêm as configurações, customizers, listeners e interruptores.
- [Métricas e saúde](quarkus-observability.md): métricas, saúde e a Dev UI.
- [Testes e imagens nativas](quarkus-testing.md): como testar os beans protegidos, e imagens nativas.

## Instalação :id=install

Adicione a extensão e, como em qualquer uso das anotações, o annotation processor
([instalação](../start/installation.md)). A extensão traz `resilience4cata-core` e
`resilience4cata-config`; o Quarkus encontra o módulo de deployment sozinho.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation enforcedPlatform("io.quarkus.platform:quarkus-bom:${quarkusPlatformVersion}")
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-quarkus'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics, with quarkus-micrometer
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation(enforcedPlatform("io.quarkus.platform:quarkus-bom:${quarkusPlatformVersion}"))
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-quarkus")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics, with quarkus-micrometer
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}
```

#### **Maven**

```xml
<!-- with resilience4cata-bom imported in <dependencyManagement>, next to the Quarkus BOM -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-quarkus</artifactId>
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
    <version>1.3.0</version>
  </path>
  <!-- annotationProcessorPaths replaces discovery: list the other processors you use too -->
</annotationProcessorPaths>
```

<!-- tabs:end -->

O que as métricas, o health e o endpoint precisam está em [O que adicionar](quarkus-observability.md#dependencies).

> Sem o annotation processor nada é gerado, então o build falha com
> [`R4C-QK-008`](../errors.md#r4c-qk-008) para cada bean cuja classe ou interface tem anotações do resilience4cata mas
> nenhuma classe gerada, em vez de executá-lo sem proteção. `quarkus.resilience4cata.allow-missing-processor=true` a
> desliga. Com o log de debug da extensão (`quarkus.log.category."dev.resilience4cata".level=DEBUG`), o build
> lista cada bean que ela conecta.

As classes geradas são encontradas no índice da aplicação, como os beans: um jar de biblioteca com classes anotadas precisa de um
índice Jandex (ou `quarkus.index-dependency`), como para os seus beans.

## SmallRye Fault Tolerance vs resilience4cata :id=smallrye

O Quarkus traz sua própria tolerância a falhas, o [SmallRye Fault Tolerance](https://quarkus.io/guides/smallrye-fault-tolerance)
(`quarkus-smallrye-fault-tolerance`, MicroProfile Fault Tolerance). Os dois funcionam na mesma aplicação, mas não no
mesmo método.

**Escolha o SmallRye Fault Tolerance** quando você quer a opção embutida e padrão: portabilidade MicroProfile,
`@Asynchronous` e tipos de retorno do Mutiny, configuração que pode ser alterada em tempo de execução, e nada a adicionar ao
build.

**Escolha o resilience4cata** quando você quer que o mesmo código funcione fora do CDI (Java puro, testes sem contêiner,
Spring Boot), anotações e configuração verificadas em tempo de compilação e na inicialização com erros codificados, configs nomeadas,
bundles, sobrescritas por instância, classifiers e hedging, chamadas em `this` protegidas em classes anotadas, ou o seu
[overhead](../performance.md).

**Mecanismo.** O SmallRye Fault Tolerance é um interceptor CDI; o resilience4cata é código gerado que a extensão
transforma no bean. Nenhum dos dois protege um `new CardPayments()` que o CDI não criou.

**Imports.** As duas bibliotecas chamam suas anotações de `@Retry`, `@CircuitBreaker`, `@Timeout`, `@Bulkhead` e
`@Fallback`, e as IDEs importam a primeira correspondência. Um método (ou classe) que leva anotações das duas faz o build falhar
com [`R4C-QK-001`](../errors.md#r4c-qk-001) quando o SmallRye Fault Tolerance está instalado (um aviso caso contrário).
Prefira uma biblioteca por módulo, ou um [bundle](bundles.md) como `@ExternalCall`, para que os nomes simples nem
apareçam.

**Correspondência.** Os padrões também diferem: consulte a [referência de configuração](../reference/configuration.md).

| SmallRye / MicroProfile Fault Tolerance | resilience4cata |
|---|---|
| `@Retry(maxRetries = 3)` (retries depois da primeira chamada) | `@Retry(maxAttempts = 4)` (tentativas, a primeira incluída) |
| `@Retry(delay = 200, delayUnit = ChronoUnit.MILLIS)` | `@Retry(delay = "200ms", backoff = Backoff.FIXED)` (o backoff padrão é exponencial) |
| `@Retry(jitter = 200)` (± uma duração) | `@Retry(jitter = Jitter.FULL)` (`NONE`, `FULL` ou `EQUAL`, uma fração de cada delay) |
| `@Retry(maxDuration = 180000)` | `@Retry(maxDuration = "3m")` |
| `@Retry(retryOn = …, abortOn = …)` | `@Retry(retryOn = …, abortOn = …)` |
| `@ExponentialBackoff` | `@Retry(backoff = Backoff.EXPONENTIAL, multiplier = 2, maxDelay = "10s")` |
| `@CircuitBreaker(requestVolumeThreshold = 20, failureRatio = 0.5)` | `@CircuitBreaker(windowSize = 20, minimumCalls = 20, failureRateThreshold = 50)` (um percentual) |
| `@CircuitBreaker(delay = 5000)` | `@CircuitBreaker(waitInOpen = "5s")` |
| `@CircuitBreaker(successThreshold = 1)` | `@CircuitBreaker(halfOpenCalls = 1)` |
| `@CircuitBreaker(failOn = …, skipOn = …)` | `@CircuitBreaker(recordOn = …, ignoreOn = …)` |
| `@Timeout(value = 2, unit = ChronoUnit.SECONDS)` | `@Timeout("2s")` |
| `@Bulkhead(10)` | `@Bulkhead(maxConcurrent = 10)` |
| `@Bulkhead(value = 10, waitingTaskQueue = 10)` com `@Asynchronous` | `@Bulkhead(maxConcurrent = 10, maxWait = "…")` (espera por um tempo, síncrono ou assíncrono) |
| `@RateLimit(value = 100, window = 1, windowUnit = ChronoUnit.SECONDS)` | `@RateLimiter(permits = 100, period = "1s")` |
| `@Fallback(fallbackMethod = "cached")` | `@Fallback(method = "cached")` |
| `@Fallback(MyHandler.class)` | `@Fallback(MyHandler.class)` (um `FallbackHandler`) |
| `@Asynchronous` com `CompletionStage` | um tipo de retorno `CompletionStage`/`CompletableFuture` basta |
| `quarkus.fault-tolerance."<id>".retry.max-retries=5` | `resilience4cata.instances.<id>.retry.maxAttempts=6` |
| `quarkus.fault-tolerance.global.retry.max-retries=5` | `resilience4cata.defaults.retry.maxAttempts=6` |

Mudar um valor em tempo de execução, o que o SmallRye permite, não tem equivalente: o resilience4cata resolve a configuração uma vez,
por decisão de projeto.

## Custo por chamada :id=cost

O bean é a subclasse gerada, ou o wrapper gerado de uma interface anotada: nenhum interceptador CDI roda na chamada.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), Quarkus 3.40.1, resilience4cata 0.13.0 contra o rival mais rápido com configuração
> equivalente, nanossegundos por chamada com 1 / 4 threads. O rival mais rápido são os decoradores do
> Resilience4j 2.4.0 chamados à mão a partir de um bean, sem interceptador, em todas as linhas exceto o timeout
> síncrono, onde é o SmallRye Fault Tolerance (o Resilience4j não tem). O resilience4cata aloca 0 B em todas as
> linhas. De [Beans de frameworks e uma comparação completa (2026-11-01)](../benchmarks.md#frameworks).

| Chamada | resilience4cata | Rival mais rápido |
|---|---:|---:|
| Retry, a primeira tentativa tem sucesso | 1.1 / 1.1 | 22.9 / 51.5 |
| Circuit breaker | 1.5 / 1.5 | 101.6 / 897.6 |
| Bulkhead | 20.4 / 270.2 | 20.3 / 460.8 |
| Timeout, chamada síncrona | 24.2 / 23.2 | 1510.2 / 2246.9 |
| Retry, breaker, rate limiter e bulkhead | 62.0 / 329.3 | 217.2 / 1067.9 |

Os interceptadores do SmallRye Fault Tolerance custam de 0,3 a 1,9 µs e de 0,6 a 2,2 KB por chamada. Com uma thread
os bulkheads empatam: os dois tomam um slot com duas operações atômicas.

## Limites :id=limits

- Dev mode: ainda não foi verificado se um live reload executa de novo o annotation processor. Se uma mudança nas
  anotações parecer ignorada, reinicie o dev mode.
- Classes anotadas com escopo normal precisam de um construtor sem parâmetros (ou injeção por campo); classes anotadas
  não podem declarar producers.
- Wrappers de interface: chamadas em `this` dentro da implementação não são protegidas; uma interface anotada por bean;
  métodos producer não são envolvidos.
- Com classes anotadas, interceptors CDI como `@Transactional` rodam fora das policies; um método transacional com retry ou
  hedge faz o build falhar ([`R4C-QK-002`](../errors.md#r4c-qk-002)) a menos que permitido.
- Sem endpoint HTTP (apenas o [card do Dev UI](quarkus-observability.md#dev-ui) no dev mode), sem hot reload da configuração, sem métricas por chamada.
