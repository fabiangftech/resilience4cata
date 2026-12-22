# Publicar una versión

Cómo se publica resilience4cata en Maven Central. Todo usa los plugins propios de Gradle `maven-publish` y `signing`; no hay plugins de publicación de terceros.

## Qué se publica

| artifactId | Contenido |
|---|---|
| `resilience4cata-annotations` | jar, fuentes, Javadoc, POM, metadatos de módulo de Gradle |
| `resilience4cata-core` | lo mismo; depende de `org.jspecify:jspecify` (scope `compile`) |
| `resilience4cata-processor` | lo mismo; depende de `resilience4cata-annotations` (scope `runtime`, para el processor path) |
| `resilience4cata-config` | lo mismo; depende de `resilience4cata-core` (`compile`) |
| `resilience4cata-micrometer` | lo mismo; depende de `resilience4cata-core` y de `io.micrometer:micrometer-core` (`compile`) |
| `resilience4cata-testkit` | lo mismo; depende de `resilience4cata-core` (`compile`) |
| `resilience4cata-opentelemetry` | lo mismo; depende de `resilience4cata-core` y de `io.opentelemetry:opentelemetry-api` (`compile`, la versión más antigua soportada, 1.62.0) |
| `resilience4cata-reactor` | lo mismo; depende de `resilience4cata-core` y de `io.projectreactor:reactor-core` (`compile`, la versión más antigua soportada, 3.6.0) |
| `resilience4cata-junit` | lo mismo; depende de `resilience4cata-testkit` y de `org.junit.jupiter:junit-jupiter-api` 5.10.5 (`compile`) |
| `resilience4cata-spring` | lo mismo; depende de `resilience4cata-core`, `resilience4cata-config` y de `org.springframework.boot:spring-boot-autoconfigure` (`compile`, la versión más antigua soportada, 4.1.0) |
| `resilience4cata-spring-boot3` | lo mismo, construido con las fuentes de `resilience4cata-spring` para Spring Boot 3.5; depende de `resilience4cata-core`, `resilience4cata-config` y de `org.springframework.boot:spring-boot-autoconfigure` (`compile`, la versión más antigua soportada, 3.5.0) |
| `resilience4cata-micronaut` | lo mismo; depende de `resilience4cata-core`, `resilience4cata-config` y de `io.micronaut:micronaut-inject` (`compile`, la versión más antigua soportada, 5.2.0) |
| `resilience4cata-micronaut4` | lo mismo, construido con las fuentes de `resilience4cata-micronaut` para Micronaut 4.10 y Java 21; depende de `resilience4cata-core`, `resilience4cata-config` y de `io.micronaut:micronaut-inject` (`compile`, 4.10.7, la de la plataforma más antigua soportada, 4.10.0) |
| `resilience4cata-quarkus` | lo mismo, la parte de ejecución de la extensión de Quarkus; depende de `resilience4cata-core`, `resilience4cata-config` y de `io.quarkus:quarkus-arc` (`compile`, la versión más antigua soportada, 3.40.1) |
| `resilience4cata-quarkus-deployment` | lo mismo, la parte de compilación de la extensión de Quarkus; depende de `resilience4cata-quarkus` y de `io.quarkus:quarkus-arc-deployment` (`compile`, 3.40.1) |
| `resilience4cata-all` | jar (solo `module-info`), fuentes, un jar de Javadoc con un README (javadoc rechaza un módulo sin paquetes), POM, metadatos de módulo; depende de `core`, `annotations` y `config` (`compile`) |
| `resilience4cata-bom` | solo POM y metadatos de módulo: restricciones sobre todos los módulos anteriores, en la misma versión |

groupId `dev.resilience4cata`. Cada jar lleva `LICENSE` y `NOTICE` (Apache-2.0) en `META-INF`, y los archivos son reproducibles (sin marcas de tiempo, orden fijo). `examples`, `benchmark` y `stress` no se publican.

## Cómo está organizado el build

