# Spring Boot

Usa resilience4cata en una aplicación Spring Boot 4: el código generado protege los beans anotados, el
registro se configura desde `application.yml` y Actuator obtiene un indicador de salud, un endpoint y métricas.

El módulo `resilience4cata-spring` (disponible desde 0.4.0) es una autoconfiguración de Spring Boot. No añade
nada al camino de la llamada: no hay proxies, aspectos ni interceptores. Un bean protegido *es* la clase que
generó el procesador de anotaciones, así que una llamada cuesta lo mismo que sin Spring.

**Requisitos:** Spring Boot 4.1 o posterior (probado en 4.1.0, la más antigua soportada, y en la última versión
4.1) y Java 21.
Para Spring Boot 3.5, mira [Spring Boot 3](#spring-boot-3).

## En esta guía :id=pages

- [Beans anotados](spring-beans.md): clases anotadas, interfaces, clientes y beans reactivos.
- [Cada política](spring-policies.md): cada política sobre un bean realista, ajustada desde la configuración.
- [Configuración](spring-configuration.md): de dónde salen los ajustes, customizers, listeners e interruptores.
- [Métricas y salud](spring-observability.md): métricas, salud y el endpoint de gestión.
- [Tests e imágenes nativas](spring-testing.md): cómo probar los beans protegidos, e imágenes nativas.

## Instalación :id=install

Añade el módulo y, como para cualquier uso de las anotaciones, el procesador de anotaciones
([instalación](../start/installation.md)). El módulo trae `resilience4cata-core` y `resilience4cata-config`.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.4.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.4.0')

    implementation 'dev.resilience4cata:resilience4cata-spring'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.4.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-spring")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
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

<!-- in the maven-compiler-plugin configuration -->
<annotationProcessorPaths>
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.4.0</version>
  </path>
  <!-- annotationProcessorPaths replaces discovery: list the other processors you use too,
       for example Spring Boot's configuration processor if you have @ConfigurationProperties.
       Its version comes from Spring Boot's dependency management (maven-compiler-plugin 3.12+;
       older versions of the plugin need a <version>). -->
  <path>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-configuration-processor</artifactId>
  </path>
