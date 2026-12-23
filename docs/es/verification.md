# Cómo se prueba

Qué se comprueba antes y después de que un cambio llegue a `main`, qué verifica cada comprobación y qué informaron los pipelines. Cada número de esta página sale de una ejecución de GitHub Actions, del análisis de `main` en SonarCloud o de una corrida de benchmarks en AWS. Ninguno sale de la máquina de un desarrollador. Los datos son del 2026-12-01.

Cada comprobación es un comando de Gradle que también se ejecuta en local. Los archivos de workflow en `.github/workflows/` dan el comando al principio.

## De un vistazo :id=summary

| Comprobación | Qué verifica | Cuándo |
|---|---|---|
| [build](#build) | Los tests de cada módulo en JDK 21 y 25, el javadoc, y el código generado por el procesador de la última versión sobre el runtime nuevo | Cada PR y merge |
| [alloc-gate](#alloc-gate) | Los bytes asignados por llamada no superan su presupuesto (0 B/op en los caminos síncronos de éxito y de rechazo) | Cada PR y merge |
| [sonar](#sonar) | Cobertura y análisis estático | Cada PR y merge |
| [consumer](#consumer) | Los artefactos publicados, instalados como lo hace un usuario, con Gradle y con Maven | PRs y merges que cambian lo que se publica |
| [native](#native) | Cuatro aplicaciones compiladas a imágenes nativas de GraalVM, con sus tests ejecutados dentro de las imágenes | PRs que tocan el runtime, cada merge, cada noche |
| [stress](#stress) | Las políticas lock-free bajo jcstress, en x86 y ARM | Cada merge, cada noche; corridas más largas cada semana |
| [fuzz](#fuzz) | Los tests de modelo y de fuzz con semilla, con semillas nuevas | Cada noche |
| [platforms](#platforms) | El build completo en Windows (y macOS a mano), el JDK más reciente y el siguiente JDK early-access | Cada semana |
| [canary](#canary) | Los checks de los módulos de frameworks sobre las releases más nuevas de Spring Boot, Micronaut y Quarkus, antes de que el proyecto las adopte | Cada semana |
| [mutation](#mutation) | Si los tests de core, del procesador, de config y de reactor detectan los cambios que PIT hace a su código | Cada semana |
| [soak](#soak) | Dos horas de carga sobre las políticas, y una hora sobre una aplicación Spring Boot, una Micronaut y una Quarkus, buscando cualquier cosa que crezca | Cada semana |
| [Benchmarks en AWS](#aws) | Tiempo y allocations por llamada frente a Resilience4j, colas con contención, servicios con un límite de CPU | Antes de una versión, o cuando un cambio toca un camino caliente |

## En cada pull request y merge :id=per-change

### build :id=build

`./gradlew build -PtestJdk=<21|25>` compila cada módulo con `-Xlint:all -Werror` (también el código generado), ejecuta los tests y genera el javadoc, una vez en JDK 21 y otra en JDK 25. Un tercer job, `generated code (last release)`, compila los tests de ejemplo con el procesador de anotaciones de la última versión y los ejecuta sobre el runtime nuevo. Es la regla de [compatibilidad](reference/compatibility.md): el código generado por `1.a` funciona sobre `1.b`.

Los pipelines publican los informes JUnit solo cuando un job falla. El conjunto completo más reciente es del job JDK 28 early-access de `platforms` del 2026-12-01 (commit `bd2ee17`), que ejecutó todas las tareas de test (`--continue`). Tests por módulo:

| Módulo | Tests | Qué cubren |
|---|---:|---|
| `examples` | 2 150 | De punta a punta, con código generado real: cada política, `Mono` y `Flux`, los snippets de la documentación, el TCK de Reactive Streams para los publishers generados, BlockHound |
| `reactor` | 905 | Soporte de `Mono` y `Flux`, los operadores de `Pipeline`, el test diferencial de un `Flux` de un elemento frente a `Mono` |
| `core` | 484 | Cada política, incluidos los tests de modelo que comparan cada una con un modelo de referencia pequeño, semilla tras semilla |
| `processor` | 222 | Generación de código, errores en tiempo de compilación, el fuzz del procesador |
| `spring` | 155 | Integración con Spring Boot |
| `config` | 146 | Propiedades, variables de entorno y propiedades del sistema, el fuzz de configuración |
| `quarkus/it` | 116 | Extensión y aplicación de Quarkus |
| `micronaut` | 105 | Integración con Micronaut |
| `testkit`, `junit`, `micrometer`, `opentelemetry`, `site`, `stress`, `native/*` | 146 | Utilidades de test, métricas, el sitio de documentación, Lincheck y las aplicaciones nativas sobre la JVM |
| **Total** | **4 429** | |

`reactor`, `spring`, `micronaut`, `junit` y `opentelemetry` ejecutan sus tests una segunda vez contra la versión más antigua soportada de su framework, con lo que la corrida llega a 5 630 ejecuciones de tests. 132 de los tests de `examples` son reglas que el TCK de Reactive Streams declara no verificables, así que se omiten. Estas cifras son de antes de [#164](https://github.com/fabiangftech/resilience4cata/pull/164) y [#165](https://github.com/fabiangftech/resilience4cata/pull/165), que añadieron 4 y 41 tests.

### alloc-gate :id=alloc-gate

`./gradlew :benchmark:allocationCheck` ejecuta cada benchmark listado en `benchmark/allocation-budgets.properties` con el profiler de GC de JMH, en tres forks (cinco para un benchmark cuyas forks se reparten), y falla si un benchmark asigna su presupuesto o más por llamada. El tiempo en runners compartidos es ruido; los bytes por llamada no, así que solo los bytes bloquean. Hay 64 presupuestos, y 33 de ellos son de 0 B/op: todos los caminos síncronos de éxito y de rechazo. Los caminos async asignan sus futures y tienen presupuestos medidos. Cómo funciona el gate y por qué usa tres forks: [Gate de allocations](benchmarks.md#gate-de-allocations).

### sonar :id=sonar

`./gradlew classes :examples:testCodeCoverageReport sonar -Pcoverage` mide la cobertura de los tests unitarios y de punta a punta y la envía a [SonarCloud](https://sonarcloud.io/project/overview?id=fabiangftech_resilience4cata). El análisis de `main` en `51bf47a` (2026-12-01):

| Medida | Valor |
|---|---:|
| Cobertura | 90,8 % |
| Cobertura de líneas | 94,5 % |
| Cobertura de ramas | 84,7 % |
| Vulnerabilidades | 0 |
| Security hotspots | 0 |
| Quality gate | Superado |
| Líneas de código | 21 757 |

### consumer :id=consumer

`consumer/check.sh` publica cada módulo en un directorio de staging local y comprueba que el BOM lista exactamente lo que se publica. Después compila y ejecuta una aplicación pequeña que depende de esos artefactos, con Gradle (class path y module path) y con Maven, con `-Xlint:all -Werror`. Los tests del build usan dependencias de proyecto, así que esta es la única comprobación que lee los POM, los metadatos de módulo de Gradle y el BOM. `release.yml` ejecuta el mismo script sobre el bundle antes de subirlo.

### native :id=native

Imágenes nativas de GraalVM de cuatro aplicaciones, con sus tests ejecutados dentro de la imagen:

- la aplicación de la guía de Quarkus (`quarkus:it`);
- una aplicación Spring Boot y otra Micronaut (`native:spring`, `native:micronaut`): una clase anotada, una interfaz envuelta, configuración YAML, health, métricas, el endpoint, y métodos `Mono` y `Flux`;
- una aplicación Java sin framework (`native:java`), que funciona solo con los metadatos propios de la librería.

Un quinto job, `native (footprint)`, mide lo que la librería añade a una imagen. Arranca cada imagen 10 veces junto a la misma aplicación compilada sin resilience4cata. La corrida nocturna del 2026-11-30 (medianas):

| Aplicación | Imagen | Arranque | RSS tras arrancar | RSS tras 2 000 peticiones |
|---|---:|---:|---:|---:|
| Spring Boot, con menos sin | +1,9 MB | +16 ms | +9,2 MB | +7,0 MB |
| Micronaut, con menos sin | +1,9 MB | +10 ms | +4,7 MB | +2,6 MB |

El footprint es un informe, no un gate. Qué incluye la medición: [Huella en una imagen nativa](benchmarks.md#native-footprint).

### Otras comprobaciones :id=other-checks

- **actionlint** revisa cada archivo de workflow cuando cambia alguno.
- **site** genera la documentación y comprueba que cada página de cada idioma se renderiza y que cada enlace generado apunta a una página que existe.
- En `build`, `DocsTest` comprueba que cada bloque Java de las páginas de usuario se compila desde una región marcada de los tests de ejemplo, y que cada traducción tiene las páginas y los ids de los títulos en inglés.

## Después de cada merge y cada noche :id=nightly

### stress :id=stress

Las políticas lock-free tienen tests de jcstress: 68 tests que ejecutan las mismas operaciones en varios threads a la vez y comprueban cada resultado que permite el modelo de memoria. Se ejecutan en x86 y en ARM. En x86, que es TSO, un orden de memoria debilitado no puede fallar; ARM reordena más, y la librería está ajustada para él. Después de cada merge a `main` y cada noche, en modo quick:

| Corrida | Máquina | Resultados | Fallidos |
|---|---|---:|---:|
| `main` en `8a88a39`, 2026-12-01 | x64 | 2 406 | 0 |
| | arm64 | 1 092 | 0 |

`stress-default` ejecuta el modo por defecto cada semana, en tres fragmentos por máquina: unos 170 minutos por fragmento en x64 y 60 en ARM. La corrida del 2026-11-28 tuvo 5 994 resultados en x64 y 2 700 en ARM, ninguno fallido. `stress-mutants`, que se lanza a mano tras cambiar una política lock-free, debilita una protección de core cada vez y comprueba que un grupo de jcstress lo detecta.

`./gradlew :stress:test` también ejecuta model checking con Lincheck, dentro de `build`.

### fuzz :id=fuzz

Los tests con semilla se ejecutan en `build` con semillas fijas. Cada noche vuelven a ejecutarse desde una semilla nueva (la hora de la corrida en ms), con muchos más casos:

| Suite | Qué hace cada semilla | Por noche | Duración (2026-11-29) |
|---|---|---|---:|
| models | Lleva una política y un modelo de referencia pequeño por las mismas operaciones aleatorias, y los compara tras cada paso | 100 × las semillas del build | 10,5 min |
| processor fuzz | Compila fuentes anotadas aleatorias y comprueba el resultado | 30 000 fuentes | 15,5 min |
| config fuzz | Lee valores aleatorios desde fuentes aleatorias, los compara con un modelo, y los estropea | 1 000 000 semillas | 5,0 min |
| flux fuzz | Manda 300 callers solapados por un pipeline `Flux` aleatorio cuyo rate limiter y bulkhead pueden esperar; los callers piden poco y cancelan | 10 000 semillas | desde el 2026-12-02 |

Un fallo nombra su semilla y el comando que la repite. Una semilla que encuentra un bug pasa a ser un test fijo, para que el build lo conserve.

## Cada semana :id=weekly

### platforms :id=platforms

El build completo en Windows, en el JDK más reciente (27) y en el siguiente build early-access (28-ea), y en macOS cuando se lanza a mano con *Include macOS*. Allí cambian las rutas, los finales de línea, las variables de entorno, el reloj y la planificación de threads. macOS no está en la corrida semanal: GitHub arranca las corridas programadas con horas de retraso, y entonces sus runners de macOS a menudo nunca toman el job (cancelado a los 15 minutos el 2026-11-23 y el 2026-12-07). Los mantenedores compilan en macOS sobre Apple silicon, como el runner `macos-15`, y se lanza a mano antes de cada release. El job de JDK 28-ea muestra su resultado sin hacer fallar el workflow. Sus fallos vienen de herramientas de test que aún no lo soportan (BlockHound, los proxies CGLIB de Spring, el dev mode de Quarkus), mientras que los tests propios de la librería pasan.

### canary :id=canary

Los checks de `spring`, `spring-boot3`, `micronaut`, `micronaut4` y `quarkus/it` sobre la release más nueva de cada línea de framework: Spring Boot 4 y 3.5, las plataformas Micronaut 5 y 4.10, y Quarkus. El proyecto adopta una release solo cuando tiene dos semanas, a través de Dependabot, y las líneas Spring Boot 3.5 y Micronaut 4.10 se suben a mano, así que esta corrida ve una release que rompe un módulo antes de que el proyecto pase a ella. Las versiones vienen de Maven Central y reemplazan a las fijadas solo durante la corrida: `./gradlew :micronaut:check -Pr4c.canary.micronautPlatform=<version>` hace lo mismo en local. Un fallo abre un issue, o comenta en el que esté abierto, y una corrida en la que todas las releases pasan lo cierra. El milestone o release candidate más nuevo de las líneas más recientes, cuando lo hay, también corre y muestra su resultado sin hacer fallar el workflow ni abrir un issue: una pre-release puede romperse por motivos propios. Las suites sobre las versiones mínimas soportadas, que forman parte de cada `check`, mantienen sus versiones fijadas.

### mutation :id=mutation

PIT cambia el código compilado de core con un cambio pequeño cada vez (una condición invertida, un valor de retorno sustituido, una llamada eliminada) y ejecuta los tests de core contra cada cambio. Cada cambio que ningún test detecta aparece en el resumen del job. La corrida semanal del 2026-11-29 tardó 10 minutos:

| Medida | Valor |
|---|---:|
| Mutantes | 2 053 |
| Detectados por un test | 1 664 (81,1 %) |
| No detectados | 297 |
| No alcanzados por ningún test | 92 |
| Detectados entre los mutantes que alcanzan los tests (test strength) | 84,9 % |
| Cobertura de líneas de las clases mutadas | 92 % (3 719 de 4 038) |
| Tests ejecutados | 12 017 |

Un segundo job hace lo mismo con el procesador, contra sus tests salvo los de fuzz, el compilador de Eclipse y Lombok, que compilan demasiado para ejecutarse una vez por cambio (`-Pmutation.module=processor`). Dos más lo hacen con `config` (sin su test de actualización, que necesita la última versión de Maven Central) y `reactor`. El código de reactor que solo se ejecuta cuando compiten hilos lo comprueba jcstress, que PIT no ve.

Es un informe, no un gate. Los tests nuevos de carreras también se comprueban a mano contra mutantes del código que protegen, como piden las reglas del proyecto.

### soak :id=soak

`./gradlew :examples:soakTest` ejecuta todas las políticas durante dos horas con relojes reales, en JDK 21 y 25: síncronas, async, `Mono`, `Flux` y un `Pipeline`, con backends que responden, fallan, responden tarde o nunca, una tormenta de fallos un segundo de cada cuatro, y callers que cancelan. Unas 60 veces durante la corrida mide el heap tras un GC completo, los threads de la librería, las tareas de timer, los meters y las instancias del registry. Qué comprueba: [Prueba de carga larga](benchmarks.md#prueba-de-carga-larga). La corrida del 2026-11-29:

| | JDK 21 | JDK 25 |
|---|---:|---:|
| Llamadas | 44 030 992 | 44 012 184 |
| Eventos | 55 419 386 | 55 021 950 |
| Heap tras GC, inicio → final | 9,6 → 9,6 MB | 9,9 → 10,0 MB |
| Comprobaciones superadas | todas | todas |

Entre las comprobaciones: cada llamada async terminó, no quedó ninguna tarea de timer, slot del bulkhead ni permiso del adaptive limit, el watchdog del timeout olvidó cada thread muerto, no apareció ningún thread nuevo de la librería ni instancia nueva del registry, cada meter y cada serie de OpenTelemetry pertenece a una instancia del registry, y Reactor no descartó ningún error.

El mismo job ejecuta una aplicación Spring Boot, una Micronaut y una Quarkus durante una hora cada una bajo carga HTTP (`:spring:soakTest`, `:micronaut:soakTest`, `:quarkus:it:soakTest`). Busca lo que añade el framework: beans con scope de petición que llevan políticas, el registro de métricas del framework, su contexto llevado a los reintentos, y sus endpoints leídos una vez por segundo. Qué comprueba, y una primera corrida: [En las aplicaciones de los frameworks](benchmarks.md#soak-frameworks).

## Medido en AWS :id=aws

El tiempo por llamada se mide con JMH en AWS y no en los runners compartidos de CI, cuyos tiempos son ruido. `infra/bench.sh` ejecuta cada benchmark en máquinas `c7g.xlarge` temporales (4 núcleos Graviton3 con reloj fijo) y compara dos revisiones en la misma máquina. Una corrida completa tarda unos 20 minutos y se destruye al terminar. Cómo funciona: [Corridas en paralelo en AWS](benchmarks.md#corridas-en-paralelo-en-aws-infra). Lo que ve un servicio HTTP se mide aparte con `infra/loadtest.sh`: carga k6 contra 14 servicios, cada uno en sus propias máquinas ([Prueba de carga HTTP](benchmarks.md#http-load-test)).

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 21, frente a Resilience4j 2.4.0 con configuración equivalente, nanosegundos por llamada con cuatro threads. De [Circuit breaker con tasas de fallos realistas (2026-11-02)](benchmarks.md#failure-rates) y [Percentiles con contención (2026-11-12)](benchmarks.md#percentiles).

| Escenario, cuatro threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|
| Circuit breaker, todas las llamadas tienen éxito | 1,9 ns | 807,8 ns |
| Circuit breaker, falla una llamada de cada 1 000 | 11,2 ns | 1 024,8 ns |
| Rate limiter, permisos libres, p99.9 | 110 µs | 910 µs |
| Bulkhead, slots libres, p99.9 | 555 ns | 1,8 µs |

[Servicios con límite de CPU](benchmarks.md#cpu-limit) ejecutó servicios Spring Boot, Micronaut y Quarkus sobre 1.0.0-RC4 durante 10 minutos de carga a 1 500 pedidos por segundo, con el backend caído un minuto y lento otro. Corrieron sin límite y limitados a 1 y a 0,5 núcleos. En todas las corridas ningún timeout saltó antes de tiempo y las políticas respetaron sus límites. Cada resultado, con su configuración: [Rendimiento](performance.md) y [Benchmarks en detalle](benchmarks.md).

## Historial de los pipelines :id=record

Ejecuciones del 2026-11-01 al 2026-12-01, de la API de GitHub Actions. Una ejecución cancelada fue sustituida por otra más nueva; no falló. La duración es la mediana de las ejecuciones con éxito; una ejecución que encuentra sus tareas en la caché de build de Gradle tarda menos.

| Workflow | Ejecuciones | Con éxito | Fallidas | Canceladas | Duración mediana |
|---|---:|---:|---:|---:|---:|
| build | 271 | 254 | 5 | 11 | 7,5 min |
| alloc-gate | 271 | 259 | 2 | 9 | 5,7 min |
| sonar | 272 | 258 | 4 | 9 | 4,4 min |
| native | 245 | 227 | 9 | 8 | 3,9 min |
| stress | 158 | 88 | 1 | 68 | 61 min |
| consumer | 95 | 92 | 2 | 1 | 1,4 min |
| site | 76 | 75 | 1 | 0 | 1,1 min |
| actionlint | 56 | 56 | 0 | 0 | 0,2 min |
| fuzz | 21 | 18 | 3 | 0 | 13,5 min |
| platforms | 14 | 6 | 8 | 0 | 20 min |
| release | 9 | 9 | 0 | 0 | 21,4 min |
| mutation | 6 | 6 | 0 | 0 | 6,5 min |
| soak | 6 | 6 | 0 | 0 | 121 min |
| stress-default | 5 | 4 | 0 | 1 | 171 min |
| stress-mutants | 4 | 3 | 1 | 0 | 36 min |

- **stress** se cancela cada vez que un push más nuevo a `main` lo vuelve a lanzar, lo que explica la mayoría de sus 68 cancelaciones.
- **platforms**: el job de JDK 28 early-access falló en las 8 ejecuciones fallidas, por los motivos de [arriba](#platforms). Desde el 2026-12-01 ese job ya no hace fallar el workflow. macOS falló en 5 de ellas y Windows en 3. El último fallo de macOS (2026-11-30) fue un test cuyo timeout también contaba la espera por un slot del bulkhead, y [#162](https://github.com/fabiangftech/resilience4cata/pull/162) lo corrigió.
- **fuzz**: los 3 fallos fueron Gradle sin poder descargar un plugin que solo usan los proyectos de test nativos, antes de ejecutar ningún test. El workflow no depende de él desde [#162](https://github.com/fabiangftech/resilience4cata/pull/162).
- **native**: 6 de los 9 fallos fueron en el job del informe de footprint.

Todas las ejecuciones son públicas en la pestaña [Actions](https://github.com/fabiangftech/resilience4cata/actions) del repositorio.
