# Blog

Artículos sobre cómo está construido resilience4cata, qué mide y cómo usarlo bien.

## Sale resilience4cata 1.4.0

*1 de enero de 2027*

Cómo actualizar, qué cambia por sí solo en Micronaut y Quarkus (el contexto en los intentos asíncronos, y por qué Spring Boot pregunta antes) y qué llegó después del adelanto: deadlines entre llamadas y `@Timeout(total)`, el conteo de intentos, un orden de políticas para `Pipeline`, errores de compilación que enlazan a su corrección, una guía para combinar políticas, una política de soporte y los frameworks bajo carga. [Leer el artículo](release-1-4.md)

## resilience4cata 1.4.0, el 1 de enero: lo que viene

*10 de diciembre de 2026*

Siete funcionalidades, todas desactivadas por defecto: contexto en las llamadas asíncronas, conteo y latencia de llamadas, un circuit breaker que pasa solo a half-open y espera más cada vez, presupuestos de tiempo comprobados por el compilador, un manifest y un historial de eventos. Además, un retry asíncrono más rápido y una regresión del rate limiter corregida. [Leer el artículo](coming-in-1-4.md)

## resilience4cata 1.3.0: Spring Boot 3 y Micronaut 4

*3 de diciembre de 2026*

Dos módulos nuevos llevan las integraciones con Spring Boot y Micronaut a Spring Boot 3.5 y a Micronaut 4.10 sobre Java 21: cómo se construyen con las mismas fuentes, qué cambia, cómo se prueban y cuánto tiempo se mantienen. [Leer el artículo](spring-boot-3-and-micronaut-4.md)

## resilience4cata 1.0.0-RC4: tu propio bulkhead ya no abre el breaker

*14 de noviembre de 2026*

El piloto encontró el circuit breaker abriéndose por el propio bulkhead lleno del método en un arranque en frío, sin ninguna falla del backend. Por qué es una trampa, la regla en RC4, y la corrida del piloto con el código nuevo. [Leer el artículo](release-candidate-4.md)

## Probar código lock-free también en ARM, no solo en x86

*10 de noviembre de 2026*

Las pruebas de concurrencia ahora corren en ARM y x86 después de cada merge: por qué x86 solo no podía detectar un orden de memoria debilitado, qué mostraron tres corridas en cada una, y por qué la única carrera que encuentran es igual de frecuente en x86. [Leer el artículo](jcstress-on-arm-and-x86.md)

## Hedging cuando los hedges compiten por el mismo servicio

*5 de noviembre de 2026*

Una simulación de `@Hedge` contra un único servicio compartido, con cargas del 30 % al 95 %: cuándo el hedging recorta la cola, cuándo colapsa el servicio, y qué cambian el presupuesto, el límite adaptativo y la cancelación. [Leer el artículo](hedging-under-contention.md)

## resilience4cata 1.0.0-RC2: pruébalo antes de la 1.0

*4 de noviembre de 2026*

La API está congelada para la 1.0: qué significa aquí un release candidate, qué cambió en el camino, cómo probarlo y qué feedback todavía puede cambiar la 1.0.0. [Leer el artículo](release-candidate.md)

## Lo que cuesta una anotación de resiliencia en Spring, Micronaut y Quarkus

*1 de noviembre de 2026*

Los beans que cada framework entrega a una aplicación, medidos contra los aspectos e interceptores de Resilience4j y SmallRye Fault Tolerance, más los seis casos que resilience4cata no ganó y lo que se hizo con el hedge. [Leer el artículo](framework-annotations.md)

## Un circuit breaker de 1.9 ns: resiliencia generada al compilar

*27 de octubre de 2026*

Por qué los decoradores cuestan algo en cada llamada, qué escribe en su lugar un procesador de anotaciones, y cómo se compara resilience4cata con Resilience4j 2.4.0, empates y salvedades incluidos. [Leer el artículo](compile-time-resilience.md)