</annotationProcessorPaths>
```

<!-- tabs:end -->

Lo que necesitan las métricas, la salud y el endpoint está en [Qué añadir](spring-observability.md#dependencies).

> Sin el procesador de anotaciones no se genera nada, así que el arranque falla con
> [`R4C-SPR-006`](../errors.md#r4c-spr-006): un bean cuya clase o interfaz tiene anotaciones de resilience4cata pero
> no tiene clase generada se ejecutaría sin protección. La comprobación lee los archivos de clase de los tipos de los
> beans (las anotaciones tienen retención `CLASS`). Para una imagen nativa se ejecuta durante el procesamiento AOT de
> Spring, en el build, que falla de la misma forma (desde 1.2.0); la imagen en sí no puede leer archivos de clase.
> `resilience4cata.spring.allow-missing-processor=true` la desactiva.

### Spring Boot 3 :id=spring-boot-3

En una aplicación Spring Boot 3.5, depende de `resilience4cata-spring-boot3` (desde 1.3.0) en lugar de
`resilience4cata-spring`; la BOM gestiona ambos. Es la misma autoconfiguración, compilada desde las mismas fuentes
para Spring Boot 3.5 y Java 21, así que todo lo de esta guía vale igual: los mismos paquetes, propiedades, beans,
códigos de error y endpoint. El indicador de salud es el de Spring Boot 3 (`spring-boot-actuator`), y Spring Boot 3 no
tiene grupos de servicios HTTP: crea tú los clientes `@HttpExchange` ([Clientes de servicio HTTP](spring-beans.md#http-service-clients)).
Pon solo uno de los dos módulos en el classpath.

```groovy
implementation 'dev.resilience4cata:resilience4cata-spring-boot3'   // in place of resilience4cata-spring
```

Se prueba en Spring Boot 3.5.0, la más antigua soportada, y en la última versión 3.5, con los mismos tests del
módulo de Spring Boot 4, y la CI del proyecto ejecuta los escenarios compartidos de imagen nativa en una aplicación
Spring Boot 3.

## Coste por llamada :id=cost

Un bean protegido es la subclase o el wrapper generado, así que una llamada a través de Spring cuesta lo mismo que la
política sin él: no se ejecuta ningún aspecto ni proxy en la llamada.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), Spring Boot 4.1.2, resilience4cata 0.13.0 frente a los aspectos de
> resilience4j-spring-boot4 2.4.0 con configuración equivalente, nanosegundos por llamada con 1 / 4 threads.
> resilience4cata asigna 0 B en todas las filas. De
> [Beans de framework y una comparación completa (2026-11-01)](../benchmarks.md#frameworks).

| Llamada | resilience4cata | Aspectos de Resilience4j |
|---|---:|---:|
| Retry, el primer intento tiene éxito | 1.1 / 1.1 | 1346.0 / 1530.9 |
| Circuit breaker | 1.5 / 1.4 | 1737.0 / 2142.5 |
| Bulkhead | 20.4 / 280.4 | 1687.7 / 4411.2 |
| Retry, breaker, rate limiter y bulkhead | 62.1 / 289.6 | 6104.4 / 8317.4 |

Los aspectos de Resilience4j además asignan de 1,6 a 6,3 KB por llamada: su pointcut es dinámico, y evaluarlo carga
una clase por nombre en cada llamada.

Lo que cuesta una petición HTTP completa, cuando la llamada protegida va a un downstream que responde en 2 ms:

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3, solo ARM), JDK 21, Spring Boot 4.2.0, Resilience4j 2.4.0, un retry, un circuit
> breaker, un timeout y un bulkhead en la llamada, 2 000 peticiones por segundo, dos corridas (A / B). De
> [Prueba de carga HTTP](../benchmarks.md#http-load-test).

| Servicio | CPU por petición, corrida A / B |
|---|---:|
| Sin resiliencia | 0.274 / 0.315 ms |
| resilience4cata | 0.263 / 0.275 ms |
| Anotaciones de Resilience4j | 0.438 / 0.374 ms |

resilience4cata usó entre un 26 y un 40 % menos de CPU por petición que Resilience4j, y quedó dentro del ruido entre
corridas del servicio sin resiliencia. La causa más probable, que la prueba no aisló, es `@TimeLimiter`: solo se aplica
a un método que devuelve un future, así que una llamada bloqueante tiene que correr en uno propio. `@Timeout` deja la
llamada en su thread. No se midió un servicio sin timeout.

## Límites :id=limits

- Las interfaces anotadas cambian el tipo del bean al envoltorio: inyecta la interfaz. Las llamadas sobre `this`
  dentro de la implementación no están protegidas. Una interfaz anotada por bean.
- Los métodos `@Bean` deben devolver ellos mismos la clase generada; una clase `@Configuration` completa con
  métodos `@Bean` no puede anotarse ([`R4C-SPR-002`](../errors.md#r4c-spr-002)).
- Con clases anotadas, los proxies basados en clases como `@Transactional` quedan fuera de las políticas; un
  método transaccional reintentado o con hedge detiene el arranque ([`R4C-SPR-004`](../errors.md#r4c-spr-004))
  salvo que se permita. La comprobación lee los ficheros de clase, así que una imagen nativa la omite: se ejecuta en
  el build y las pruebas en la JVM.
- Los métodos que el constructor llama sobre `this` se ejecutan antes de que se preparen las políticas
  ([clases anotadas](annotated-classes.md)).
- Sin observaciones por llamada, sin recarga en caliente de la configuración. El [historial de eventos](spring-observability.md#events)
  está apagado por defecto.
- Los reinicios de Spring Boot DevTools funcionan: cada reinicio usa las clases generadas del nuevo class loader de
  reinicio, y el trabajo que la librería ejecuta después (el siguiente intento de un retry, un timeout async) corre
  con ese loader. Un reinicio construye un registro nuevo, así que las políticas empiezan de cero (breakers cerrados,
  ventanas vacías). Un cambio en las anotaciones se aplica cuando el build que vigila DevTools vuelve a ejecutar el
  procesador de anotaciones (el build de Gradle o Maven lo hace).
