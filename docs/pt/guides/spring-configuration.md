# Spring Boot: configuração

De onde o Spring Boot lê as configurações das políticas, os beans que personalizam o registro e os interruptores que desligam partes.

## Configuração :id=configuration

As policies leem as propriedades da aplicação sob `resilience4cata`, com as chaves da
[referência de configuração](../reference/configuration.md) em kebab-case ou camelCase:

<!-- snippet: spring-yaml -->
```yaml
resilience4cata:
  defaults:
    retry:
      delay: 50ms
    circuit-breaker:
      minimum-calls: 20
  configs:
    slow:
      retry.delay: 500ms
  instances:
    orders:
      circuit-breaker.failure-rate-threshold: 25
    "[dev.resilience4cata.spring.guide.StockClient#available(java.lang.String)]":
      timeout.value: 3s
```

- **Ids de instância** com algo além de letras, dígitos, `_` e `-` (o derivado `<type>#<method>(<parameter types>)`)
  vão entre colchetes, como o Spring escreve chaves de mapa: `"[com.acme.StockClient#available(java.lang.String)]"` em YAML,
  `resilience4cata.instances[com.acme.StockClient#available(java.lang.String)].timeout.value=3s` em
  `.properties`.
- **Listas** (`retry-on`, `abort-on`, `record-on`, `ignore-on`) podem ser listas YAML ou valores separados por vírgula.
- **Placeholders** (`${…}`) são resolvidos.
- **A precedência é a do Spring**: argumentos de linha de comando e propriedades de teste acima de propriedades de sistema, acima de variáveis
  de ambiente, acima de `application-<profile>.yml`, acima de `application.yml`. As variáveis de ambiente usam os
  [nomes `R4C_` ou `RESILIENCE4CATA_`](configuration.md) do `resilience4cata-config`. Um arquivo
  `resilience4cata.properties` no class path continua sendo lido, abaixo de todos eles.
- **Profiles**: documentos de profile do Spring (`application-prod.yml`, `spring.config.activate.on-profile`) são
  o caminho natural; as próprias chaves `profiles.<name>.*` do resilience4cata também continuam funcionando
  (`resilience4cata.profiles.active: ${spring.profiles.active:}` as une).
- A configuração é lida uma vez, na inicialização, como em todo o resto do resilience4cata: não há refresh.

**Validação na inicialização.** Uma chave desconhecida ou um valor inválido interrompe a inicialização com todos os problemas de uma vez, com
o arquivo e a linha onde foi definido:

```text
***************************
APPLICATION FAILED TO START
***************************

Description:

Invalid resilience4cata configuration (1 problem):

    [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (class path resource [application.yml] - 4:20). Did you mean 'resilience4cata.defaults.retry.max-attempts'? ...
```

Uma vez que os singletons existem, toda chave `resilience4cata.instances.<id>.*` deve corresponder a uma instância de policy, ou a
inicialização falha com [`R4C-CFG-013`](../errors.md#r4c-cfg-013). Com beans lazy ou pipelines construídos depois, defina
`resilience4cata.spring.verify-instances=warn` (o padrão com `spring.main.lazy-initialization=true`).

O módulo traz metadados de configuração do Spring Boot para as chaves `defaults` e os switches abaixo, que as IDEs
que os leem usam para completá-los e documentá-los.

## Customizers e listeners :id=beans

Um bean `ResilienceRegistryCustomizer` ajusta o builder do registry, por exemplo uma config nomeada em código:

<!-- snippet: spring-customizer -->
```java
@Bean
ResilienceRegistryCustomizer slowBackends() {
    return builder -> builder.retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

Os customizers rodam em `@Order`, antes das propriedades, então as propriedades prevalecem: `configs.slow.retry.delay` acima
sobrescreve o delay do customizer e mantém seu `maxAttempts`. Uma chave `defaults.<policy>.*` substitui o
`<policy>Defaults(...)` de um customizer para essa policy.

Todo bean `EventListener` é registrado para o tipo de evento da sua assinatura genérica (um listener raw recebe todos os
eventos):

<!-- snippet: spring-listener -->
```java
@Bean
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Os listeners rodam na thread que causou o evento ([eventos](observability.md#events)). Um bean listener não deve
depender de um bean protegido: o registry precisa do listener, e o bean protegido precisa do registry.

Um bean `Ticker` (o `ManualClock` do testkit) se torna o relógio do registry. Uma aplicação que define seu próprio
bean `ResilienceRegistry` substitui o auto-configurado (customizers e beans listener então não são
aplicados); o bean `ResilienceConfig` continua lá para construí-lo com `config.applyTo(builder)`.

## Switches :id=switches

| Propriedade | Padrão | Efeito |
|---|---|---|
| `resilience4cata.spring.wrap` | `true` | Substituir beans de interfaces anotadas pelo seu wrapper |
| `resilience4cata.spring.exclude` | vazio | Nomes de beans a deixar em paz: sem subclasse, sem wrapper, sem verificações |
| `resilience4cata.spring.allow-retry-inside-transaction` | `false` | Permitir `@Retry`/`@Hedge` em métodos transacionais de classes anotadas (uma transação para todas as tentativas) em vez de falhar com R4C-SPR-004 |
| `resilience4cata.spring.allow-missing-processor` | `false` | Iniciar mesmo quando um bean tem anotações do resilience4cata mas nenhuma classe gerada (suas policies não rodam) em vez de falhar com R4C-SPR-006 |
| `resilience4cata.spring.verify-instances` | `fail` (`warn` com inicialização lazy) | `fail`, `warn` ou `off` para chaves de instância que não correspondem a nada |
| `resilience4cata.spring.health.down-when-open` | vazio | Ids de breakers (ou `*`) que deixam o health DOWN enquanto abertos |
| `resilience4cata.spring.metrics.enabled` | `true` | Registrar os meters do Micrometer |
| `resilience4cata.spring.context-propagation.enabled` | `false` | Registrar um `MicrometerContextPropagator` quando `io.micrometer:context-propagation` está no class path ([contexto](async.md#context-frameworks)) *A partir da 1.4.0.* |
| `management.health.resilience4cata.enabled` | `true` | O health indicator |
