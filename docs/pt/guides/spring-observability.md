# Spring Boot: métricas e saúde

O que o Spring Boot obtém do registro: métricas, saúde e uma visão de cada instância.

## O que adicionar :id=dependencies

Cada recurso precisa de uma parte do Spring Boot, e as métricas também de um módulo do resilience4cata. As versões vêm do Spring Boot e do BOM do resilience4cata ([instalação](spring.md#install)).

| Para ter | Adicione |
| --- | --- |
| Health e o endpoint `resilience4cata` | `org.springframework.boot:spring-boot-starter-actuator` |
| Métricas em `/actuator/prometheus` | `dev.resilience4cata:resilience4cata-micrometer`, o starter do Actuator e `io.micrometer:micrometer-registry-prometheus` ([exemplo](#prometheus)) |
| Métricas enviadas por OTLP | `dev.resilience4cata:resilience4cata-micrometer` e `org.springframework.boot:spring-boot-starter-opentelemetry` ([OTLP](#otlp)) |
| Métricas em um SDK do OpenTelemetry que você monta | `dev.resilience4cata:resilience4cata-opentelemetry` e um bean `SdkMeterProvider` ([OpenTelemetry](#opentelemetry)) |

## Métricas, health e o endpoint :id=actuator

- **Métricas**: com `resilience4cata-micrometer` no class path e um bean `MeterRegistry` (o do Spring Boot
  Actuator), os [meters do Micrometer](micrometer.md) são registrados automaticamente. Chamadas bem-sucedidas não publicam
  eventos, então não custam nada. Não há observações por chamada (`ObservationRegistry`): uma por chamada
  alocaria e leria o relógio em cada sucesso.
- **Health**: o health indicator `resilience4cata` reporta cada circuit breaker (estado, taxas de falha e de chamadas
  lentas, chamadas na janela). Ele fica **UP** com breakers abertos: um breaker aberto é a aplicação se protegendo
  de uma dependência com falhas, não um motivo para reiniciá-la ou tirá-la do balanceamento de carga. Liste os
  breakers que devem deixá-lo DOWN (UNKNOWN enquanto half-open) em
  `resilience4cata.spring.health.down-when-open` (`*` para todos). Ele não faz parte dos grupos de liveness ou readiness
  a menos que você o adicione.
- **Endpoint**: `GET /actuator/resilience4cata` devolve `registry.snapshot()` como JSON ([seu formato](observability.md#snapshots)), e
  `GET /actuator/resilience4cata/{instance}` as policies de um id de instância. Os últimos eventos são um endpoint separado
  ([histórico de eventos](#events)). Exponha-o como qualquer endpoint: `management.endpoints.web.exposure.include=health,resilience4cata`.
- **Forçar a abertura de um breaker, ou reiniciá-lo**: `POST /actuator/resilience4cata/{instance}` com
  `{"circuitBreaker": "force-open"}` chama o `forceOpen()` do breaker, que rejeita toda chamada até um reset, e
  `{"circuitBreaker": "reset"}` o seu `reset()`, que o volta a fechado com a janela vazia. A resposta é o snapshot da
  instância depois da mudança: 404 quando nenhum circuit breaker tem esse id, 400 para outro valor. O acesso ao
  endpoint é somente leitura por padrão, então a operação só responde com
  `management.endpoint.resilience4cata.access=unrestricted`. Mantenha-a atrás da segurança do actuator.

### Prometheus :id=prometheus

Um exemplo completo, das dependências ao scrape. Adicione o Actuator, o registry Prometheus do Micrometer e o módulo:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'org.springframework.boot:spring-boot-starter-actuator'
    implementation 'io.micrometer:micrometer-registry-prometheus'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("io.micrometer:micrometer-registry-prometheus")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
<dependency>
  <groupId>io.micrometer</groupId>
  <artifactId>micrometer-registry-prometheus</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

Exponha o endpoint de scrape:

<!-- snippet: spring-prometheus-properties -->
```properties
management.endpoints.web.exposure.include=health,prometheus
```

Pegue um bean na frente de um serviço de estoque que está fora do ar:

<!-- snippet: spring-prometheus-bean -->
```java
@Service
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
```

Depois de duas chamadas que falham duas vezes cada e de uma terceira que o breaker aberto rejeita, `GET
/actuator/prometheus` contém estas linhas. Elas vêm de um scrape real nos testes do projeto, sem as linhas `# HELP` e
`# TYPE` e sem os outros meters da aplicação:

<!-- snippet: spring-prometheus -->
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

Para enviar as métricas a um collector do OpenTelemetry, adicione o starter de OpenTelemetry do Spring Boot junto ao módulo do Micrometer. O starter exporta os meters do Micrometer por OTLP, e com eles os do resilience4cata, sem código:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'org.springframework.boot:spring-boot-starter-opentelemetry'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-opentelemetry</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

Eles vão para o endereço padrão do Micrometer, `http://localhost:4318/v1/metrics`. Aponte `management.otlp.metrics.export.url` para o seu collector. No Spring Boot 3.5, que não tem starter de OpenTelemetry, adicione `io.micrometer:micrometer-registry-otlp` no lugar dele: vale a mesma propriedade.

### Histórico de eventos :id=events

A partir da 1.4.0, `resilience4cata.spring.events.buffer-size` acima de 0 guarda os últimos eventos de cada id de
instância num bean [`EventHistory`](observability.md#history) e acrescenta o endpoint `resilience4cataevents`, somente
leitura: `GET /actuator/resilience4cataevents` devolve os eventos de todas as instâncias e
`GET /actuator/resilience4cataevents/{instance}` os de uma, do mais antigo ao mais recente (404 quando nenhuma policy
tem esse id).

```properties
resilience4cata.spring.events.buffer-size=50
management.endpoints.web.exposure.include=health,resilience4cata,resilience4cataevents
```

```json
{"events": [
  {"id": "payments", "type": "Retry.Retrying", "time": "2027-01-12T09:30:01.204Z", "attempt": 1, "delay": "PT0.2S",
   "failure": {"type": "java.net.ConnectException", "message": "Connection refused"}},
  {"id": "payments", "type": "CircuitBreaker.StateTransition", "time": "2027-01-12T09:30:01.731Z", "from": "CLOSED", "to": "OPEN"}
]}
```

O padrão, 0, não guarda nada e não tem endpoint: os endpoints de eventos do Resilience4j vêm ligados por padrão, estes
não, porque o histórico faz toda rejeição, retry e fallback alocar o seu evento e guarda as falhas que ele contém
([custo e memória](observability.md#history)). Um tamanho negativo faz a inicialização falhar
([`R4C-SPR-007`](../errors.md#r4c-spr-007)). O histórico usa o bean `Ticker` da aplicação quando existe um, então
segue um relógio manual nos testes; um bean `EventHistory` seu o substitui. Com um bean `ResilienceRegistry` seu,
registre o histórico nele (`.listen(ResilienceEvent.class, history)`): senão o endpoint fica vazio, e a inicialização
registra um aviso.

### OpenTelemetry :id=opentelemetry

A auto-configuração liga só o Micrometer, e o caminho mais simples para o OpenTelemetry é a exportação [OTLP](#otlp) desses meters. As [métricas do OpenTelemetry](opentelemetry.md) são para uma aplicação que registra as suas métricas em um SDK do OpenTelemetry que ela mesma monta: o bean `OpenTelemetry` do Spring Boot só registra métricas quando você declara um bean `SdkMeterProvider`, com o seu reader e o seu exporter. Adicione o módulo:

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

e três beans junto ao seu bean `OpenTelemetry`:

<!-- snippet: spring-opentelemetry -->
```java
@Bean
OpenTelemetryMetrics resilienceMetrics(OpenTelemetry openTelemetry) {
    return OpenTelemetryMetrics.create(openTelemetry); // closed with the context
}

@Bean
ResilienceRegistryCustomizer resilienceCounters(OpenTelemetryMetrics metrics) {
    return metrics::register; // the counters' listener, before the registry is built
}

@Bean
SmartInitializingSingleton resilienceGauges(OpenTelemetryMetrics metrics, ResilienceRegistry registry) {
    return () -> metrics.bindTo(registry); // the gauges, read at each collection
}
```

O customizer registra o listener dos contadores antes de o registry ser construído, os gauges são vinculados quando todo
singleton existe, e o bean de métricas é fechado junto com o contexto, o que remove os gauges. Com o Micrometer também no
class path, defina `resilience4cata.spring.metrics.enabled=false` para que os eventos não sejam contados duas vezes.
