# Soporte

Qué versiones reciben correcciones, sobre qué corre resilience4cata y qué esperar cuando pides ayuda. Lo que una
versión conserva de la anterior está en [Compatibilidad](compatibility.md); cómo reportar una vulnerabilidad, en la
[política de seguridad](https://github.com/fabiangftech/resilience4cata/blob/main/SECURITY.md).

## Versiones que reciben correcciones :id=versions

| Versión | Correcciones de bugs | Correcciones de seguridad |
|---|---|---|
| La última minor de 1.x | Sí, como patch de esa minor | Sí, como patch de esa minor |
| Minors anteriores de 1.x | No: actualiza a la última minor | No: actualiza a la última minor |
| 1.x una vez que salga 2.0.0 | No | Sí, en la última minor de 1.x, durante 12 meses después de 2.0.0 |
| 0.x | No: actualiza a 1.x | No: actualiza a 1.x |

Actualizar dentro de 1.x no debería pedirte ningún cambio: la API, el código generado, las claves de configuración,
las métricas y los códigos de error siguen siendo compatibles, y el CI compara cada cambio con la última versión
([cómo se comprueba](compatibility.md#how-it-is-checked)). Por eso una corrección va solo a la última minor.

2.0.0 no tiene fecha. Cuando la tenga, el [changelog](../changelog.md) y esta página dirán cuándo terminan los
12 meses.

## Java y plataformas :id=platforms

- **Java 21 o posterior**, para compilar y para ejecutar. Todos los módulos se compilan con `--release 21`, salvo
  `resilience4cata-micronaut`, que necesita Java 25 como Micronaut 5.
- **Probado en cada cambio:** Java 21 y 25 en Linux, e imágenes nativas de GraalVM de aplicaciones Java puras,
  Spring Boot y Micronaut.
- **Probado cada semana:** la última versión de Java y la versión early-access de la siguiente, y Windows. Una falla en una
  versión early-access se reporta, no se corrige con apuro: esa versión todavía puede cambiar.
- **macOS no se prueba de forma periódica**, ni antes de una versión: la librería está pensada para correr en Linux
  en producción. La ejecución semanal puede incluir macOS cuando se lanza a mano.
- Un bug que solo aparece en una versión más nueva de Java es un bug como cualquier otro, y se corrige en la última
  minor.

## Frameworks :id=frameworks

| Integración | Versión más antigua soportada |
|---|---|
| `resilience4cata-spring` | Spring Boot 4.1 |
| `resilience4cata-spring-boot3` | Spring Boot 3.5 |
| `resilience4cata-micronaut` | Micronaut 5.2, sobre Java 25 |
| `resilience4cata-micronaut4` | Micronaut 4.10, sobre Java 21 |
| `resilience4cata-quarkus` | Quarkus 3.40, Quarkus 4 incluido |

Cada integración se prueba en su versión más antigua soportada y en la última de su línea. Un módulo para una línea
anterior de un framework recibe cada versión mientras ese framework siga corrigiendo esa línea; cuando deja de
hacerlo, el módulo puede dejar de publicarse, con aviso una minor antes
([versiones de los frameworks](compatibility.md#framework-versions)).

## Pedir ayuda :id=help

resilience4cata tiene un solo mantenedor. Las preguntas y los bugs se responden según disponibilidad, sin plazo; las
vulnerabilidades reciben respuesta en siete días.

- **Preguntas e ideas:** [GitHub Discussions](https://github.com/fabiangftech/resilience4cata/discussions).
- **Bugs:** un [issue](https://github.com/fabiangftech/resilience4cata/issues) con el código `R4C-…` si lo hay, la
  anotación o la configuración involucrada, y las versiones de Java, de resilience4cata y del framework. Un test
  que falla, o unas pocas líneas que lo reproduzcan, es lo que más rápido lo hace corregir.
- **Vulnerabilidades:** un
  [reporte privado de vulnerabilidad](https://github.com/fabiangftech/resilience4cata/security/advisories/new),
  nunca un issue público ([política de seguridad](https://github.com/fabiangftech/resilience4cata/blob/main/SECURITY.md)).

Si tu empresa depende de resilience4cata, [GitHub Sponsors](https://github.com/sponsors/fabiangftech) paga el tiempo
que esto lleva.
