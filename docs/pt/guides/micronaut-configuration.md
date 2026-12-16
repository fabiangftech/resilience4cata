# Micronaut: configuração

De onde o Micronaut lê as configurações das políticas, os beans que personalizam o registro e os interruptores que desligam partes.

## Configuração :id=configuration

As políticas leem a configuração da aplicação sob `resilience4cata`, com as chaves da
[referência de configuração](../reference/configuration.md) em kebab-case ou camelCase:

<!-- snippet: micronaut-yaml -->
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
    '"dev.resilience4cata.micronaut.guide.StockClient#available(java.lang.String)"':
      timeout.value: 3s
```

- **Ids de instância** com algo além de letras, dígitos, `_` e `-` (o derivado `<type>#<method>(<parameter types>)`)
  contêm pontos, que o Micronaut leria como aninhamento: escreva o id entre aspas duplas dentro da chave YAML, como
  acima (`'"com.acme.StockClient#available(java.lang.String)"'`), ou dê um `name` à política.
- **Listas** (`retry-on`, `abort-on`, `record-on`, `ignore-on`) podem ser listas YAML ou valores separados por vírgula.
- **Placeholders** (`${…}`) são resolvidos.
- **A precedência é a do Micronaut**: linha de comando acima de propriedades de sistema acima de variáveis de ambiente acima de
  `application-<environment>.yml` acima de `application.yml`. As variáveis de ambiente usam os
  [nomes `R4C_` ou `RESILIENCE4CATA_`](configuration.md) de `resilience4cata-config`, lidos como estão em vez de
  passar pelo mapeamento do Micronaut. Um arquivo `resilience4cata.properties` no class path continua sendo lido, abaixo de todos
  eles.
- **Ambientes**: os do Micronaut (`application-prod.yml`) são o caminho natural; as próprias chaves
  `profiles.<name>.*` do resilience4cata também continuam funcionando, separadamente.
- A configuração é lida uma vez, na inicialização, como em todo o resto do resilience4cata: não há refresh, e os
  beans não são `@Refreshable`.

**Validação na inicialização.** A configuração e o registry são beans `@Context`, então uma chave desconhecida ou um valor
inválido para a inicialização com todos os problemas de uma vez, nomeando o arquivo onde foi definido (o Micronaut não guarda números
de linha):

```text
Bean definition [dev.resilience4cata.config.ResilienceConfig] could not be loaded: Error instantiating bean of type [dev.resilience4cata.config.ResilienceConfig]

Message: Invalid resilience4cata configuration (2 problems):
  [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (application.yml): ... Did you mean 'resilience4cata.defaults.retry.max-attempts'?
  [R4C-CFG-002] invalid value 'soon' for 'resilience4cata.defaults.retry.delay' (application.yml): ...
```

Na inicialização, cada chave `resilience4cata.instances.<id>.*` deve corresponder a uma instância de política
([`R4C-CFG-013`](../errors.md#r4c-cfg-013)). O Micronaut cria singletons de forma preguiçosa por padrão, então as instâncias da
maioria dos beans ainda não existem nesse momento: uma chave sem correspondência é apenas registrada como aviso, que pode ser um alarme falso. Quando
o contexto cria seus singletons de forma antecipada (`eagerInitSingletons(true)`), as instâncias dos singletons existem e uma
chave sem correspondência para a inicialização, a menos que a aplicação tenha beans protegidos que não são singletons
(`@Prototype`, `@Refreshable`, escopo de requisição), cujas instâncias aparecem quando são criados: então continua sendo um
aviso. `resilience4cata.micronaut.verify-instances` (`fail`, `warn`, `off`) sobrescreve tudo isso.

## Personalizando o registry :id=beans

Personalize o builder do registry do jeito do Micronaut, com um `BeanCreatedEventListener`, por exemplo uma config nomeada
no código:

<!-- snippet: micronaut-customizer -->
```java
@Singleton
BeanCreatedEventListener<ResilienceRegistry.Builder> slowBackends() {
    return event -> event.getBean().retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

Os listeners rodam em `@Order`, antes da configuração, então a configuração vence: `configs.slow.retry.delay` acima
sobrescreve o delay do listener e mantém seu `maxAttempts`. Uma chave `defaults.<policy>.*` substitui o
`<policy>Defaults(...)` de um listener para essa política.

Todo bean `EventListener` é registrado para o tipo de evento da sua assinatura genérica (um listener raw recebe todos os
eventos):

<!-- snippet: micronaut-listener -->
```java
@Singleton
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Os listeners rodam na thread que causou o evento ([eventos](observability.md#events)). Um bean listener não pode
depender de um bean protegido: o registry precisa do listener, e o bean protegido precisa do registry.

Um bean `Ticker` (o `ManualClock` do testkit) se torna o relógio do registry. Para construir o registry você mesmo,
declare um bean com `@Replaces(ResilienceRegistry.class)`; o bean `ResilienceConfig` continua lá para aplicar
a configuração com `config.applyTo(builder)`.

## Chaves de ativação :id=switches

| Propriedade | Padrão | Efeito |
|---|---|---|
| `resilience4cata.micronaut.verify-instances` | `warn` (`fail` com singletons antecipados) | `fail`, `warn` ou `off` para chaves de instância que não correspondem a nenhuma instância na inicialização |
| `resilience4cata.micronaut.exclude` | vazio | Nomes de classe totalmente qualificados de beans a deixar de lado: não são envolvidos, e R4C-MN-004 e R4C-MN-005 não são verificados. Ao contrário do `exclude` do Spring e do Quarkus, ele não consegue impedir que uma classe anotada seja substituída por sua subclasse gerada quando é compilada com `-Ar4c.inject=micronaut` (o Micronaut escolhe as definições de bean antes de ler a configuração). Para executar uma classe sem suas políticas em qualquer framework, desligue-as: `resilience4cata.instances.<id>.<policy>.enabled=false` |
| `resilience4cata.micronaut.allow-retry-inside-transaction` | `false` | Permite `@Retry`/`@Hedge` em métodos transacionais de classes anotadas (uma transação para todas as tentativas) em vez de falhar com R4C-MN-005 |
| `resilience4cata.micronaut.allow-missing-processor` | `false` | Cria um bean de uma classe anotada que não tem subclasse gerada (suas políticas não rodam) em vez de falhar com R4C-MN-007 |
| `resilience4cata.micronaut.health.enabled` | `true` | O health indicator |
| `resilience4cata.micronaut.health.down-when-open` | vazio | Ids de breakers (ou `*`) que tornam o health DOWN enquanto abertos |
| `resilience4cata.micronaut.metrics.enabled` | `true` | Registra os medidores do Micrometer |
| `resilience4cata.micronaut.context-propagation.enabled` | `true` | Leva o `PropagatedContext` do Micronaut ao trabalho que as policies iniciam em outra thread ([contexto](async.md#context-frameworks)) *A partir da 1.4.0.* |
