# Spring Boot: métricas e saúde

O que o Spring Boot obtém do registro: métricas, saúde e uma visão de cada instância.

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

A auto-configuração vincula apenas o Micrometer. Para exportar as [métricas do OpenTelemetry](opentelemetry.md) em vez disso,
adicione `dev.resilience4cata:resilience4cata-opentelemetry` e três beans ao lado do seu bean `OpenTelemetry`:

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