- **`r4c.publish`** (`conventions/.../PublishConventionPlugin.java`), aplicado por cada módulo publicado: una publicación `mavenJava` con los campos de POM que exige Central (name, description tomada del `description` del módulo, url, licencia, developer, scm, issue tracker), la firma, y un repositorio de archivos `centralStaging` en `build/central-staging`.
- **`r4c.central`** (`CentralConventionPlugin.java`), aplicado por el `build.gradle` raíz:
  - `centralBundle` borra `build/central-staging`, publica ahí todos los módulos, lo verifica y lo comprime en `build/central-bundle.zip`. La verificación falla con una versión `-SNAPSHOT`, un módulo ausente, un jar de fuentes o de Javadoc ausente, o cualquier archivo sin su firma `.asc` y sus checksums `.md5`/`.sha1`. Solo entran los archivos de la versión publicada (sin `maven-metadata.xml`), y sin los checksums `.sha256`/`.sha512` que Gradle también escribe: Central no los exige, y cada archivo del bundle cuenta para la cuota mensual de archivos del Central Portal (1.000 archivos en el plan gratuito; una release de todos los módulos son unos 330 archivos: 328 en la 1.4.0, 17 módulos).
  - `centralUpload` envía el zip a la Publisher API del Central Portal (`POST /api/v1/publisher/upload`, `publishingType=USER_MANAGED`). Nada depende de esta tarea, así que `build` nunca sube nada, y falla sin token. Central valida un deployment `USER_MANAGED` y luego lo deja esperando en el portal hasta que alguien pulse **Publish**.
- **`apiCompatibility`** (`ApiCompatibilityTask.java`, que añade `r4c.publish` y ejecuta `check`, así que también `build` y el CI): japicmp compara el jar de cada módulo publicado con el mismo artefacto en `r4c.apiBaseline` (en `gradle.properties`: la última release) descargado de Maven Central, miembros públicos y protegidos, compatibilidad binaria y de código fuente. La API son los paquetes que el módulo exporta en `module-info.java`, o `r4cApi.packages` en su build file si no tiene (`micronaut`, `quarkus:runtime`); un módulo que no exporta ninguno (`processor`, `quarkus:deployment`) se omite, igual que un módulo sin base (nuevo desde la última release, o sin conexión). Las clases y miembros anotados `@Internal` (públicos solo para otro módulo de este proyecto o para el `ServiceLoader`) o `@Experimental` (todavía no asentados) quedan fuera. Contra una base anterior a esas anotaciones (0.11.0) aparecen como eliminados; desde una base que las tiene, quedan fuera de los dos lados. El reporte está en `<módulo>/build/reports/api-compatibility/api-changes.md`. Antes de la 1.0 un cambio incompatible es un aviso; desde la 1.0 hace fallar el build salvo que cambie la versión mayor. japicmp corre con el Worker API de Gradle, así que no añade ningún plugin de Gradle.
- **`consumer/check.sh`** (workflow `consumer`, en los PRs y pushes a `main` que tocan archivos de build, `module-info.java`, recursos o el procesador): instala resilience4cata como lo hace un usuario, desde los archivos publicados, que los tests del build nunca leen (usan dependencias de proyecto). Publica todos los módulos en `build/central-staging` (`--staged` revisa lo que ya está ahí), comprueba que el BOM lista exactamente los artefactos publicados, y después compila y ejecuta una aplicación pequeña (`consumer/app`: una interfaz y una clase anotadas, un método async, `resilience4cata.properties`) con `-Xlint:all -Werror`, con Gradle en el class path y como módulo con nombre (`consumer/gradle`) y con Maven en el class path (`consumer/maven`, con su propio repositorio local en `build/consumer/m2`), y resuelve cada artefacto del BOM con sus dependencias con las dos herramientas. Comprobado por mutación: `config` como dependencia `implementation` de `all`, el `module-info` de `all` sin `config`, un módulo fuera del BOM.
- `opentelemetry` reporta su versión como versión del instrumentation scope de OpenTelemetry: `processResources` escribe la `version` del build en `dev/resilience4cata/opentelemetry/version.properties`, así que una release (también con `-Pversion=…`) no necesita ningún paso manual.
- Sin clave no se firma, así que `./gradlew build` y `./gradlew publishToMavenLocal` no necesitan secretos.

Propiedades de Gradle (o variables de entorno `ORG_GRADLE_PROJECT_<nombre>`):

