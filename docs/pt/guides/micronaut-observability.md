# Micronaut: métricas e saúde

O que o Micronaut obtém do registro: métricas, saúde e uma visão de cada instância.

## O que adicionar :id=dependencies

Cada recurso precisa de um módulo do Micronaut, e as métricas também de um módulo do resilience4cata. As versões vêm da plataforma do Micronaut e do BOM do resilience4cata ([instalação](micronaut.md#install)). Cada registry do Micrometer traz o `micronaut-micrometer-core`, que fornece o bean `MeterRegistry`.

| Para ter | Adicione |
| --- | --- |
| Health e o endpoint `resilience4cata` | `io.micronaut:micronaut-management` |
| Métricas em `/prometheus` | `dev.resilience4cata:resilience4cata-micrometer`, `io.micronaut.micrometer:micronaut-micrometer-registry-prometheus` e management ([exemplo](#prometheus)) |
| Métricas enviadas por OTLP | `dev.resilience4cata:resilience4cata-micrometer` e `io.micronaut.micrometer:micronaut-micrometer-registry-otlp` ([OTLP](#otlp)) |
| Métricas em um SDK do OpenTelemetry que você monta | `dev.resilience4cata:resilience4cata-opentelemetry` e o seu bean `OpenTelemetry` ([OpenTelemetry](#opentelemetry)) |

## Métricas, health e o endpoint :id=management

- **Métricas**: com `resilience4cata-micrometer` no class path e um bean `MeterRegistry` (de
  `micronaut-micrometer-core`), os [medidores do Micrometer](micrometer.md) são registrados automaticamente. As chamadas
  bem-sucedidas não publicam eventos, então não custam nada.
- **Health**: com `micronaut-management`, o health indicator `resilience4cata` reporta cada circuit breaker
  (estado, taxas de falhas e de chamadas lentas, chamadas na janela). Ele continua **UP** com breakers abertos: um breaker aberto
  é a aplicação se protegendo de uma dependência que falha, não um motivo para reiniciá-la ou tirá-la do
  balanceamento de carga. Liste os breakers que devem torná-lo DOWN (UNKNOWN enquanto half-open) em
  `resilience4cata.micronaut.health.down-when-open` (`*` para todos). Ele não é nem `@Liveness` nem `@Readiness`, então
  conta apenas em `/health`.
- **Endpoint**: `GET /resilience4cata` retorna `registry.snapshot()` como JSON ([seu formato](observability.md#snapshots)), e `GET /resilience4cata/{instance}`
  as políticas de um id de instância. Os últimos eventos são um endpoint separado ([histórico de eventos](#events)). Como os próprios endpoints do Micronaut, ele
  é sensível por padrão: configure-o com `endpoints.resilience4cata.enabled` e
  `endpoints.resilience4cata.sensitive`.
- **Forçar a abertura de um breaker, ou reiniciá-lo**: `POST /resilience4cata/{instance}` com
  `{"circuitBreaker": "force-open"}` chama o `forceOpen()` do breaker, que rejeita toda chamada até um reset, e
  `{"circuitBreaker": "reset"}` o seu `reset()`, que o volta a fechado com a janela vazia. A resposta é o snapshot da
  instância depois da mudança: 404 quando nenhum circuit breaker tem esse id, 400 para outro valor. Como a operação
  de escrita do endpoint `loggers` do Micronaut, ela continua sensível quando as leituras não são, até que
  `endpoints.resilience4cata.write-sensitive` seja `false`.

### Prometheus :id=prometheus

Um exemplo completo, das dependências ao scrape. Adicione o registry Prometheus do Micronaut, o management (para o
endpoint) e o módulo:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.micronaut.micrometer:micronaut-micrometer-registry-prometheus'
    implementation 'io.micronaut:micronaut-management'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.micronaut.micrometer:micronaut-micrometer-registry-prometheus")
    implementation("io.micronaut:micronaut-management")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.micronaut.micrometer</groupId>
  <artifactId>micronaut-micrometer-registry-prometheus</artifactId>
</dependency>
<dependency>
  <groupId>io.micronaut</groupId>
  <artifactId>micronaut-management</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

Ative a exportação e abra o endpoint, que é sensível por padrão:

<!-- snippet: micronaut-prometheus-yaml -->
```yaml
micronaut:
  metrics:
    export:
      prometheus:
        enabled: true
endpoints:
  prometheus:
    sensitive: false
```

Pegue um bean na frente de um serviço de estoque que está fora do ar:

<!-- snippet: micronaut-prometheus-bean -->
```java
@Singleton
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
```

Depois de duas chamadas que falham duas vezes cada e de uma terceira que o breaker aberto rejeita, `GET /prometheus`
contém estas linhas. Elas vêm de um scrape real nos testes do projeto, sem as linhas `# HELP` e `# TYPE` e sem os
outros meters da aplicação:

<!-- snippet: micronaut-prometheus -->
```text
r4c_calls_rejected_total{kind="circuitbreaker",name="inventory"} 1.0
r4c_circuitbreaker_failure_rate_percent{name="inventory"} NaN
r4c_circuitbreaker_slow_call_rate_percent{name="inventory"} NaN
r4c_circuitbreaker_state{name="inventory",state="closed"} 0.0
r4c_circuitbreaker_state{name="inventory",state="disabled"} 0.0
r4c_circuitbreaker_state{name="inventory",state="forced_open"} 0.0
r4c_circuitbreaker_state{name="inventory",state="half_open"} 0.0
r4c_circuitbreaker_state{name="inventory",state="open"} 1.0
r4c_circuitbreaker_transitions_total{from="closed",name="inventory",to="open"} 1.0
r4c_retry_gave_up_total{name="inventory",reason="max_attempts"} 2.0
r4c_retry_gave_up_total{name="inventory",reason="not_retryable"} 1.0
r4c_retry_retries_total{name="inventory"} 2.0
```

Cada chamada tentou de novo uma vez (`r4c_retry_retries_total`) e desistiu depois das suas duas tentativas
(`max_attempts`). A quarta falha abriu o breaker, que rejeitou a terceira chamada (`r4c_calls_rejected_total`); o
retry não repete uma rejeição, então desistiu na hora (`not_retryable`). A taxa de falhas é NaN enquanto o breaker
está aberto. Todos os meters e suas tags estão em [Micrometer](micrometer.md#metrics), e o PromQL para um dashboard em
[Painéis do Grafana](micrometer.md#grafana).

### OTLP :id=otlp

Para enviar as métricas a um collector do OpenTelemetry, adicione o registry OTLP do Micronaut junto ao módulo do Micrometer. Ele exporta os meters do Micrometer por OTLP, e com eles os do resilience4cata, sem código:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.micronaut.micrometer:micronaut-micrometer-registry-otlp'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.micronaut.micrometer:micronaut-micrometer-registry-otlp")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.micronaut.micrometer</groupId>
  <artifactId>micronaut-micrometer-registry-otlp</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

Ative a exportação e aponte-a para o seu collector (o endereço padrão do Micrometer é `http://localhost:4318/v1/metrics`):

```yaml
micronaut:
  metrics:
    export:
      otlp:
        enabled: true
        url: http://collector:4318/v1/metrics
```

### Histórico de eventos :id=events

A partir da 1.4.0, `resilience4cata.micronaut.events.buffer-size` acima de 0 guarda os últimos eventos de cada id de
instância num bean [`EventHistory`](observability.md#history) e acrescenta o endpoint `resilience4cataevents`:
`GET /resilience4cataevents` retorna os eventos de todas as instâncias e `GET /resilience4cataevents/{instance}` os
de uma, do mais antigo ao mais recente (404 quando nenhuma política tem esse id). Como o endpoint `resilience4cata`,
ele é sensível por padrão.

```yaml
resilience4cata:
  micronaut:
    events:
      buffer-size: 50
endpoints:
  resilience4cataevents:
    sensitive: false
```

Cada evento tem o seu `id`, `type` (`Retry.Retrying`, `CircuitBreaker.StateTransition`, …), `time` e campos
([o JSON](observability.md#history)). O padrão, 0, não guarda nada e não tem endpoint, porque o histórico faz toda
rejeição, retry e fallback alocar o seu evento e guarda as falhas que ele contém
([custo e memória](observability.md#history)). Um valor que não é um número de 0 ou mais faz a inicialização falhar
([`R4C-MN-006`](../errors.md#r4c-mn-006)). O histórico usa o bean `Ticker` da aplicação quando existe um. Um registry
seu (`@Replaces(ResilienceRegistry.class)`) construído a partir do `ResilienceRegistry.Builder` injetado o chama; um
construído com `ResilienceRegistry.builder()` precisa registrá-lo (`.listen(ResilienceEvent.class, history)`), senão o
endpoint fica vazio, e a inicialização registra um aviso.

### OpenTelemetry :id=opentelemetry

O módulo liga só o Micrometer, e o caminho mais simples para o OpenTelemetry é a exportação [OTLP](#otlp) desses meters. As [métricas do OpenTelemetry](opentelemetry.md) são para uma aplicação que registra as suas métricas em um SDK do OpenTelemetry que ela mesma monta, com um meter provider, o seu reader e o seu exporter. Adicione o módulo:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'dev.resilience4cata:resilience4cata-opentelemetry'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("dev.resilience4cata:resilience4cata-opentelemetry")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-opentelemetry</artifactId>
</dependency>
```

<!-- tabs:end -->

e estes beans a uma `@Factory`, junto ao seu bean `OpenTelemetry`:

<!-- snippet: micronaut-opentelemetry -->
```java
@Singleton
@Bean(preDestroy = "close")
OpenTelemetryMetrics resilienceMetrics(OpenTelemetry openTelemetry) {
    return OpenTelemetryMetrics.create(openTelemetry);
}

@Singleton
BeanCreatedEventListener<ResilienceRegistry.Builder> resilienceCounters(OpenTelemetryMetrics metrics) {
    return event -> metrics.register(event.getBean()); // the counters' listener, before the registry is built
}

@Singleton
BeanCreatedEventListener<ResilienceRegistry> resilienceGauges(OpenTelemetryMetrics metrics) {
    return event -> {
        metrics.bindTo(event.getBean()); // the gauges, read at each collection
        return event.getBean();
    };
}
```

O primeiro listener registra o listener dos contadores no builder antes de o registry ser construído, o segundo faz o bind
dos gauges quando o registry é criado, e `preDestroy = "close"` remove os gauges quando o contexto para.
Com o Micrometer também no class path, defina `resilience4cata.micronaut.metrics.enabled=false` para que os eventos não
sejam contados duas vezes.
