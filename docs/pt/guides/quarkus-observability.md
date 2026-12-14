# Quarkus: métricas e saúde

O que o Quarkus obtém do registro: métricas, saúde e uma visão de cada instância.

## O que adicionar :id=dependencies

Cada recurso precisa de uma extensão do Quarkus, e as métricas também de um módulo do resilience4cata. As versões vêm da plataforma do Quarkus e do BOM do resilience4cata ([instalação](quarkus.md#install)).

| Para ter | Adicione |
| --- | --- |
| Health em `/q/health/ready` | `io.quarkus:quarkus-smallrye-health` |
| Métricas em `/q/metrics` | `dev.resilience4cata:resilience4cata-micrometer` e `io.quarkus:quarkus-micrometer-registry-prometheus` ([exemplo](#prometheus)) |
| Métricas enviadas por OTLP | `dev.resilience4cata:resilience4cata-opentelemetry` e `io.quarkus:quarkus-opentelemetry`, com `quarkus.otel.metrics.enabled=true` ([OpenTelemetry](#opentelemetry)) |
| O card da Dev UI | nada: ele aparece no modo dev ([Dev UI](#dev-ui)) |

## Métricas e health :id=observability

- **Métricas**: com `quarkus-micrometer` (e um registry como `quarkus-micrometer-registry-prometheus`) e
  `resilience4cata-micrometer`, os [meters do Micrometer](micrometer.md) são registrados automaticamente e aparecem em
  `/q/metrics`. Sem Micrometer, mas com `quarkus-opentelemetry` e `resilience4cata-opentelemetry`, as
  [métricas do OpenTelemetry](opentelemetry.md) são registradas em vez disso (o Micrometer é preferido quando os dois estão presentes, como
  faz o SmallRye Fault Tolerance). Chamadas bem-sucedidas não publicam eventos, então não custam nada.
- **Health**: com `quarkus-smallrye-health`, o readiness check `resilience4cata` (`/q/health/ready`) reporta
  o estado e a taxa de falhas de cada circuit breaker. Ele fica **UP** com breakers abertos: um breaker aberto é a
  aplicação se protegendo de uma dependência com falhas, não um motivo para tirá-la do balanceamento de carga. Liste os
  breakers que devem deixá-lo DOWN em `quarkus.resilience4cata.health.down-when-open` (`*` para todos).
- Não há endpoint HTTP (no dev mode há o [card do Dev UI](#dev-ui)): `registry.snapshot().toMap()` tem tudo, se você quiser expô-lo, e `ResilienceEvents` o [histórico de eventos](#dev-ui).

### Prometheus :id=prometheus

Um exemplo completo, das dependências ao scrape. Adicione o registry Prometheus do Quarkus e o módulo; não há nada a
configurar:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.quarkus:quarkus-micrometer-registry-prometheus'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.quarkus:quarkus-micrometer-registry-prometheus")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.quarkus</groupId>
  <artifactId>quarkus-micrometer-registry-prometheus</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

Pegue um bean na frente de um serviço de estoque que está fora do ar:

<!-- snippet: quarkus-prometheus-bean -->
```java
@ApplicationScoped
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
```

Depois de duas chamadas que falham duas vezes cada e de uma terceira que o breaker aberto rejeita, `GET /q/metrics`
contém estas linhas. Elas vêm de um scrape real nos testes do projeto, sem as linhas `# HELP` e `# TYPE` e sem os
outros meters da aplicação:

<!-- snippet: quarkus-prometheus -->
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

### OpenTelemetry :id=opentelemetry

Para exportar no lugar as [métricas do OpenTelemetry](opentelemetry.md), troque as dependências do Micrometer pelo
Quarkus OpenTelemetry e pelo módulo:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.quarkus:quarkus-opentelemetry'
    implementation 'dev.resilience4cata:resilience4cata-opentelemetry'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.quarkus:quarkus-opentelemetry")
    implementation("dev.resilience4cata:resilience4cata-opentelemetry")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.quarkus</groupId>
  <artifactId>quarkus-opentelemetry</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-opentelemetry</artifactId>
</dependency>
```

<!-- tabs:end -->

O Quarkus OpenTelemetry só exporta traces por padrão; ative as métricas:

<!-- snippet: quarkus-opentelemetry-properties -->
```properties
quarkus.otel.metrics.enabled=true
```

A extensão então vincula o registry ao `OpenTelemetry` da aplicação, sem código: os contadores e gauges têm os mesmos
nomes e atributos dos meters do Micrometer (`r4c.calls.rejected`, `r4c.circuitbreaker.state`, …), no instrumentation
scope `dev.resilience4cata`, e saem pelo exportador do Quarkus, OTLP para `quarkus.otel.exporter.otlp.endpoint` por
padrão. Com o Micrometer também no class path, a extensão vincula só o Micrometer;
`quarkus.resilience4cata.metrics.enabled=false` não vincula nenhum.

## Dev UI :id=dev-ui

No dev mode (`quarkus dev`, ou `./gradlew quarkusDev`), o Dev UI em `/q/dev-ui` tem um card do resilience4cata. Sua
página *Policies* lista cada instância de policy que o registry criou até então, atualizada a cada dois segundos enquanto a
página está visível:

| Policy | O que a página mostra |
|---|---|
| Circuit breakers | estado, taxas de falhas e de chamadas lentas, chamadas na janela (com falha, lentas) |
| Bulkheads | chamadas concorrentes contra o máximo, chamadas em espera |
| Rate limiters | permissões disponíveis contra as permissões por período |
| Adaptive limits | algoritmo, limite atual e seus limites, chamadas em andamento, latência da última janela e latência de longo prazo |
| Retries, hedges | máximo de tentativas (e delay), as chamadas do orçamento e os retries ou hedges permitidos, quando há um orçamento definido |
| Timeouts | o timeout |

A maioria das instâncias é criada na primeira chamada ao seu método (as de uma classe anotada quando o bean é criado), então uma
policy aparece depois de ter sido usada. Um valor que ainda não tem significado, como uma taxa de falhas antes de `minimumCalls`, é
mostrado como um traço.

A página também pode forçar um circuit breaker a abrir, desabilitá-lo ou reiniciá-lo, como faz `registry.circuitBreaker(id)`: útil
para ver como a aplicação se comporta com uma dependência fora do ar. O link *Guide* do card abre esta seção.

Com `quarkus.resilience4cata.events.buffer-size` acima de 0 (a partir da 1.4.0), a página *Events* do card lista os
últimos eventos de cada instância, do mais recente ao mais antigo: hora, instância, tipo de evento (`Retry.Retrying`,
`CircuitBreaker.StateTransition`, …), os seus campos e a sua falha. O padrão, 0, não guarda nenhum, porque o histórico
faz toda rejeição, retry e fallback alocar o seu evento e guarda as falhas que ele contém
([custo e memória](observability.md#history)); defina-o só para o dev mode:

```properties
%dev.quarkus.resilience4cata.events.buffer-size=50
```

O histórico é um bean, `ResilienceEvents`, cujo `history()` é o [`EventHistory`](observability.md#history), ou
`null` quando o tamanho é 0: injete-o para servir os eventos a partir do seu próprio endpoint em outros modos. Com um
producer seu de `ResilienceRegistry`, registre `history()` nele (`.listen(ResilienceEvent.class, history)`): senão a
página fica vazia, e a inicialização registra um aviso.

Nada disso existe fora do dev mode: as build steps que adicionam o card e seu serviço JsonRPC rodam apenas em
desenvolvimento local, então um build de teste ou de produção não tem nenhum dos dois.
