# Quarkus: métricas e saúde

O que o Quarkus obtém do registro: métricas, saúde e uma visão de cada instância.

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
