# Instalación

Para empezar bastan dos líneas: `resilience4cata-all` y el procesador de anotaciones. Esta página cubre esa forma, los módulos por separado, Gradle y Maven, los IDE, JPMS y otros procesadores de anotaciones.

**Requisitos:** Java 21 o posterior, tanto para compilar como para ejecutar (los jars se compilan con `--release 21` y se prueban en Java 21 y 25). Coordenadas: groupId `dev.resilience4cata`, versión `1.3.0`, en Maven Central (estable desde 1.0.0: dentro de 1.x se mantiene [compatible](../reference/compatibility.md); la última versión 0.x es 0.13.0).

## Los artefactos

| Artefacto | Qué es | Scope |
|---|---|---|
| `resilience4cata-bom` | Alinea las versiones de todos los artefactos de abajo | `platform(...)` (Gradle), `import` (Maven) |
| `resilience4cata-all` | Desde 0.8.0. Una sola dependencia para `core`, `annotations` y `config`, sin código propio ([la forma corta](#la-forma-corta)) | `implementation` (Gradle), `compile` por defecto (Maven) |
| `resilience4cata-core` | Políticas, `ResilienceRegistry`, `Resilient`, `Pipeline`, eventos, snapshots. Su única dependencia es JSpecify (`org.jspecify:jspecify`) | `implementation` (Gradle), `compile` por defecto (Maven) |
| `resilience4cata-annotations` | `@Retry`, `@Hedge`, `@CircuitBreaker`, `@RateLimiter`, `@AdaptiveLimit`, `@Timeout`, `@Bulkhead`, `@Fallback`, `@ResiliencePolicy`, `@PolicyOrder`. Retención `CLASS`, así que no hacen falta en tiempo de ejecución | `compileOnly` (Gradle), `provided` (Maven) |
| `resilience4cata-processor` | El procesador de anotaciones que genera el código. **Obligatorio** cuando usas las anotaciones: no hay alternativa por reflexión | `annotationProcessor` (Gradle), `annotationProcessorPaths` (Maven). Nunca en el class path de ejecución |
| `resilience4cata-config` | Opcional. Configuración externa: archivos properties, variables de entorno, propiedades del sistema ([guía de configuración](../guides/configuration.md)) | `implementation` / scope por defecto |
| `resilience4cata-micrometer` | Opcional, desde 0.3.0. Métricas de Micrometer: counters a partir de eventos, gauges para breakers, bulkheads y rate limiters ([guía de Micrometer](../guides/micrometer.md)). Trae `micrometer-core` | `implementation` / scope por defecto |
| `resilience4cata-reactor` | Opcional, desde 0.11.0. Project Reactor: métodos anotados que devuelven `Mono` o `Flux`, y `MonoPipelineOperator`/`FluxPipelineOperator` ([guía de Project Reactor](../guides/reactor.md)). Trae `reactor-core` (3.6 o posterior) | `implementation` / scope por defecto |
| `resilience4cata-spring` | Opcional, desde 0.4.0. Autoconfiguración para Spring Boot 4.1+: el registry desde `application.yml`, beans anotados protegidos, indicador de salud, endpoint de actuator, métricas ([guía de Spring Boot](../guides/spring.md)). Trae `core` y `config` | `implementation` / scope por defecto |
| `resilience4cata-spring-boot3` | Opcional, desde 1.3.0. La misma autoconfiguración para Spring Boot 3.5+ ([Spring Boot 3](../guides/spring.md#spring-boot-3)). Trae `core` y `config` | `implementation` / scope por defecto |
| `resilience4cata-micronaut` | Opcional, desde 0.5.0. Integración con Micronaut 5.2+ (necesita Java 25, el único módulo por encima de Java 21): el registry desde `application.yml`, beans de interfaces `@ResilientBean` y clases anotadas protegidos, indicador de salud, endpoint de gestión, métricas ([guía de Micronaut](../guides/micronaut.md)). Trae `core` y `config` | `implementation` / scope por defecto |
| `resilience4cata-micronaut4` | Opcional, desde 1.3.0. La misma integración para Micronaut 4.10+ sobre Java 21 ([Micronaut 4](../guides/micronaut.md#micronaut-4)). Trae `core` y `config` | `implementation` / scope por defecto |
| `resilience4cata-quarkus` | Opcional, desde 0.5.0. Extensión para Quarkus 3.40+, Quarkus 4 incluido: el registry desde `application.properties`, beans anotados y clientes REST protegidos, comprobación de preparación, métricas, comprobaciones al construir ([guía de Quarkus](../guides/quarkus.md)). Trae `core` y `config`; Quarkus añade `resilience4cata-quarkus-deployment` al construir | `implementation` / scope por defecto |
| `resilience4cata-testkit` | Opcional. `ManualClock` y `ResilienceTesting` para tests deterministas ([guía de tests](../guides/testing.md)). No depende de JUnit | `testImplementation` / `test` |
| `resilience4cata-junit` | Opcional, desde 0.3.0. Extensión de JUnit Jupiter (`@ResilienceTest`): un `ManualClock` nuevo y un registry sobre él para cada test, como parámetros ([guía de tests](../guides/testing.md#junit)). Trae testkit; necesita JUnit 5.10 o posterior, JUnit 6 incluido | `testImplementation` / `test` |

`core` debe ser al menos tan nuevo como `processor` (misma versión mayor); el BOM los mantiene en una misma versión.

## La forma corta

`resilience4cata-all` depende de `core`, `annotations` y `config`, así que con una dependencia tienes las políticas, las anotaciones y la [configuración externa](../guides/configuration.md). El procesador sigue necesitando su propia línea: las herramientas de build solo ejecutan los procesadores de anotaciones del processor path, así que ninguna dependencia puede traerlo.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'dev.resilience4cata:resilience4cata-all:1.3.0'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor:1.3.0'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("dev.resilience4cata:resilience4cata-all:1.3.0")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor:1.3.0")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-all</artifactId>
  <version>1.3.0</version>
</dependency>

<!-- in the maven-compiler-plugin <configuration> -->
<annotationProcessorPaths>
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.3.0</version>
  </path>
</annotationProcessorPaths>
```

<!-- tabs:end -->

Con Maven, `annotationProcessorPaths` sustituye el descubrimiento de todos los demás procesadores: si usas Lombok, MapStruct u otro, lístalo ahí también ([Con otros procesadores de anotaciones](#con-otros-procesadores-de-anotaciones)).

Escribe la misma versión en las dos líneas: `core` debe ser al menos tan nuevo como `processor`, y lo más simple es que coincidan. Las anotaciones quedan también en el class path de ejecución; son un jar pequeño que nada lee en ejecución. Para dejarlas solo en compilación, o para no incluir `config`, agrega los módulos uno por uno como se explica abajo.

## Módulo por módulo

Importa primero el BOM y después agrega los artefactos sin versión.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')   // processor path is resolved separately

    implementation 'dev.resilience4cata:resilience4cata-core'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-config'          // optional
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'     // optional
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-core")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-config")          // optional
    testImplementation("dev.resilience4cata:resilience4cata-testkit")     // optional
}
```

#### **Maven**

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>dev.resilience4cata</groupId>
      <artifactId>resilience4cata-bom</artifactId>
      <version>1.3.0</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <dependency>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-core</artifactId>
  </dependency>
  <dependency>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-annotations</artifactId>
    <scope>provided</scope>
  </dependency>
  <!-- optional -->
  <dependency>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-config</artifactId>
  </dependency>
  <dependency>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-testkit</artifactId>
    <scope>test</scope>
  </dependency>
</dependencies>

<build>
  <plugins>
    <plugin>
      <groupId>org.apache.maven.plugins</groupId>
      <artifactId>maven-compiler-plugin</artifactId>
      <version>3.13.0</version>
      <configuration>
        <release>21</release>
        <annotationProcessorPaths>
          <path>
            <groupId>dev.resilience4cata</groupId>
            <artifactId>resilience4cata-processor</artifactId>
            <version>1.3.0</version>
          </path>
        </annotationProcessorPaths>
      </configuration>
    </plugin>
  </plugins>
</build>
```

<!-- tabs:end -->

Por qué está cada parte:

- **Gradle: el BOM también en `annotationProcessor`.** Gradle resuelve el processor path aparte del class path de compilación, así que una platform agregada a `implementation` no le da su versión al procesador.
- **Maven: la `<version>` explícita en `<path>`.** Las versiones de `maven-compiler-plugin` anteriores a 3.12.0 no miran `<dependencyManagement>` para los processor paths y fallan con "version can neither be null, empty nor blank". Desde 3.12.0 la versión puede venir del BOM importado; escribirla funciona con cualquier versión del plugin. Mantenla igual a la del BOM.
- **El procesador va en el processor path, no en el class path.** Desde JDK 23, `javac` ya no ejecuta los procesadores que encuentra en el class path salvo que se lo pidas, y el procesador no tiene nada que hacer en tu artefacto de ejecución.

El procesador está registrado en Gradle como procesador incremental *isolating*, así que editar un archivo recompila solo lo que depende de él.

### Tipos anotados en las fuentes de test

Si anotas interfaces o clases en `src/test` (dobles de test, clientes solo para tests), el source set de test también necesita las anotaciones y el procesador.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    testCompileOnly 'dev.resilience4cata:resilience4cata-annotations'
    testAnnotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    testAnnotationProcessor 'dev.resilience4cata:resilience4cata-processor'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    testCompileOnly("dev.resilience4cata:resilience4cata-annotations")
    testAnnotationProcessor(platform("dev.resilience4cata:resilience4cata-bom:1.3.0"))
    testAnnotationProcessor("dev.resilience4cata:resilience4cata-processor")
}
```

#### **Maven**

No hay nada que agregar: la configuración de `maven-compiler-plugin` también se aplica a `testCompile`, y las dependencias `provided` están en el class path de test.

<!-- tabs:end -->

## Spring Boot

En una aplicación Spring Boot 4.1+, depende de `resilience4cata-spring` en lugar de `core` (trae `core` y `config`); las anotaciones y el procesador quedan como arriba. La [guía de Spring Boot](../guides/spring.md) cubre el resto.

En una aplicación Spring Boot 3.5, depende en cambio de `resilience4cata-spring-boot3` ([Spring Boot 3](../guides/spring.md#spring-boot-3)).

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-spring'           // brings core and config
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-spring")           // brings core and config
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")
}
```

#### **Maven**

```xml
<!-- with resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-spring</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>
<!-- and resilience4cata-processor in annotationProcessorPaths, as above -->
```

<!-- tabs:end -->

## Micronaut

En una aplicación Micronaut 5.2+ (Java 25), depende de `resilience4cata-micronaut` en lugar de `core` (trae `core`
y `config`); las anotaciones y el procesador quedan como arriba, junto al procesador del propio Micronaut, en
cualquier orden. La opción del compilador `-Ar4c.inject=micronaut` permite que Micronaut cree las subclases
generadas de las clases anotadas. La [guía de Micronaut](../guides/micronaut.md) cubre el resto.

En una aplicación Micronaut 4.10 sobre Java 21, depende en cambio de `resilience4cata-micronaut4` ([Micronaut 4](../guides/micronaut.md#micronaut-4)).

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-micronaut'       // brings core and config
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'
}

tasks.withType(JavaCompile).configureEach {
    options.compilerArgs.add('-Ar4c.inject=micronaut')
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-micronaut")       // brings core and config
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Ar4c.inject=micronaut")
}
```

#### **Maven**

```xml
<!-- with resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micronaut</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>
<!-- and resilience4cata-processor in annotationProcessorPaths, after micronaut-inject-java,
     with <compilerArgs><arg>-Ar4c.inject=micronaut</arg></compilerArgs> -->
```

<!-- tabs:end -->

## Quarkus

En una aplicación Quarkus 3.40+, depende de `resilience4cata-quarkus` en lugar de `core` (trae `core` y `config`); las anotaciones y el procesador quedan como arriba. La [guía de Quarkus](../guides/quarkus.md#install) tiene los fragmentos de construcción y cubre el resto.

## Verifica que funciona

Anota un método de una interfaz (el [inicio rápido](quickstart.md) tiene una) y compila. Junto a la interfaz, el procesador escribe `<Interfaz>$Resilient.java`:

| Build | Fuentes principales | Fuentes de test |
|---|---|---|
| Gradle | `build/generated/sources/annotationProcessor/java/main/<paquete>/` | `build/generated/sources/annotationProcessor/java/test/<paquete>/` |
| Maven | `target/generated-sources/annotations/<paquete>/` | `target/generated-test-sources/test-annotations/<paquete>/` |

Una interfaz anidada recibe su nombre binario: `Repository.Cache` se convierte en `Repository$Cache$Resilient`.

Si el procesador no se ejecutó, el primer `Resilient.of(...)` falla de inmediato, antes de cualquier llamada, con:

```text
[R4C-RT-003] No generated class com.acme.shop.clients.PriceClient$Resilient found. Make sure that com.acme.shop.clients.PriceClient has at least one resilience annotation, and that the annotation processor runs when it is compiled. With Gradle:
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor:<version>'
With Maven, in the maven-compiler-plugin's <annotationProcessorPaths>:
    <path><groupId>dev.resilience4cata</groupId><artifactId>resilience4cata-processor</artifactId><version>...</version></path>
```

En Spring Boot, Micronaut y Quarkus el mismo error se informa al arrancar, antes de cualquier llamada: [R4C-SPR-006](../errors.md#r4c-spr-006) en Spring Boot, [R4C-MN-007](../errors.md#r4c-mn-007) para una clase anotada en Micronaut y [R4C-QK-008](../errors.md#r4c-qk-008) en Quarkus, donde hace fallar el build.

## IDE

El procesador es procesamiento de anotaciones estándar de `javac`, así que un IDE genera las clases siempre que el procesamiento de anotaciones esté activo en el proyecto.

**IntelliJ IDEA.** Los proyectos Gradle compilan con Gradle por defecto (*Settings → Build, Execution, Deployment → Build Tools → Gradle → Build and run using: Gradle*), así que las clases generadas vienen de Gradle y no hace falta nada más. Si cambias esa opción a *IntelliJ IDEA*, o en proyectos Maven, marca *Settings → Build, Execution, Deployment → Compiler → Annotation Processors → Enable annotation processing*, recarga el proyecto Maven o Gradle para que se importe el processor path, y recompila.

**Eclipse.** En proyectos Maven, m2e configura el procesamiento de anotaciones a través de m2e-apt: activa *Preferences → Maven → Annotation Processing → Automatically configure JDT APT*, o define la propiedad `<m2e.apt.activation>jdt_apt</m2e.apt.activation>` en el POM. En proyectos Gradle (Buildship), revisa *Project → Properties → Java Compiler → Annotation Processing* y su *Factory Path*, que debe incluir `resilience4cata-processor` (y sus dependencias `resilience4cata-annotations` y `resilience4cata-core`).

El procesador genera con el compilador de Eclipse (ECJ) el mismo código que con `javac`: lo usan Eclipse, VS Code e IntelliJ IDEA configurado para compilar con Eclipse. Los tests del proyecto compilan miles de fuentes anotadas aleatorias con ambos y comparan lo que escribe el procesador.

**VS Code.** El *Extension Pack for Java* usa por debajo el compilador de Eclipse, así que valen las notas de Eclipse: los proyectos Maven toman `annotationProcessorPaths`, y en proyectos Gradle la opción `java.import.gradle.annotationProcessing.enabled` debe quedar activada (es su valor por defecto).

Si en un IDE `Resilient.of` falla con `R4C-RT-003` mientras el build de línea de comandos funciona, el IDE no ejecutó el procesador: recompila el proyecto después de activarlo.

## JPMS

En un módulo con nombre, lee `core` (y `config` o `testkit` si los usas), lee las anotaciones solo en compilación, y exporta a `core` cada paquete que tenga tipos anotados, porque `core` instancia las clases generadas por reflexión:

<!-- not-compiled: a module descriptor; the examples project is not modular -->
```java
module com.acme.shop {
    requires dev.resilience4cata.core;
    requires static dev.resilience4cata.annotations;
    requires dev.resilience4cata.config;              // optional

    exports com.acme.shop.clients to dev.resilience4cata.core;
}
```

Con `resilience4cata-all`, `requires dev.resilience4cata.all;` reemplaza los tres `requires`: lee `core`, las anotaciones y `config` de forma transitiva.

Sin el export calificado, `Resilient.of` falla con [`R4C-RT-005`](../errors.md#r4c-rt-005), cuyo mensaje indica la línea que hay que agregar. `core` requiere JSpecify de forma transitiva, así que no necesitas declararlo.

## Con otros procesadores de anotaciones

resilience4cata funciona junto a Lombok, MapStruct y otros procesadores. **Todos los procesadores van en el mismo processor path.** Con Maven, una vez definido `annotationProcessorPaths`, `javac` ejecuta solo los procesadores que figuran ahí, así que Lombok y MapStruct también deben figurar.

El orden de los procesadores no importa. Una [clase anotada](../guides/annotated-classes.md) que usa Lombok se procesa después de que Lombok la cambió, se ejecute primero quien se ejecute, así que la subclase generada replica los constructores que escribe Lombok (`@RequiredArgsConstructor`), y las políticas de nivel de tipo cubren también los getters y setters que escribe, como cualquier otro método (ver [Con Lombok](../guides/annotated-classes.md#con-lombok)). Antes de 1.0.0, Lombok tenía que ir primero.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    compileOnly 'org.projectlombok:lombok:1.18.38'
    annotationProcessor 'org.projectlombok:lombok:1.18.38'

    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    implementation 'dev.resilience4cata:resilience4cata-core'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    compileOnly("org.projectlombok:lombok:1.18.38")
    annotationProcessor("org.projectlombok:lombok:1.18.38")

    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)
    implementation("dev.resilience4cata:resilience4cata-core")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")
}
```

#### **Maven**

```xml
<annotationProcessorPaths>
  <path>
    <groupId>org.projectlombok</groupId>
    <artifactId>lombok</artifactId>
    <version>1.18.38</version>
  </path>
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.3.0</version>
  </path>
</annotationProcessorPaths>
```

<!-- tabs:end -->

Con MapStruct, agrega `mapstruct-processor` al mismo path; si además usas Lombok, sigue las instrucciones propias de MapStruct para eso (el artefacto `lombok-mapstruct-binding`).

### `-Xlint:all -Werror`

Los builds que convierten cada advertencia en error funcionan. `javac` advierte ("No processor claimed any of these annotations") cuando ningún procesador reclama una anotación presente en las fuentes. Cuando el procesador de resilience4cata es el único en el path, reclama todas las anotaciones que ve; junto a otros procesadores, reclama solo las suyas (`dev.resilience4cata.annotation.*`), así que los demás siguen viendo todo lo demás. Si la advertencia aparece de todos modos, lista anotaciones que otro procesador dejó sin reclamar: agrega `-Xlint:-processing` a los argumentos del compilador.

> [!TIP]
> Declara cada interfaz anotada en su propio archivo. Una interfaz anotada escrita como segundo tipo de nivel superior, no público, en el archivo de otro tipo hace que la clase generada dispare la advertencia de lint `auxiliaryclass` de `javac`, que `-Werror` convierte en error.

## Imagen nativa

GraalVM Native Image no necesita configuración tuya; la traen los jars:

- **El procesador escribe metadatos de alcanzabilidad para cada clase generada**, en la salida de clases junto a ella: `META-INF/native-image/dev.resilience4cata.generated/<clase generada>/reachability-metadata.json`. Registra los constructores públicos de la clase para reflexión, que es lo que usan `Resilient.of` y `Resilient.create` para encontrarlos (una vez por instancia, nunca por llamada). Native Image lee todos los archivos con ese nombre bajo `META-INF/native-image` en el class path. Para `com.acme.PaymentClient`:

  ```json
  {
    "reflection": [
      {
        "condition": {"typeReached": "com.acme.PaymentClient"},
        "type": "com.acme.PaymentClient$Resilient",
        "allPublicConstructors": true
      }
    ]
  }
  ```

  Para una interfaz, la entrada aplica una vez que la interfaz es alcanzada (se inicializó una implementación suya, que `Resilient.of` necesita de todos modos). Para una clase anotada, la condición es `dev.resilience4cata.Resilient`, porque `Resilient.create(C.class, ...)` puede ejecutarse antes de que `C` se inicialice; también se registran los tipos array de los constructores varargs.
- **`core` inicializa sus hilos de fondo en tiempo de ejecución.** El watchdog de timeouts, el temporizador de timeouts async y el temporizador de esperas async los arrancan clases holder perezosas; `core` trae `META-INF/native-image/dev.resilience4cata/resilience4cata-core/native-image.properties` con `--initialize-at-run-time` para esos holders, así que un framework que inicializa clases en tiempo de build (Quarkus lo hace por defecto) nunca deja un hilo arrancado en la imagen. Crea el `ResilienceRegistry` y los servicios envueltos en tiempo de ejecución, no en un inicializador estático que corra durante el build de la imagen.
- Llamar directamente al constructor generado (`new StockService$Resilient(registry, warehouse)`) no usa reflexión.
- **Las clases de excepción nombradas en la [configuración](../guides/configuration.md) las registras tú.** `resilience4cata-config` encuentra una clase escrita en una clave (`configs.inventory.retry.retryOn=com.acme.OutOfStockException`) con `Class.forName`, que en una imagen nativa solo encuentra clases registradas para reflexión, y la librería no puede registrar tus clases. Agrega cada una al `META-INF/native-image/<group>/<artifact>/reachability-metadata.json` de tu aplicación; si no, la configuración falla con [R4C-CFG-003](../errors.md#r4c-cfg-003), cuyo mensaje muestra la entrada que hay que agregar. Las clases nombradas en anotaciones no necesitan nada (el código generado las nombra como literales `.class`). `resilience4cata.properties` llega a la imagen por sí solo: Native Image incluye un recurso que se busca con un nombre constante, como hace `ResilienceConfig.load()`.

  ```json
  {
    "reflection": [
      {"type": "com.acme.OutOfStockException"}
    ]
  }
  ```

Los metadatos usan el formato de un solo archivo de GraalVM for JDK 23 y posteriores (ver [Reachability Metadata](https://www.graalvm.org/latest/reference-manual/native-image/metadata/)). Con un GraalVM anterior, registra cada clase `…$Resilient` con sus constructores públicos en tu propio `reflect-config.json`. La CI del proyecto construye imágenes nativas de cuatro aplicaciones y ejecuta sus tests dentro de ellas: una aplicación Java pura, sin framework (`native/java` en el repositorio: `Resilient.of` y `Resilient.create`, configuración desde `resilience4cata.properties`, todas las políticas, métodos `CompletableFuture`, `Mono` y `Flux` y un `Pipeline`), y aplicaciones de las integraciones de [Spring Boot](../guides/spring-testing.md#aot), [Micronaut](../guides/micronaut-testing.md#native) y [Quarkus](../guides/quarkus-testing.md#native).

## Solución de problemas

- [`R4C-RT-003`](../errors.md#r4c-rt-003): no hay clase generada. El procesador no se ejecutó sobre el tipo, o el tipo no tiene ninguna anotación de resiliencia. El mismo error es [R4C-SPR-006](../errors.md#r4c-spr-006) en Spring Boot, [R4C-MN-007](../errors.md#r4c-mn-007) en Micronaut (clases anotadas) y [R4C-QK-008](../errors.md#r4c-qk-008) en Quarkus (en tiempo de build).
- [`R4C-RT-004`](../errors.md#r4c-rt-004): `core` y `processor` tienen versiones distintas. Usa el BOM.
- [`R4C-RT-005`](../errors.md#r4c-rt-005): un módulo con nombre no exporta el paquete a `dev.resilience4cata.core`.
- Los errores de compilación empiezan con un código como `[R4C-ATR-001]`; cada uno tiene una sección con un ejemplo incorrecto y la corrección en la [referencia de errores](../errors.md).
- Más síntomas y soluciones: [solución de problemas](../guides/troubleshooting.md).
