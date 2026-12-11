# Micronaut: métricas e saúde

O que o Micronaut obtém do registro: métricas, saúde e uma visão de cada instância.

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

O módulo faz o bind apenas do Micrometer. Para exportar as [métricas do OpenTelemetry](opentelemetry.md) em vez disso, adicione
`dev.resilience4cata:resilience4cata-opentelemetry` e estes beans a uma `@Factory`, ao lado do seu bean
`OpenTelemetry`:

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
