# Sale resilience4cata 1.4.0

resilience4cata 1.4.0 ya está en Maven Central. El [adelanto del 10 de diciembre](coming-in-1-4.md) repasó sus siete
funcionalidades. Este post cuenta cómo actualizar, qué cambia por sí solo en Micronaut y Quarkus, y qué se sumó en
las tres semanas desde entonces.

*1 de enero de 2027 · por [fabiangftech](https://github.com/fabiangftech), autor de resilience4cata*

## Actualizar :id=upgrading

Cambia la versión:

<!-- not-compiled: build configuration -->
```groovy
dependencies {
    implementation 'dev.resilience4cata:resilience4cata-all:1.4.0'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor:1.4.0'
}
```

Con el BOM, `resilience4cata-bom:1.4.0` ([instalación](../start/installation.md)). La API, el código generado y la
configuración de 1.3.0 quedan como están, y el código generado por cualquier procesador 1.x sigue funcionando sobre
1.4.0. Una cosa se mueve en el build: el procesador ahora depende de `resilience4cata-core`, para la aritmética de
los presupuestos de tiempo. Gradle y Maven lo llevan al processor path por su cuenta, y el class path de la
aplicación no cambia.

## Lo que cambia sin pedirlo: el contexto en Micronaut y Quarkus :id=what-changes-without-asking-context-in-micronaut-and-quarkus

Cada funcionalidad nueva de 1.4.0 viene apagada, con una excepción: la propagación de contexto en dos frameworks. Un
retry asíncrono, un hedge o una espera arrancan su trabajo en otro hilo, y hasta ahora la traza y el MDC del que
llama se quedaban atrás.

- **Micronaut** lleva su `PropagatedContext` a ese trabajo, como hacen los executors del propio Micronaut: el intento
  ve la traza, el MDC y la request del que llama. `resilience4cata.micronaut.context-propagation.enabled=false`
  mantiene el comportamiento anterior. No con `micronaut.propagation=scoped-value`.
- **Quarkus**, con `quarkus-opentelemetry` y `resilience4cata-opentelemetry`, lleva el span actual, y Quarkus pone
  los ids de traza y de span en el MDC del intento. Antes, esos intentos empezaban trazas nuevas.
  `quarkus.resilience4cata.context-propagation.enabled=false` (en tiempo de build) mantiene el comportamiento
  anterior.
- **Spring Boot** lo hace solo si se lo pides, con `resilience4cata.spring.context-propagation.enabled=true`.
  Registra un `MicrometerContextPropagator`, que captura cada valor que conoce la librería de propagación de contexto
  de Micrometer. Esa captura se arma en cada llamada asíncrona, incluso en una que termina bien enseguida, por eso
  queda apagado por defecto.

Los propagadores de Micronaut y de OpenTelemetry cuestan unos pocos nanosegundos y no reservan memoria, por eso
están encendidos. El de Micrometer arma su captura cada vez:

| Propagador | Retry asíncrono cuyo primer intento termina bien, 1 hilo |
|---|---:|
| ninguno | 13.1 ns, 24 B |
| `PropagatedContext` de Micronaut | 19.0 ns, 24 B |
| `OpenTelemetryContextPropagator` | 22.2 ns, 24 B |
| `MicrometerContextPropagator` | 82.9 ns, 232 B |

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 21, ns y bytes por llamada. De [los propagadores de contexto de las
> integraciones](../benchmarks.md#context-defaults).

Sin framework, `OpenTelemetryContextPropagator` en `resilience4cata-opentelemetry` hace lo mismo para cualquier
aplicación con OpenTelemetry, a través del almacenamiento de contexto que tenga, el del agente Java incluido
([OpenTelemetry](../guides/opentelemetry.md#context)). Ver [métodos async](../guides/async.md#context-frameworks).

## Desde el adelanto :id=since-the-preview

- **Los errores de compilación enlazan a su corrección.** Cada error que reporta el procesador termina con un enlace
  a su sección de la [referencia de errores](../errors.md), que muestra un ejemplo incorrecto y cómo corregirlo:

  <!-- not-compiled: compiler output -->
  ```text
  error: [R4C-FB-002] @Fallback(method = "findFallbak") on find: no method named findFallbak in UserClient. Did you mean findFallback? … See https://resilience4cata.dev/en/errors?id=r4c-fb-002
  ```

  Los códigos no cambian. Compara con ellos, no con el texto.
- **Una guía para combinar políticas.** [Combinar políticas](../guides/combining.md) arma un método paso a paso,
  desde un retry hasta retry, timeout, breaker y fallback, dice qué problema resuelve cada capa y termina con los
  errores a evitar. Cada página de política tiene ahora la misma escalera, de lo simple a lo completo, y también las
  páginas de Spring Boot, Micronaut y Quarkus. Sobre un ejemplo cuyo método combina políticas, el sitio muestra el
  orden en que se anidan.
- **Una política de soporte.** [Soporte](../reference/support.md) dice qué versiones reciben correcciones (la última
  minor de 1.x), qué prueba el CI y cuánto tiempo recibe 1.x correcciones de seguridad una vez que salga 2.0.0
  (12 meses).
- **Los frameworks bajo carga.** Una aplicación Spring Boot, una Micronaut y una Quarkus corren ahora una hora bajo
  carga cada semana, buscando cualquier cosa que crezca, y un canary semanal ejecuta las comprobaciones de las
  integraciones sobre la versión más nueva de cada framework antes de que el proyecto la adopte
  ([cómo se prueba](../verification.md#soak)).

## Los números :id=the-numbers

Frente a Resilience4j 2.4.0, en las mismas máquinas, 1.4.0 fue más rápido en 147 de 152 pares comparables. Los
cinco que perdió fueron el rate limiter con cuatro hilos, una regresión desde 1.1.0 que 1.4.0 corrige: medido de
nuevo después de la corrección, un permiso libre tarda 184 ns frente a 268 ns de Resilience4j.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 21. De [1.4.0 frente a 1.3.0 y Resilience4j 2.4.0](../benchmarks.md#release-1-4)
> y [el rate limiter con contención](../benchmarks.md#rate-limiter-clock-first).

## Lo que sigue :id=next

1.5.0 trata de los [deadlines entre llamadas](../roadmap.md#deadlines): un método protegido que llama a otro le pasa
solo el tiempo que queda, así un retry no empieza un intento que no puede terminar a tiempo. El diseño sigue
abierto; si tienes un caso para él, abre una [discusión](https://github.com/fabiangftech/resilience4cata/discussions).

La lista completa de cambios está en el [changelog](../changelog.md#v1-4-0).
