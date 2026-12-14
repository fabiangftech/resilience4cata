# Quarkus

Usa resilience4cata en una aplicación Quarkus: el código generado protege los beans anotados, el registro se
configura desde `application.properties`, y SmallRye Health y Micrometer lo ven.

La extensión `resilience4cata-quarkus` (disponible desde 0.5.0) es una extensión de Quarkus normal, con un módulo de
ejecución y uno de despliegue. No añade nada a la ruta de la llamada: no hay interceptores de CDI. Sus pasos de
construcción hacen que las clases generadas por el procesador de anotaciones sean los beans que recibe tu
aplicación, así que una llamada cuesta lo mismo que sin Quarkus, más el proxy de cliente de ArC cuando el bean es de
ámbito normal.

**Requisitos:** Quarkus 3.40 o posterior, Quarkus 4 incluido (la extensión se compila con 3.40.1, la línea LTS actual,
y sus tests se ejecutan con 3.40.1 y con Quarkus 4.0) y Java 21.

## En esta guía :id=pages

- [Beans anotados](quarkus-beans.md): clases anotadas, interfaces, clientes y beans reactivos.
- [Cada política](quarkus-policies.md): cada política sobre un bean realista, ajustada desde la configuración.
- [Configuración](quarkus-configuration.md): de dónde salen los ajustes, customizers, listeners e interruptores.
- [Métricas y salud](quarkus-observability.md): métricas, salud y la Dev UI.
- [Tests e imágenes nativas](quarkus-testing.md): cómo probar los beans protegidos, e imágenes nativas.

## Instalación :id=install

Añade la extensión y, como para cualquier uso de las anotaciones, el procesador de anotaciones
([instalación](../start/installation.md)). La extensión trae `resilience4cata-core` y `resilience4cata-config`;
Quarkus encuentra su módulo de despliegue por sí solo.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation enforcedPlatform("io.quarkus.platform:quarkus-bom:${quarkusPlatformVersion}")
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.4.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.4.0')

    implementation 'dev.resilience4cata:resilience4cata-quarkus'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // opcional: métricas, con quarkus-micrometer
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // opcional: ManualClock
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation(enforcedPlatform("io.quarkus.platform:quarkus-bom:${quarkusPlatformVersion}"))
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.4.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-quarkus")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // opcional: métricas, con quarkus-micrometer
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // opcional: ManualClock
}
```

#### **Maven**

```xml
<!-- con resilience4cata-bom importado en <dependencyManagement>, junto al BOM de Quarkus -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-quarkus</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>

<!-- en la configuración de maven-compiler-plugin -->
<annotationProcessorPaths>
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.4.0</version>
  </path>
  <!-- annotationProcessorPaths sustituye al descubrimiento: lista también los demás procesadores que uses -->