| Propiedad | La usa | Significado |
|---|---|---|
| `signingInMemoryKey` | firma | Clave secreta en ASCII armor (`gpg --armor --export-secret-keys <id>`) |
| `signingInMemoryKeyPassword` | firma | Su passphrase |
| `signingInMemoryKeyId` | firma | Opcional: id de una subclave de firma |
| `centralPortalUsername`, `centralPortalPassword` | `centralUpload` | User token del Central Portal |
| `r4c.scmRepository` | POM | `owner/repositorio` de GitHub, en `gradle.properties` |
| `r4c.developerId`, `r4c.developerName` | POM | Entrada de developer, en `gradle.properties` |

Guarda los secretos en `~/.gradle/gradle.properties` o en el entorno, nunca en el repositorio. Con el configuration cache activo, Gradle guarda los valores de las propiedades en su caché (cifrada) bajo `.gradle/`; usa `--no-configuration-cache` al firmar en una máquina compartida.

## Configuración inicial (una sola vez)

1. Crea una cuenta en [central.sonatype.com](https://central.sonatype.com).
2. Verifica el namespace `dev.resilience4cata`: en el portal, **Namespaces → Add namespace**; agrega la clave de verificación que muestra como registro DNS TXT en `resilience4cata.dev` y pulsa **Verify**.
3. Genera un user token (**View Account → Generate User Token**). Sus dos partes son `centralPortalUsername` y `centralPortalPassword`.
4. Crea una clave de firma y publica la parte pública en un keyserver que Central consulte (por ejemplo `keys.openpgp.org` o `keyserver.ubuntu.com`):

   ```bash
   gpg --quick-gen-key "resilience4cata releases <you@example.com>" rsa4096 sign 2y
   gpg --keyserver keys.openpgp.org --send-keys <key id>
   gpg --armor --export-secret-keys <key id>     # valor de signingInMemoryKey
   ```

5. Para el workflow de GitHub, crea el environment `production` (Settings → Environments; el job de release lo declara) y agrégale los secretos `SIGNING_KEY`, `SIGNING_KEY_PASSWORD` y, para subir desde CI, `CENTRAL_PORTAL_USERNAME` y `CENTRAL_PORTAL_PASSWORD`. Restringe el environment a los tags `v*` para que solo un tag de release pueda leerlos.
6. Pon en `gradle.properties` el repositorio real de GitHub en `r4c.scmRepository` (y las propiedades de developer).

## Pasos de una versión

1. Revisa los cambios de API desde la última release: `./gradlew apiCompatibility`, y lee los avisos y `*/build/reports/api-compatibility/api-changes.md`; todo cambio incompatible va en el changelog. Revisa también la regla del código generado (el código generado por el procesador `1.a` funciona sobre core `1.b` para todo `b >= a`): `./gradlew :examples:check -Pr4c.generatedBy=<última release>` compila los tests de `examples`, y el código generado a partir de ellos, contra el procesador, las anotaciones y los módulos de la última release descargados de Maven Central, y después los ejecuta sobre los módulos de este build. Un método que llama el código generado y que cambió de forma incompatible a nivel binario falla ahí con un `NoSuchMethodError`, aunque su código fuente siga compilando. CI lo ejecuta en cada cambio contra `r4c.apiBaseline` (`-Pr4c.generatedBy=baseline`, el job `generated-code` de `build.yml`), así que este paso solo lee su resultado. Las fuentes de los tests tienen que compilar contra esa release: un test que usa API añadida desde entonces va en `examples/generated-code-exclusions.txt`. Las demás promesas de la [página de compatibilidad](reference/compatibility.md#how-it-is-checked) las comprueban los `ContractTest` contra los archivos de `contract/`: cada línea quitada ahí desde la última release es un cambio incompatible. El workflow semanal `platforms` cubre Windows y los JDK más nuevos; macOS no es un paso de la release, porque producción corre en Linux (sigue disponible a mano, con *Include macOS*).
2. Fija la versión en `gradle.properties`: `version=0.1.0`. Haz commit (`release 0.1.0`) y el tag: `git tag v0.1.0`; luego sube el commit y el tag. `main` solo acepta cambios por pull requests cuyos checks pasaron (`build` en JDK 21 y 25, `generated code (last release)`, `alloc-gate`, `sonar`; el ruleset `default`, que además prohíbe los force pushes y borrar la rama); los administradores del repositorio lo saltan, y eso es lo que permite subir directamente los commits de release de los pasos 2 y 6.
3. Arma el bundle, de una de dos formas:
   - en CI: ejecuta el workflow **release** (`.github/workflows/release.yml`) sobre el tag `v0.1.0`. Primero corre el build completo con JDK 21 y 25 (el mismo workflow `build` del CI, sobre el commit del tag), y solo después compila, firma y verifica el bundle, corre `consumer/check.sh --staged` sobre sus archivos, guarda `central-bundle.zip` como artefacto del workflow y lo sube si están los secretos del token; o
   - en local: `./gradlew build centralBundle --no-configuration-cache` con las propiedades de firma definidas, y después `consumer/check.sh --staged`.
4. Sube el bundle, si CI no lo hizo: `./gradlew centralUpload -x centralBundle`, o en el portal **Publish Component** y elige `build/central-bundle.zip`.
5. En el portal, abre **Deployments**, espera el estado *Validated*, revisa los archivos y pulsa **Publish** (o **Drop** para descartarlo). Los artefactos llegan a Maven Central en unos 30 minutos.
6. Pasa a la siguiente versión de desarrollo: `version=0.2.0-SNAPSHOT`, commit.
7. Cuando la versión ya aparezca en Maven Central, actualiza la versión escrita en la documentación y en el `README.md` raíz (snippets de build del sitio, portadas, changelog): `grep -rn "0\.1\.0" README.md docs/en docs/es`. Fija también `r4c.apiBaseline=0.1.0` en `gradle.properties`, para que `apiCompatibility` y la comprobación del código generado comparen con la nueva release, y vacía `examples/generated-code-exclusions.txt`, cuyos tests ya compilan contra ella. Añade `config/src/test/resources/upgrade/0.1.0.properties`, un archivo de configuración que use todas las claves de la nueva release (copia el anterior y añade lo nuevo); `UpgradeTest` falla sin él, comprueba que la release de Maven Central lo lee, y desde entonces que todas las versiones posteriores lo leen igual. Nunca edites uno existente para que el test pase.
8. Crea el release de GitHub desde el tag, con la sección del changelog de la versión como notas (los enlaces relativos pasados a absolutos: `errors.md#r4c-apt-007` → `https://resilience4cata.dev/en/errors?id=r4c-apt-007`) y una línea de instalación: `gh release create v0.1.0 --verify-tag --title 0.1.0 --notes-file notes.md`. Un release candidate lleva `--prerelease --latest=false`; cuando los snippets de instalación lo muestren (paso 7), márcalo como *Latest* con `gh release edit v1.0.0-RC3 --prerelease=false --latest` (el *Latest* de GitHub no puede ser un prerelease), para que la página del repositorio muestre la versión que instala el sitio.
9. Publica las páginas de API en javadoc.io, que ya no detecta por sí solo las versiones nuevas de Maven Central: su `/latest`, su lista de versiones y su badge solo muestran versiones subidas a mano ([la respuesta de su mantenedor](https://github.com/maxcellent/javadoc.io/issues/252)). Para cada uno de los 13 módulos con páginas de API (`annotations`, `config`, `core`, `junit`, `micrometer`, `micronaut`, `micronaut4`, `opentelemetry`, `quarkus`, `reactor`, `spring`, `spring-boot3`, `testkit`), abre `https://javadoc.io/versions/dev.resilience4cata/resilience4cata-<módulo>`, pulsa **Sync from Maven**, selecciona la versión nueva y pulsa **Upload selected**. Está hecho cuando [la página del grupo](https://javadoc.io/doc/dev.resilience4cata), que abre el enlace *Javadoc* del sitio, muestra la versión nueva en todos los módulos.

Para revisar un bundle sin publicar nada, ármalo con una clave desechable y una versión de release:

```bash
gpg --quick-gen-key "throwaway <throwaway@example.invalid>" rsa3072 sign 1d
ORG_GRADLE_PROJECT_signingInMemoryKey="$(gpg --armor --export-secret-keys throwaway@example.invalid)" \
ORG_GRADLE_PROJECT_signingInMemoryKeyPassword=<passphrase> \
./gradlew centralBundle -Pversion=0.1.0 --no-configuration-cache
unzip -l build/central-bundle.zip
```
