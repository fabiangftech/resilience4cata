# Suporte

Quais versões recebem correções, onde o resilience4cata roda e o que esperar ao pedir ajuda. O que uma versão mantém
da anterior está em [Compatibilidade](compatibility.md); como reportar uma vulnerabilidade, na
[política de segurança](https://github.com/fabiangftech/resilience4cata/blob/main/SECURITY.md).

## Versões que recebem correções :id=versions

| Versão | Correções de bugs | Correções de segurança |
|---|---|---|
| A última minor da 1.x | Sim, como patch dessa minor | Sim, como patch dessa minor |
| Minors anteriores da 1.x | Não: atualize para a última minor | Não: atualize para a última minor |
| 1.x depois que a 2.0.0 sair | Não | Sim, na última minor da 1.x, por 12 meses depois da 2.0.0 |
| 0.x | Não: atualize para a 1.x | Não: atualize para a 1.x |

Atualizar dentro da 1.x não deve exigir nenhuma mudança da sua parte: a API, o código gerado, as chaves de
configuração, as métricas e os códigos de erro continuam compatíveis, e o CI compara cada mudança com a última versão
([como é verificado](compatibility.md#how-it-is-checked)). Por isso uma correção vai só para a última minor.

A 2.0.0 não tem data. Quando tiver, o [changelog](../changelog.md) e esta página dirão quando terminam os 12 meses.

## Java e plataformas :id=platforms

- **Java 21 ou mais recente**, para compilar e para executar. Todos os módulos são compilados com `--release 21`,
  exceto `resilience4cata-micronaut`, que precisa do Java 25 como o Micronaut 5.
- **Testado a cada mudança:** Java 21 e 25 no Linux, e imagens nativas GraalVM de aplicações Java puras, Spring Boot
  e Micronaut.
- **Testado toda semana:** a última versão do Java e o build early-access da próxima, e o Windows. Uma falha num
  build early-access é reportada, não corrigida às pressas: o build ainda pode mudar.
- **O macOS não é testado periodicamente**, nem antes de uma versão: a biblioteca é pensada para rodar em Linux em
  produção. A execução semanal pode incluir o macOS quando iniciada à mão.
- Um bug que só aparece numa versão mais nova do Java é um bug como qualquer outro, corrigido na última minor.

## Frameworks :id=frameworks

| Integração | Versão mais antiga suportada |
|---|---|
| `resilience4cata-spring` | Spring Boot 4.1 |
| `resilience4cata-spring-boot3` | Spring Boot 3.5 |
| `resilience4cata-micronaut` | Micronaut 5.2, no Java 25 |
| `resilience4cata-micronaut4` | Micronaut 4.10, no Java 21 |
| `resilience4cata-quarkus` | Quarkus 3.40, Quarkus 4 incluído |

Cada integração é testada na sua versão mais antiga suportada e na última da sua linha. Um módulo para uma linha
anterior de um framework recebe cada versão enquanto esse framework ainda corrige a linha; quando ele para, o módulo
pode deixar de ser publicado, com aviso uma minor antes ([versões dos frameworks](compatibility.md#framework-versions)).

## Pedindo ajuda :id=help

O resilience4cata tem um único mantenedor. Perguntas e bugs são respondidos conforme a disponibilidade, sem prazo;
vulnerabilidades recebem resposta em sete dias.

- **Perguntas e ideias:** [GitHub Discussions](https://github.com/fabiangftech/resilience4cata/discussions).
- **Bugs:** uma [issue](https://github.com/fabiangftech/resilience4cata/issues) com o código `R4C-…` se houver, a
  anotação ou a configuração envolvida, e as versões do Java, do resilience4cata e do framework. Um teste que falha,
  ou poucas linhas que o reproduzam, é o que faz a correção sair mais rápido.
- **Vulnerabilidades:** um
  [relatório privado de vulnerabilidade](https://github.com/fabiangftech/resilience4cata/security/advisories/new),
  nunca uma issue pública ([política de segurança](https://github.com/fabiangftech/resilience4cata/blob/main/SECURITY.md)).

Se a sua empresa depende do resilience4cata, o [GitHub Sponsors](https://github.com/sponsors/fabiangftech) paga o
tempo que isso leva.