</annotationProcessorPaths>
```

<!-- tabs:end -->

Lo que necesitan las métricas, la salud y el endpoint está en [Qué añadir](quarkus-observability.md#dependencies).

> Sin el procesador de anotaciones no se genera nada, así que el build falla con
> [`R4C-QK-008`](../errors.md#r4c-qk-008) por cada bean cuya clase o interfaz tiene anotaciones de resilience4cata pero
> no tiene clase generada, en vez de ejecutarlo sin protección. `quarkus.resilience4cata.allow-missing-processor=true`
> la desactiva. Con el registro de depuración de la extensión (`quarkus.log.category."dev.resilience4cata".level=DEBUG`)
> la construcción lista cada bean que conecta.

Las clases generadas se buscan en el índice de la aplicación, como los beans: un jar de biblioteca con clases
anotadas necesita un índice de Jandex (o `quarkus.index-dependency`), igual que para sus beans.

## SmallRye Fault Tolerance frente a resilience4cata :id=smallrye

Quarkus trae su propia tolerancia a fallos, [SmallRye Fault Tolerance](https://quarkus.io/guides/smallrye-fault-tolerance)
(`quarkus-smallrye-fault-tolerance`, MicroProfile Fault Tolerance). Las dos funcionan en la misma aplicación, pero
no en el mismo método.

**Elige SmallRye Fault Tolerance** cuando quieras la opción integrada y estándar: portabilidad de MicroProfile,
`@Asynchronous` y tipos de retorno de Mutiny, configuración que se puede cambiar en ejecución, y nada que añadir a
la construcción.

**Elige resilience4cata** cuando quieras que el mismo código funcione fuera de CDI (Java simple, pruebas sin
contenedor, Spring Boot), anotaciones y configuración comprobadas al compilar y al arrancar con errores con código,
configuraciones con nombre, bundles, ajustes por instancia, clasificadores y hedging, llamadas sobre `this`
protegidas en clases anotadas, o su [sobrecoste](../performance.md).

**Mecanismo.** SmallRye Fault Tolerance es un interceptor de CDI; resilience4cata es código generado que la
extensión convierte en el bean. Ninguno protege un `new CardPayments()` que no haya creado CDI.

**Imports.** Las dos bibliotecas llaman a sus anotaciones `@Retry`, `@CircuitBreaker`, `@Timeout`, `@Bulkhead` y
`@Fallback`, y los IDE importan la primera coincidencia. Un método (o clase) que lleva anotaciones de las dos detiene
la construcción con [`R4C-QK-001`](../errors.md#r4c-qk-001) cuando SmallRye Fault Tolerance está instalado (una
advertencia si no). Prefiere una biblioteca por módulo, o un [bundle](bundles.md) como `@ExternalCall` para que los
nombres simples no aparezcan.

**Equivalencias.** Los valores por defecto también difieren: consulta la
[referencia de configuración](../reference/configuration.md).

| SmallRye / MicroProfile Fault Tolerance | resilience4cata |
|---|---|
| `@Retry(maxRetries = 3)` (reintentos tras la primera llamada) | `@Retry(maxAttempts = 4)` (intentos, el primero incluido) |
| `@Retry(delay = 200, delayUnit = ChronoUnit.MILLIS)` | `@Retry(delay = "200ms", backoff = Backoff.FIXED)` (el backoff por defecto es exponencial) |
| `@Retry(jitter = 200)` (± una duración) | `@Retry(jitter = Jitter.FULL)` (`NONE`, `FULL` o `EQUAL`, una parte de cada retraso) |
| `@Retry(maxDuration = 180000)` | `@Retry(maxDuration = "3m")` |
| `@Retry(retryOn = …, abortOn = …)` | `@Retry(retryOn = …, abortOn = …)` |
| `@ExponentialBackoff` | `@Retry(backoff = Backoff.EXPONENTIAL, multiplier = 2, maxDelay = "10s")` |
| `@CircuitBreaker(requestVolumeThreshold = 20, failureRatio = 0.5)` | `@CircuitBreaker(windowSize = 20, minimumCalls = 20, failureRateThreshold = 50)` (un porcentaje) |
| `@CircuitBreaker(delay = 5000)` | `@CircuitBreaker(waitInOpen = "5s")` |
| `@CircuitBreaker(successThreshold = 1)` | `@CircuitBreaker(halfOpenCalls = 1)` |
| `@CircuitBreaker(failOn = …, skipOn = …)` | `@CircuitBreaker(recordOn = …, ignoreOn = …)` |
| `@Timeout(value = 2, unit = ChronoUnit.SECONDS)` | `@Timeout("2s")` |
| `@Bulkhead(10)` | `@Bulkhead(maxConcurrent = 10)` |
| `@Bulkhead(value = 10, waitingTaskQueue = 10)` con `@Asynchronous` | `@Bulkhead(maxConcurrent = 10, maxWait = "…")` (espera un tiempo, síncrono o asíncrono) |
| `@RateLimit(value = 100, window = 1, windowUnit = ChronoUnit.SECONDS)` | `@RateLimiter(permits = 100, period = "1s")` |
| `@Fallback(fallbackMethod = "cached")` | `@Fallback(method = "cached")` |
| `@Fallback(MyHandler.class)` | `@Fallback(MyHandler.class)` (un `FallbackHandler`) |
| `@Asynchronous` con `CompletionStage` | basta con un tipo de retorno `CompletionStage`/`CompletableFuture` |
| `quarkus.fault-tolerance."<id>".retry.max-retries=5` | `resilience4cata.instances.<id>.retry.maxAttempts=6` |
| `quarkus.fault-tolerance.global.retry.max-retries=5` | `resilience4cata.defaults.retry.maxAttempts=6` |

Cambiar un valor en ejecución, que SmallRye permite, no tiene equivalente: resilience4cata resuelve la
configuración una sola vez, por diseño.

## Coste por llamada :id=cost

El bean es la subclase generada, o el wrapper generado de una interfaz anotada: no se ejecuta ningún interceptor de
CDI en la llamada.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), Quarkus 3.40.1, resilience4cata 0.13.0 frente al rival más rápido con configuración
> equivalente, nanosegundos por llamada con 1 / 4 threads. El rival más rápido son los decoradores de
> Resilience4j 2.4.0 llamados a mano desde un bean, sin interceptor, en todas las filas salvo el timeout síncrono,
> donde es SmallRye Fault Tolerance (Resilience4j no tiene). resilience4cata asigna 0 B en todas las filas. De
> [Beans de framework y una comparación completa (2026-11-01)](../benchmarks.md#frameworks).

| Llamada | resilience4cata | Rival más rápido |
|---|---:|---:|
| Retry, el primer intento tiene éxito | 1.1 / 1.1 | 22.9 / 51.5 |
| Circuit breaker | 1.5 / 1.5 | 101.6 / 897.6 |
| Bulkhead | 20.4 / 270.2 | 20.3 / 460.8 |
| Timeout, llamada síncrona | 24.2 / 23.2 | 1510.2 / 2246.9 |
| Retry, breaker, rate limiter y bulkhead | 62.0 / 329.3 | 217.2 / 1067.9 |

Los interceptores de SmallRye Fault Tolerance cuestan de 0,3 a 1,9 µs y de 0,6 a 2,2 KB por llamada. Con un thread los
bulkheads empatan: los dos toman un slot con dos operaciones atómicas.

## Límites :id=limits

- Modo dev: todavía no se ha comprobado si una recarga en caliente vuelve a ejecutar el procesador de anotaciones. Si
  un cambio en las anotaciones parece ignorarse, reinicia el modo dev.
- Las clases anotadas de ámbito normal necesitan un constructor sin parámetros (o inyección por campo); las clases
  anotadas no pueden declarar productores.
- Envoltorios de interfaces: las llamadas sobre `this` dentro de la implementación no están protegidas; una interfaz
  anotada por bean; los métodos productores no se envuelven.
- Con clases anotadas, los interceptores de CDI como `@Transactional` se ejecutan fuera de las políticas; un método
  transaccional reintentado o con hedge detiene la construcción ([`R4C-QK-002`](../errors.md#r4c-qk-002)) salvo
  que se permita.
- Sin endpoint HTTP (solo la [tarjeta de la Dev UI](quarkus-observability.md#dev-ui) en modo dev), sin recarga en caliente de la configuración, sin métricas por llamada.
