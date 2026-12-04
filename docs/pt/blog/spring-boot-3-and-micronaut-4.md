# resilience4cata 1.3.0: Spring Boot 3 e Micronaut 4

Até agora, as integrações com Spring Boot e Micronaut precisavam da linha mais recente de cada framework. A 1.3.0 adiciona dois módulos para a linha anterior: `resilience4cata-spring-boot3` para o Spring Boot 3.5, e `resilience4cata-micronaut4` para o Micronaut 4.10 sobre Java 21.

*3 de dezembro de 2026 · por [fabiangftech](https://github.com/fabiangftech), autor do resilience4cata*

## Por quê :id=why

O `resilience4cata-spring` precisa do Spring Boot 4.1, e o `resilience4cata-micronaut` precisa do Micronaut 5.2, que roda sobre Java 25. Muitas aplicações ainda não estão lá, e migrar para uma nova linha do framework é um projeto à parte. Sem esses módulos elas só podiam usar o resilience4cata sem a integração: sem propriedades vindas do `application.yml`, sem health indicator, sem endpoint e com os beans montados à mão.

Um revisor pediu suporte ao Spring Boot 3 antes da 1.0. Isso não bloqueava a versão, então foi para a [lista de trabalho depois da 1.0](../plan-1.0.md), e a 1.3.0 o conclui.

## Os módulos novos :id=the-new-modules

| Módulo | Framework | Java | No lugar de |
|---|---|---|---|
| `resilience4cata-spring-boot3` | Spring Boot 3.5.0 ou uma 3.5 mais nova | 21 | `resilience4cata-spring` (Spring Boot 4.1) |
| `resilience4cata-micronaut4` | Plataforma Micronaut 4.10.0 ou uma 4.10 mais nova | 21 | `resilience4cata-micronaut` (Micronaut 5.2, Java 25) |

Cada um traz `core` e `config`, como o módulo que substitui, e o BOM gerencia os quatro. Use um de cada par, nunca os dois: eles contêm os mesmos pacotes.

## Uma só árvore de fontes, não um fork :id=one-source-tree-not-a-fork

Nenhum dos dois módulos tem fontes próprias. O build compila de novo as fontes do `resilience4cata-spring` e do `resilience4cata-micronaut`, contra o framework anterior:

- **Spring Boot 3.5:** o Spring Boot 4 moveu os health contributors e a autoconfiguração do Micrometer para módulos novos. O build devolve os poucos imports envolvidos para onde o Spring Boot 3 os tem, e todo o resto compila sem mudanças.
- **Micronaut 4.10:** muda uma classe. No Micronaut 5, a integração usa o filtro de beans do builder do contexto para que o bean seja a subclasse gerada no lugar da classe que você anotou. O builder do Micronaut 4 não tem esse filtro, então quem deixa essas definições fora do contexto é uma bean configuration que nunca é ativada.

Assim, uma correção ou uma funcionalidade chega às duas linhas ao mesmo tempo. As propriedades, os beans, as métricas, o health indicator, o endpoint e os códigos de erro são os mesmos, e os guias de [Spring Boot](../guides/spring.md) e [Micronaut](../guides/micronaut.md) valem como estão.

## O que muda :id=what-differs

No **Spring Boot 3**, o health indicator é o do Spring Boot 3 (do `spring-boot-actuator`), e os clientes de serviços HTTP do Spring ficam com o Spring Boot 4, que os tem.

No **Micronaut 4** há duas diferenças, pelo que falta ao framework:

- O compilador do Micronaut 4 não pega o tipo de bean que o `@ResilientBean` define, então escreva-o ao lado. Sem ele a aplicação não sobe, e o [`R4C-MN-001`](../errors.md#r4c-mn-001) diz o que adicionar.

<!-- not-compiled: Micronaut 4 only; resilience4cata-micronaut4's tests compile their fixtures this way -->
```java
@Singleton
@Bean(typed = Payments.class)        // Micronaut 4: next to @ResilientBean
@ResilientBean(Payments.class)
final class HttpPayments implements Payments { ... }
```

- Quando uma classe anotada e uma subclasse anotada dela são beans, buscar a classe base sem qualificador é ambíguo. O Micronaut 5 resolve isso, e o Micronaut 4 precisa de `@Primary` na classe base ou de uma injeção com qualificador.

## Como é testado :id=how-it-is-tested

Cada módulo roda a suíte de testes completa do módulo de onde vem, duas vezes: na versão mais antiga suportada (Spring Boot 3.5.0, plataforma Micronaut 4.10.0) e na mais recente da sua linha. As únicas mudanças nesses testes são as que uma aplicação faria: os imports renomeados no Spring Boot 3, e `@Bean(typed)` e `@Primary` no Micronaut 4.

As duas linhas também são construídas como imagens nativas do GraalVM na CI, onde uma aplicação Spring Boot 3 e uma Micronaut 4 servem os mesmos cenários que as de Spring Boot 4, Micronaut 5, Quarkus e Java puro. A imagem do Micronaut 4 também testa as interfaces com `@ResilientBean`, a configuração vinda do YAML e os métodos `Mono` e `Flux`, como a do Micronaut 5.

## Por quanto tempo ficam :id=how-long-they-stay

Esses módulos acompanham a sua linha do framework. Enquanto o projeto do framework ainda publicar correções para ela, cada versão do resilience4cata os publica com as mesmas funcionalidades do módulo da linha atual. Quando parar, uma versão menor posterior pode deixar de publicá-los, anunciado no changelog com pelo menos uma versão menor de antecedência. As versões que já estão no Maven Central continuam lá. Os detalhes estão na [página de compatibilidade](../reference/compatibility.md#framework-versions).

## Experimente :id=try-it

Para o Spring Boot 3.5, com as anotações e o processador como na [página de instalação](../start/installation.md):

<!-- tabs:start -->

#### **Gradle**

<!-- not-compiled: build configuration -->
```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-spring-boot3'    // or resilience4cata-micronaut4
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'
}
```

#### **Gradle (Kotlin)**

<!-- not-compiled: build configuration -->
```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-spring-boot3")    // or resilience4cata-micronaut4
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")
}
```

#### **Maven**

<!-- not-compiled: build configuration -->
```xml
<!-- with resilience4cata-bom 1.3.0 imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-spring-boot3</artifactId>   <!-- or resilience4cata-micronaut4 -->
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>
<!-- and resilience4cata-processor 1.3.0 in annotationProcessorPaths -->
```

<!-- tabs:end -->

No Micronaut 4, mantenha o processador do Micronaut ao lado do processador do resilience4cata e adicione a opção do compilador `-Ar4c.inject=micronaut`, como a [página de instalação](../start/installation.md) mostra para o Micronaut 5.

## Também na 1.3.0 :id=also-in-130

- **Quarkus 4.** O `resilience4cata-quarkus` funciona no Quarkus 4 e também no Quarkus 3.40 ou mais novo, sem mudança na extensão. Os testes dele rodam no Quarkus 4.0 e no 3.40.1.
- **Beans padrão do Quarkus sem `@DefaultBean`.** Uma aplicação ainda pode substituir o `ResilienceConfig` e o `ResilienceRegistry` da extensão pelos seus. Agora eles são marcados em tempo de build, porque o `@DefaultBean` está depreciado para remoção no Quarkus 4.

O resto está no [changelog](../changelog.md). Como toda versão 1.x, a 1.3.0 mantém a API, o código gerado e a configuração da 1.2.0: o código gerado por um processador 1.x anterior continua rodando nela.

## O que vem a seguir :id=what-comes-next

Se a sua aplicação está no Spring Boot 3 ou no Micronaut 4 e algo nos guias não bate com o que você vê, abra uma [issue](https://github.com/fabiangftech/resilience4cata/issues) ou uma [discussão](https://github.com/fabiangftech/resilience4cata/discussions) no GitHub. São esses relatos que fazem esses módulos receberem o mesmo cuidado que os da linha atual.
