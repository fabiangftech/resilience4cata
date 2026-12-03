# resilience4cata 1.3.0: Spring Boot 3 y Micronaut 4

Hasta ahora, las integraciones con Spring Boot y Micronaut necesitaban la última línea de cada framework. 1.3.0 añade dos módulos para la línea anterior: `resilience4cata-spring-boot3` para Spring Boot 3.5, y `resilience4cata-micronaut4` para Micronaut 4.10 sobre Java 21.

*3 de diciembre de 2026 · por [fabiangftech](https://github.com/fabiangftech), autor de resilience4cata*

## Por qué

`resilience4cata-spring` necesita Spring Boot 4.1, y `resilience4cata-micronaut` necesita Micronaut 5.2, que corre sobre Java 25. Muchas aplicaciones todavía no están ahí, y pasar a una nueva línea del framework es un proyecto en sí mismo. Sin estos módulos solo podían usar resilience4cata sin su integración: sin propiedades desde `application.yml`, sin health indicator, sin endpoint y con los beans armados a mano.

Un revisor pidió soporte para Spring Boot 3 antes de 1.0. No bloqueaba la versión, así que pasó a la [lista de trabajo después de 1.0](../plan-1.0.md), y 1.3.0 lo cierra.

## Los módulos nuevos

| Módulo | Framework | Java | En lugar de |
|---|---|---|---|
| `resilience4cata-spring-boot3` | Spring Boot 3.5.0 o una 3.5 más nueva | 21 | `resilience4cata-spring` (Spring Boot 4.1) |
| `resilience4cata-micronaut4` | Plataforma Micronaut 4.10.0 o una 4.10 más nueva | 21 | `resilience4cata-micronaut` (Micronaut 5.2, Java 25) |

Cada uno trae `core` y `config`, igual que el módulo al que reemplaza, y el BOM gestiona los cuatro. Usa uno de cada par, nunca los dos: contienen los mismos paquetes.

## Un solo árbol de fuentes, no un fork

Ninguno de los dos módulos tiene fuentes propias. El build vuelve a compilar las fuentes de `resilience4cata-spring` y `resilience4cata-micronaut`, contra el framework anterior:

- **Spring Boot 3.5:** Spring Boot 4 movió los health contributors y la autoconfiguración de Micrometer a módulos nuevos. El build devuelve los pocos imports afectados a donde los tiene Spring Boot 3, y todo lo demás compila sin cambios.
- **Micronaut 4.10:** cambia una clase. En Micronaut 5, la integración usa el filtro de beans del builder del contexto para que el bean sea la subclase generada en lugar de la clase que anotaste. El builder de Micronaut 4 no tiene ese filtro, así que esas definiciones las deja fuera del contexto una bean configuration que nunca se activa.

Así, una corrección o una funcionalidad llega a las dos líneas a la vez. Las propiedades, los beans, las métricas, el health indicator, el endpoint y los códigos de error son los mismos, y las guías de [Spring Boot](../guides/spring.md) y [Micronaut](../guides/micronaut.md) se aplican tal cual.

## Qué cambia

En **Spring Boot 3**, el health indicator es el de Spring Boot 3 (de `spring-boot-actuator`), y los clientes de servicios HTTP de Spring quedan para Spring Boot 4, que los tiene.

En **Micronaut 4** hay dos diferencias, por lo que le falta al framework:

- El compilador de Micronaut 4 no toma el tipo de bean que fija `@ResilientBean`, así que hay que escribirlo al lado. Sin él la aplicación no arranca, y [`R4C-MN-001`](../errors.md#r4c-mn-001) dice qué añadir.

<!-- not-compiled: Micronaut 4 only; resilience4cata-micronaut4's tests compile their fixtures this way -->
```java
@Singleton
@Bean(typed = Payments.class)        // Micronaut 4: next to @ResilientBean
@ResilientBean(Payments.class)
final class HttpPayments implements Payments { ... }
```

- Cuando una clase anotada y una subclase anotada de ella son beans, buscar la clase base sin calificador es ambiguo. Micronaut 5 lo resuelve, y Micronaut 4 necesita `@Primary` en la clase base o una inyección con calificador.

## Cómo se prueba

Cada módulo ejecuta la suite de tests completa del módulo del que viene, dos veces: en la versión más antigua soportada (Spring Boot 3.5.0, plataforma Micronaut 4.10.0) y en la última de su línea. Los únicos cambios en esos tests son los que haría una aplicación: los imports renombrados en Spring Boot 3, y `@Bean(typed)` y `@Primary` en Micronaut 4.

Las dos líneas también se construyen como imágenes nativas de GraalVM en la CI, donde una aplicación Spring Boot 3 y una Micronaut 4 sirven los mismos escenarios que las de Spring Boot 4, Micronaut 5, Quarkus y Java sin framework. La imagen de Micronaut 4 también prueba las interfaces con `@ResilientBean`, la configuración desde YAML y los métodos `Mono` y `Flux`, igual que la de Micronaut 5.

## Cuánto tiempo se mantienen

Estos módulos siguen a su línea del framework. Mientras el proyecto del framework siga publicando correcciones para ella, cada versión de resilience4cata los publica con las mismas funcionalidades que el módulo de la línea actual. Cuando deje de hacerlo, una versión menor posterior puede dejar de publicarlos, anunciado en el changelog con al menos una versión menor de antelación. Las versiones que ya están en Maven Central se quedan ahí. Los detalles están en la [página de compatibilidad](../reference/compatibility.md#framework-versions).

## Pruébalo

Para Spring Boot 3.5, con las anotaciones y el procesador como en la [página de instalación](../start/installation.md):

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

En Micronaut 4, mantén el procesador de Micronaut junto al de resilience4cata y añade la opción del compilador `-Ar4c.inject=micronaut`, como muestra la [página de instalación](../start/installation.md) para Micronaut 5.

## También en 1.3.0

- **Quarkus 4.** `resilience4cata-quarkus` funciona en Quarkus 4 y también en Quarkus 3.40 o más nuevo, sin cambios en la extensión. Sus tests corren en Quarkus 4.0 y en 3.40.1.
- **Beans por defecto de Quarkus sin `@DefaultBean`.** Una aplicación todavía puede reemplazar los `ResilienceConfig` y `ResilienceRegistry` de la extensión por los suyos. Ahora se marcan en tiempo de build, porque `@DefaultBean` está deprecado para su eliminación en Quarkus 4.

El resto está en el [changelog](../changelog.md). Como toda versión 1.x, 1.3.0 mantiene la API, el código generado y la configuración de 1.2.0: el código generado por un procesador 1.x anterior sigue funcionando con ella.

## Qué sigue

Si tu aplicación está en Spring Boot 3 o Micronaut 4 y algo de las guías no coincide con lo que ves, abre un [issue](https://github.com/fabiangftech/resilience4cata/issues) o una [discusión](https://github.com/fabiangftech/resilience4cata/discussions) en GitHub. Esos reportes son lo que hace que estos módulos reciban el mismo cuidado que los de la línea actual.
