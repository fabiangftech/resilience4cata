# Acerca de :id=about

resilience4cata pone retries, circuit breakers, rate limiters, timeouts, bulkheads, hedges, límites adaptativos y
fallbacks sobre un método Java normal con una sola anotación, y hace el trabajo en tiempo de compilación: un
procesador de anotaciones escribe el código que escribiría a mano un desarrollador cuidadoso, así que en ejecución no
hay nada que descubrir, ni proxies ni reflexión. Es un proyecto de código abierto bajo la
[Apache License 2.0](https://github.com/fabiangftech/resilience4cata/blob/main/LICENSE).

## El nombre :id=name

El *cata* de resilience4cata es por mi hija recién nacida.

## Por qué existe :id=why

Casi todo servicio que llama a otro necesita resiliencia, y en Java eso ha significado elegir entre dos concesiones.
Las anotaciones, la forma más legible de decir "reintenta esta llamada, y deja de hacerla si sigue fallando", solo
funcionan dentro de un framework que intercepta la llamada en ejecución: Spring AOP, AspectJ, un contenedor CDI. La
alternativa es envolver cada llamada a mano con una API programática.

resilience4cata hace que sea el compilador quien lea las anotaciones. Así las políticas funcionan en cualquier
programa Java, con o sin framework, y el código generado se puede medir y mantener sin asignaciones en el camino que
recorre cada llamada exitosa. El razonamiento detrás de cada decisión está en las
[decisiones de diseño](design.md), y la comparación con las otras librerías en los
[documentos de investigación](research/01-landscape.md).

## Cómo se construye :id=principles

Algunas reglas dan forma a cada cambio:

- **Medido, no prometido.** Cada cifra de rendimiento de este sitio sale de un benchmark del repositorio, con su
  configuración, su máquina y su margen de error, en [benchmarks](benchmarks.md). El CI rechaza un pull request que
  haga asignar memoria a un camino de éxito.
- **Las carreras se prueban, no se esperan.** El código concurrente se comprueba de forma determinista a través de
  puntos de prueba, con [jcstress](https://github.com/openjdk/jcstress) en ARM y x86, y con model checking; las
  pruebas de mutación confirman que los tests detectan una línea rota ([verificación](verification.md)).
- **La compatibilidad es una promesa que cumplen los tests.** Dentro de 1.x la API, el código generado y la
  configuración siguen siendo compatibles: el código generado por un procesador anterior corre en versiones nuevas, y
  cada nombre de métrica, ruta de endpoint, clave de configuración y código de error está en un archivo de contrato
  que el build compara ([compatibilidad](reference/compatibility.md)).
- **Los errores se explican solos.** Cada error tiene un código `R4C-…` estable, con una página que dice qué lo
  provoca y cómo arreglarlo ([errores](errors.md)).
- **La documentación es parte del código.** Los ejemplos de este sitio se compilan y se ejecutan como tests, y cada
  página existe en inglés, español, portugués y chino.

## En qué punto está :id=status

La primera versión, la 0.1.0, se publicó el 25 de octubre de 2026, y la 1.0.0, la primera estable, el 21 de noviembre
de 2026. El [changelog](changelog.md) lista cada versión desde entonces, y el [roadmap](roadmap.md) lo que viene. La
librería funciona sola en Java 21+ sin framework, y tiene integraciones para Spring Boot, Micronaut y Quarkus,
incluidas las imágenes nativas de GraalVM.

## El autor :id=author

Soy Fabián G, autor y mantenedor de resilience4cata. Puedes encontrarme en
[LinkedIn](https://www.linkedin.com/in/fabian-gf).

## Participa :id=contact

- **Preguntas e ideas:** [GitHub Discussions](https://github.com/fabiangftech/resilience4cata/discussions).
- **Bugs:** un [issue](https://github.com/fabiangftech/resilience4cata/issues) con el código `R4C-…` si lo hay, la
  anotación o configuración involucrada, y las versiones de Java y de resilience4cata.
- **Problemas de seguridad:** un
  [reporte privado de vulnerabilidad](https://github.com/fabiangftech/resilience4cata/security/advisories/new), no
  un issue público.
- **Qué tiene soporte:** qué versiones reciben correcciones, sobre qué versiones de Java y de los frameworks, y qué
  esperar del mantenedor: [Soporte](reference/support.md).
- **Código y documentación:** los pull requests son bienvenidos; la
  [guía de contribución](https://github.com/fabiangftech/resilience4cata/blob/main/CONTRIBUTING.md) explica cómo
  compilar, probar y medir un cambio.

Si resilience4cata te resulta útil, una estrella en [GitHub](https://github.com/fabiangftech/resilience4cata) ayuda a
que otros lo encuentren.
