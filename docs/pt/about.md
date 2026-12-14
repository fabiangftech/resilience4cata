# Sobre :id=about

O resilience4cata coloca retries, circuit breakers, rate limiters, timeouts, bulkheads, hedges, limites adaptativos e
fallbacks sobre um método Java comum com uma única anotação, e faz o trabalho em tempo de compilação: um annotation
processor escreve o código que um desenvolvedor cuidadoso escreveria à mão, então em tempo de execução não há nada a
descobrir, nem proxy nem reflexão. É um projeto de código aberto sob a
[Apache License 2.0](https://github.com/fabiangftech/resilience4cata/blob/main/LICENSE).

## O nome :id=name

O *cata* de resilience4cata é pela minha filha recém-nascida.

## Por que existe :id=why

Quase todo serviço que chama outro precisa de resiliência, e em Java isso sempre significou escolher entre duas
concessões. As anotações, a forma mais legível de dizer "tente esta chamada de novo, e pare de chamá-la se continuar
falhando", só funcionam dentro de um framework que intercepta a chamada em tempo de execução: Spring AOP, AspectJ, um
container CDI. A alternativa é envolver cada chamada à mão com uma API programática.

O resilience4cata faz o compilador ler as anotações. Assim as policies funcionam em qualquer programa Java, com ou sem
framework, e o código gerado pode ser medido e mantido sem alocação no caminho que toda chamada bem-sucedida percorre.
O raciocínio por trás de cada decisão está nas [decisões de design](design.md), e a comparação com as outras
bibliotecas nos [documentos de pesquisa](research/01-landscape.md).

## Como é construído :id=principles

Algumas regras moldam cada mudança:

- **Medido, não prometido.** Cada número de desempenho deste site vem de um benchmark do repositório, com sua
  configuração, sua máquina e sua margem de erro, em [benchmarks](benchmarks.md). O CI reprova um pull request que
  faça um caminho de sucesso alocar.
- **Corridas são testadas, não esperadas.** O código concorrente é verificado de forma determinística por meio de
  seams de teste, com [jcstress](https://github.com/openjdk/jcstress) em ARM e x86, e com model checking; os testes de
  mutação confirmam que os testes percebem uma linha quebrada ([verificação](verification.md)).
- **A compatibilidade é uma promessa cumprida por testes.** Dentro da 1.x a API, o código gerado e a configuração
  continuam compatíveis: o código gerado por um processor mais antigo roda em versões mais novas, e cada nome de
  métrica, caminho de endpoint, chave de configuração e código de erro está listado em um arquivo de contrato que o
  build compara ([compatibilidade](reference/compatibility.md)).
- **Os erros se explicam sozinhos.** Cada erro tem um código `R4C-…` estável, com uma página que diz o que o provoca e
  como corrigi-lo ([erros](errors.md)).
- **A documentação faz parte do código.** Os exemplos deste site são compilados e executados como testes, e cada
  página existe em inglês, espanhol, português e chinês.

## Em que ponto está :id=status

A primeira versão, a 0.1.0, foi publicada em 25 de outubro de 2026, e a 1.0.0, a primeira estável, em 21 de novembro
de 2026. O [changelog](changelog.md) lista cada versão desde então, e o [roadmap](roadmap.md) o que vem a seguir. A
biblioteca funciona sozinha em Java 21+ puro, e tem integrações para Spring Boot, Micronaut e Quarkus, incluindo
imagens nativas do GraalVM.

## O autor :id=author

Sou Fabián G, autor e mantenedor do resilience4cata. Você pode me encontrar no
[LinkedIn](https://www.linkedin.com/in/fabian-gf).

## Participe :id=contact

- **Perguntas e ideias:** [GitHub Discussions](https://github.com/fabiangftech/resilience4cata/discussions).
- **Bugs:** uma [issue](https://github.com/fabiangftech/resilience4cata/issues) com o código `R4C-…`, se houver, a
  anotação ou configuração envolvida, e as versões do Java e do resilience4cata.
- **Problemas de segurança:** um
  [relatório privado de vulnerabilidade](https://github.com/fabiangftech/resilience4cata/security/advisories/new),
  não uma issue pública.
- **O que tem suporte:** quais versões recebem correções, em quais versões do Java e dos frameworks, e o que
  esperar do mantenedor: [Suporte](reference/support.md).
- **Código e documentação:** pull requests são bem-vindos; o
  [guia de contribuição](https://github.com/fabiangftech/resilience4cata/blob/main/CONTRIBUTING.md) explica como
  compilar, testar e medir uma mudança.

Se o resilience4cata é útil para você, uma estrela no [GitHub](https://github.com/fabiangftech/resilience4cata) ajuda
outras pessoas a encontrá-lo.
