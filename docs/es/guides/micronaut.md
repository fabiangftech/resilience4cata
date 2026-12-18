# Micronaut

Usa resilience4cata en una aplicación Micronaut 5: el código generado protege los beans anotados, el registro se
configura desde `application.yml` y el módulo de gestión de Micronaut obtiene un indicador de salud, un endpoint y
métricas.

El módulo `resilience4cata-micronaut` (disponible desde 0.5.0) no añade nada al camino de la llamada: no hay
advice `@Around` ni interceptores. Un bean protegido *es* la clase que generó el procesador de anotaciones, así que
una llamada cuesta lo mismo que sin Micronaut.

**Requisitos:** Micronaut 5.2 o posterior (el módulo se compila contra Micronaut core 5.2.0, y sus tests se
ejecutan tanto en core 5.2.0 como en la plataforma 5.2.2) y **Java 25**, que el propio Micronaut 5 exige. Este módulo es la única excepción a la base Java
21 de resilience4cata: se compila con `--release 25`; todos los demás módulos siguen en Java 21. Para Micronaut 4 y Java 21, mira
[Micronaut 4](#micronaut-4).

## En esta guía :id=pages

- [Beans anotados](micronaut-beans.md): clases anotadas, interfaces, clientes y beans reactivos.
- [Cada política](micronaut-policies.md): cada política sobre un bean realista, ajustada desde la configuración.
- [Configuración](micronaut-configuration.md): de dónde salen los ajustes, customizers, listeners e interruptores.
- [Métricas y salud](micronaut-observability.md): métricas, salud y el endpoint de gestión.
- [Tests e imágenes nativas](micronaut-testing.md): cómo probar los beans protegidos, e imágenes nativas.

## Instalación :id=install

Añade el módulo y, como para cualquier uso de las anotaciones, el procesador de anotaciones
([instalación](../start/installation.md)). El módulo trae `resilience4cata-core` y `resilience4cata-config`. La
opción del compilador `-Ar4c.inject=micronaut` convierte las subclases generadas de las clases anotadas en beans de
Micronaut ([clases anotadas](micronaut-beans.md#classes)); no hace falta si solo anotas interfaces.

<!-- tabs:start -->

#### **Gradle**

```groovy
plugins {
    id 'io.micronaut.application' version '5.0.2' // adds micronaut-inject-java to the processor path
}

dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.4.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.4.0')

    implementation 'dev.resilience4cata:resilience4cata-micronaut'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics
    implementation 'io.micronaut:micronaut-management'                // optional: health and endpoint
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}

tasks.withType(JavaCompile).configureEach {
    options.compilerArgs.add('-Ar4c.inject=micronaut') // annotated classes become Micronaut beans
}
```

#### **Gradle (Kotlin)**

```kotlin
plugins {
    id("io.micronaut.application") version "5.0.2" // adds micronaut-inject-java to the processor path
}

dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.4.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-micronaut")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics
    implementation("io.micronaut:micronaut-management")                // optional: health and endpoint
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Ar4c.inject=micronaut") // annotated classes become Micronaut beans
}
```

#### **Maven**

```xml
<!-- with micronaut-parent as the parent, and resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micronaut</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>

<!-- in the maven-compiler-plugin configuration -->
<annotationProcessorPaths combine.children="append">
  <!-- micronaut-parent already lists micronaut-inject-java: append ours -->
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.4.0</version>
  </path>
</annotationProcessorPaths>
<compilerArgs combine.children="append">
  <arg>-Ar4c.inject=micronaut</arg>
</compilerArgs>
```

<!-- tabs:end -->

Lo que necesitan las métricas, la salud y el endpoint está en [Qué añadir](micronaut-observability.md#dependencies).

Sin el plugin de Gradle de Micronaut, pon tú mismo `io.micronaut:micronaut-inject-java` en `annotationProcessor`,
con el BOM de la plataforma Micronaut. **El orden de los dos procesadores no importa**: el de Micronaut nunca
reclama anotaciones y el nuestro solo reclama las suyas, así que cada uno lo ve todo (el build del módulo compila
las mismas fuentes en los dos órdenes y compara el resultado). Lombok, si lo usas, va primero, como dice la propia
documentación de Micronaut ([con Lombok](annotated-classes.md#con-lombok)).

> Sin el procesador de anotaciones no se genera nada, así que crear un bean de una clase anotada falla con
> [`R4C-MN-007`](../errors.md#r4c-mn-007), y un `@ResilientBean` con [`R4C-RT-003`](../errors.md#r4c-rt-003), en vez de
> ejecutarlos sin protección. La comprobación lee los archivos de clase (las anotaciones tienen retención `CLASS`),
> así que no se ejecuta en una imagen nativa. `resilience4cata.micronaut.allow-missing-processor=true` la desactiva.

### Micronaut 4 :id=micronaut-4

En una aplicación Micronaut 4.10 sobre Java 21, depende de `resilience4cata-micronaut4` (desde 1.3.0) en lugar de
`resilience4cata-micronaut`; la BOM gestiona ambos. Es la misma integración, compilada desde las mismas fuentes para
Micronaut 4.10 y Java 21, así que esta guía vale igual: los mismos paquetes, propiedades, beans, códigos de error,
indicador de salud y endpoint. Pon solo uno de los dos módulos en el classpath.

```groovy
implementation 'dev.resilience4cata:resilience4cata-micronaut4'   // in place of resilience4cata-micronaut
```

Dos diferencias, ambas por lo que le falta a Micronaut 4:

- El compilador de Micronaut 4 no toma el tipo de bean que fija `@ResilientBean`, así que escríbelo al lado con
  `@Bean(typed = ...)`; sin él, el arranque falla con [`R4C-MN-001`](../errors.md#r4c-mn-001), que lo indica.

<!-- not-compiled: solo Micronaut 4; los tests de resilience4cata-micronaut4 compilan así sus fixtures -->
```java
@Singleton
@Bean(typed = Payments.class)        // Micronaut 4: next to @ResilientBean
@ResilientBean(Payments.class)
final class HttpPayments implements Payments { ... }
```

- Cuando una clase anotada y una subclase anotada de ella son beans, buscar la clase base sin calificador es ambiguo
  (Micronaut 5 lo resuelve a la subclase generada de la base). Marca la clase base `@Primary`, que su subclase
  generada también lleva, o inyéctala con calificador.

Se prueba en la plataforma Micronaut 4.10.0, la más antigua soportada, y en la última 4.10, con los mismos tests
del módulo de Micronaut 5. La CI del proyecto también construye una aplicación Micronaut 4 como imagen nativa y
prueba en ella los escenarios compartidos, las interfaces con `@ResilientBean`, la configuración desde YAML y los
métodos `Mono` y `Flux`.

## Coste por llamada :id=cost

Un bean de una clase anotada es su subclase generada, y a una interfaz anotada se llega a través de su wrapper
generado: no se ejecuta ningún interceptor en la llamada.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 25, Micronaut 5.2.2, resilience4cata 0.13.0 frente a los interceptores de
> resilience4j-micronaut 2.4.0 con configuración equivalente, nanosegundos por llamada con 1 / 4 threads.
> resilience4cata asigna 0 B en todas las filas. De
> [Beans de framework y una comparación completa (2026-11-01)](../benchmarks.md#frameworks).

| Llamada | resilience4cata | resilience4j-micronaut |
|---|---:|---:|
| Retry, el primer intento tiene éxito | 1.1 / 1.0 | 104.8 / 100.4 |
| Circuit breaker | 1.5 / 1.5 | 304.5 / 1500.7 |
| Bulkhead | 20.7 / 279.9 | 490.2 / 2797.8 |
| Retry, breaker, rate limiter y bulkhead | 62.1 / 268.2 | 1117.9 / 3474.8 |

Los `@Retryable` y `@CircuitBreaker` del propio Micronaut, medidos en la misma corrida, cuestan de 1,0 a 1,8 µs y de
2,3 a 3,6 KB por llamada.

## Límites :id=limits

- Micronaut tiene sus propios `@Retryable`, `@CircuitBreaker` y `@Fallback` en `io.micronaut.retry.annotation`:
  revisa los imports, un IDE puede elegir el equivocado. No los combines con los de resilience4cata en un mismo
  método.
- Interfaces anotadas: inyecta la interfaz; las llamadas sobre `this` dentro de la implementación no están
  protegidas; una interfaz anotada por `@ResilientBean`.
- Las clases anotadas necesitan `-Ar4c.inject=micronaut` para que Micronaut las cree, o un factory. Solo se deja
  fuera la definición de bean de la propia clase: los beans de subclases, los beans de la clase que crean métodos
  `@Factory` y el `@MockBean` de un test se mantienen. Las clases `@Factory` no pueden anotarse.
- No pongas políticas en clases de configuración (`@ConfigurationProperties`, `@EachProperty`). El procesador de
  Micronaut escribe sus metadatos de configuración una vez por ronda de compilación, y ve la subclase generada una
  ronda después, así que avisa `Error occurred writing configuration metadata`, lo que hace fallar un build con
  `-Werror`. Pon la configuración en su propia clase y las políticas en un bean que la reciba:
  `@EachBean(BackendConfig.class)` da un bean protegido por cada entrada de `@EachProperty`.
- Con clases anotadas, la AOP de Micronaut se ejecuta fuera de las políticas; un método transaccional reintentado o
  con hedge falla ([`R4C-MN-005`](../errors.md#r4c-mn-005)) salvo que se permita.
- Los métodos que el constructor llama sobre `this` se ejecutan antes de que las políticas estén listas
  ([clases anotadas](annotated-classes.md)).
- La única operación de escritura del endpoint es la de un breaker (`force-open`, `reset`); sin refresco de la
  configuración. El [historial de eventos](micronaut-observability.md#events) está apagado por defecto. Micronaut 4 y Java 21: [Micronaut 4](#micronaut-4).

**Comparado con `micronaut-retry` y resilience4j-micronaut.** Ambos funcionan mediante la AOP `@Around` de
Micronaut: cada llamada interceptada pasa en tiempo de ejecución por una cadena de interceptores de métodos, y la
configuración se busca por método. Las políticas de resilience4cata son código generado que Micronaut solo
instancia. [Coste por llamada](#cost) las compara con resilience4j-micronaut y con las anotaciones del propio
Micronaut.
