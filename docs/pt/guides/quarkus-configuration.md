# Quarkus: configuração

De onde o Quarkus lê as configurações das políticas, os beans que personalizam o registro e os interruptores que desligam partes.

## Configuração :id=configuration

As policies leem a configuração da aplicação sob `resilience4cata.` (ou `r4c.`), com as chaves da
[referência de configuração](../reference/configuration.md) em camelCase ou kebab-case:

<!-- snippet: quarkus-properties -->
```properties
resilience4cata.defaults.retry.delay=50ms
resilience4cata.defaults.circuit-breaker.minimum-calls=20
resilience4cata.configs.slow.retry.delay=500ms
resilience4cata.instances.orders.circuit-breaker.failure-rate-threshold=25
resilience4cata.instances."dev.resilience4cata.quarkus.guide.PaymentsGateway#charge(java.lang.String,long)".timeout.value=3s
%dev.resilience4cata.defaults.retry.max-attempts=2
```

- Os valores vêm do SmallRye Config, então toda fonte do Quarkus funciona: `application.properties`, YAML
  (`quarkus-config-yaml`), `.env`, propriedades de sistema, `-D` e expressões (`${…}`).
- **Os profiles são os do Quarkus**: `%dev.`, `%test.`, `%prod.` e os seus. As próprias chaves `profiles.<name>.*`
  do resilience4cata também continuam funcionando.
- **A precedência é a do Quarkus**: propriedades de sistema acima de variáveis de ambiente, acima de `application.properties`.
  As variáveis de ambiente usam os [nomes `R4C_` ou `RESILIENCE4CATA_`](configuration.md) do
  `resilience4cata-config` (o SmallRye não consegue mapeá-las de volta para chaves em camelCase). Um arquivo `resilience4cata.properties` no
  class path continua sendo lido, abaixo de todos eles.
- **Ids de instância** com algo além de letras, dígitos, `_` e `-` (o derivado `<type>#<method>(<parameter types>)`) vão entre
  aspas duplas, como acima.
- A configuração é lida uma vez, na inicialização, como em todo o resto do resilience4cata: não há recarregamento.
- As chaves sob `quarkus.resilience4cata.` são os próprios [switches](#switches) da extensão.

**Validação na inicialização.** O registry é criado quando a aplicação inicia, então uma chave desconhecida ou um valor inválido
a interrompe com todos os problemas de uma vez, e o arquivo e a linha onde cada chave foi definida:

```text
ERROR [io.quarkus.runtime.Application] Failed to start application
dev.resilience4cata.config.ConfigException: Invalid resilience4cata configuration (1 problem):
  [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.maxAtempts' (application.properties:2). Did you mean 'resilience4cata.defaults.retry.maxAttempts'? ...
```

Na inicialização, as chaves `resilience4cata.instances.<id>.*` também são verificadas contra as instâncias de policies criadas até
então ([`R4C-CFG-013`](../errors.md#r4c-cfg-013)). O Quarkus cria beans sob demanda, então o padrão é um aviso
(`quarkus.resilience4cata.verify-instances=warn`): os wrappers de interfaces são criados na inicialização, mas as classes
anotadas só no primeiro uso, a menos que sejam beans `@Startup`. Defina `fail` quando toda classe protegida for criada na
inicialização.

## Customizers e listeners :id=beans

Um bean `ResilienceRegistryCustomizer` ajusta o builder do registry, por exemplo uma config nomeada em código:

<!-- snippet: quarkus-customizer -->
```java
@Singleton
public class ResilienceSetup implements ResilienceRegistryCustomizer {

    @Override
    public void customize(ResilienceRegistry.Builder builder) {
        builder.retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
    }
}
```

Os customizers rodam na ordem de `@Priority`, antes das propriedades, então as propriedades prevalecem:
`resilience4cata.configs.slow.retry.delay` acima sobrescreve o delay do customizer e mantém seu `maxAttempts`.

Todo bean `EventListener` é registrado para o tipo de evento nos seus tipos de bean (um listener raw recebe todos os eventos):

<!-- snippet: quarkus-listener -->
```java
@Produces
@Singleton
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Um bean `Ticker` (o `ManualClock` do testkit) se torna o relógio do registry. Uma aplicação que produz seu próprio
bean `ResilienceRegistry` substitui o da extensão (customizers, listeners e métricas então não são aplicados); o
bean `ResilienceConfig` continua lá para construí-lo com `config.applyTo(builder)`.

## Switches :id=switches

| Propriedade | Fase | Padrão | Efeito |
|---|---|---|---|
| `quarkus.resilience4cata.beans.enabled` | build | `true` | Fazer das classes geradas os beans (subclasses substituem classes anotadas, wrappers representam beans de interface) |
| `quarkus.resilience4cata.beans.exclude` | build | vazio | Classes de beans (totalmente qualificadas) a deixar em paz |
| `quarkus.resilience4cata.allow-retry-inside-transaction` | build | `false` | Permitir `@Retry`/`@Hedge` em métodos `@Transactional` de classes anotadas em vez de falhar com R4C-QK-002 |
| `quarkus.resilience4cata.allow-missing-processor` | build | `false` | Fazer o build mesmo quando um bean tem anotações do resilience4cata mas nenhuma classe gerada (suas policies não rodam) em vez de falhar com R4C-QK-008 |
| `quarkus.resilience4cata.health.enabled` | build | `true` | O readiness check, quando o SmallRye Health está presente |
| `quarkus.resilience4cata.metrics.enabled` | build | `true` | Vincular o registry ao Micrometer ou ao OpenTelemetry |
| `quarkus.resilience4cata.context-propagation.enabled` | build | `true` | Levar o contexto do OpenTelemetry ao trabalho que as policies iniciam em outra thread ([contexto](async.md#context-frameworks)) *A partir da 1.4.0.* |
| `quarkus.resilience4cata.verify-instances` | runtime | `warn` | `fail`, `warn` ou `off` para chaves de instância que não correspondem a nada na inicialização |
| `quarkus.resilience4cata.health.down-when-open` | runtime | vazio | Ids de breakers (ou `*`) que deixam o readiness check DOWN enquanto abertos |
