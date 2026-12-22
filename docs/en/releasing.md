# Releasing

How resilience4cata is published to Maven Central. Everything uses Gradle's own `maven-publish` and `signing` plugins; there is no third-party publishing plugin.

## What is published

| artifactId | Contents |
|---|---|
| `resilience4cata-annotations` | jar, sources, Javadoc, POM, Gradle module metadata |
| `resilience4cata-core` | same; depends on `org.jspecify:jspecify` (`compile` scope) |
| `resilience4cata-processor` | same; depends on `resilience4cata-annotations` (`runtime` scope, for the processor path) |
| `resilience4cata-config` | same; depends on `resilience4cata-core` (`compile`) |
| `resilience4cata-micrometer` | same; depends on `resilience4cata-core` and `io.micrometer:micrometer-core` (`compile`) |
| `resilience4cata-testkit` | same; depends on `resilience4cata-core` (`compile`) |
| `resilience4cata-opentelemetry` | same; depends on `resilience4cata-core` and `io.opentelemetry:opentelemetry-api` (`compile`, the oldest supported version, 1.62.0) |
| `resilience4cata-reactor` | same; depends on `resilience4cata-core` and `io.projectreactor:reactor-core` (`compile`, the oldest supported version, 3.6.0) |
| `resilience4cata-junit` | same; depends on `resilience4cata-testkit` and `org.junit.jupiter:junit-jupiter-api` 5.10.5 (`compile`) |
| `resilience4cata-spring` | same; depends on `resilience4cata-core`, `resilience4cata-config` and `org.springframework.boot:spring-boot-autoconfigure` (`compile`, the oldest supported version, 4.1.0) |
| `resilience4cata-spring-boot3` | same, built from the sources of `resilience4cata-spring` for Spring Boot 3.5; depends on `resilience4cata-core`, `resilience4cata-config` and `org.springframework.boot:spring-boot-autoconfigure` (`compile`, the oldest supported version, 3.5.0) |
| `resilience4cata-micronaut` | same; depends on `resilience4cata-core`, `resilience4cata-config` and `io.micronaut:micronaut-inject` (`compile`, the oldest supported version, 5.2.0) |
| `resilience4cata-micronaut4` | same, built from the sources of `resilience4cata-micronaut` for Micronaut 4.10 and Java 21; depends on `resilience4cata-core`, `resilience4cata-config` and `io.micronaut:micronaut-inject` (`compile`, 4.10.7, the one of the oldest supported platform, 4.10.0) |
| `resilience4cata-quarkus` | same, the runtime part of the Quarkus extension; depends on `resilience4cata-core`, `resilience4cata-config` and `io.quarkus:quarkus-arc` (`compile`, the oldest supported version, 3.40.1) |
| `resilience4cata-quarkus-deployment` | same, the build-time part of the Quarkus extension; depends on `resilience4cata-quarkus` and `io.quarkus:quarkus-arc-deployment` (`compile`, 3.40.1) |
| `resilience4cata-all` | jar (only `module-info`), sources, a Javadoc jar with a README (javadoc refuses a module without packages), POM, module metadata; depends on `core`, `annotations` and `config` (`compile`) |
| `resilience4cata-bom` | POM and module metadata only: constraints on every module above, at the same version |

groupId `dev.resilience4cata`. Every jar carries `LICENSE` and `NOTICE` (Apache-2.0) in `META-INF`, and archives are reproducible (no file timestamps, fixed order). `examples`, `benchmark` and `stress` are not published.

## How the build is organized

- **`r4c.publish`** (`conventions/.../PublishConventionPlugin.java`), applied by each published module: one `mavenJava` publication with the POM fields Central requires (name, description from the module's `description`, url, license, developer, scm, issue tracker), signing, and a `centralStaging` file repository at `build/central-staging`.
- **`r4c.central`** (`CentralConventionPlugin.java`), applied by the root `build.gradle`:
  - `centralBundle` deletes `build/central-staging`, publishes every module into it, checks it and zips it into `build/central-bundle.zip`. The check fails on a `-SNAPSHOT` version, a missing module, a missing sources or Javadoc jar, or any file without its `.asc` signature and `.md5`/`.sha1` checksums. Only the release version's files go in (no `maven-metadata.xml`), and without the `.sha256`/`.sha512` checksums Gradle also writes: Central does not require them, and every file of the bundle counts against the Central Portal's monthly file quota (1,000 files on the free plan; a release of every module is about 330 files (328 for 1.4.0, 17 modules)).
  - `centralUpload` posts the zip to the Central Portal Publisher API (`POST /api/v1/publisher/upload`, `publishingType=USER_MANAGED`). Nothing depends on it, so `build` never uploads, and it fails without a token. A `USER_MANAGED` deployment is validated by Central and then waits in the portal until someone presses **Publish**.
- **`apiCompatibility`** (`ApiCompatibilityTask.java`, added by `r4c.publish` and run by `check`, so by `build` and CI): japicmp compares each published module's jar with the same artifact at `r4c.apiBaseline` (in `gradle.properties`: the last release) from Maven Central, public and protected members, binary and source compatibility. The API is the packages the module exports in `module-info.java`, or `r4cApi.packages` in its build file for a module without one (`micronaut`, `quarkus:runtime`); a module that exports none (`processor`, `quarkus:deployment`) is skipped, and so is a module with no baseline (new since the last release, or offline). Classes and members annotated `@Internal` (public only for another module of this project or the `ServiceLoader`) or `@Experimental` (not settled yet) are left out. Against a baseline that predates those annotations (0.11.0) they show as removed; from a baseline that has them, they are left out on both sides. The report is `<module>/build/reports/api-compatibility/api-changes.md`. Before 1.0 an incompatible change is a warning; from 1.0 it fails the build unless the major version changes. japicmp runs through Gradle's Worker API, so it adds no Gradle plugin.
- **`consumer/check.sh`** (workflow `consumer`, on PRs and pushes to `main` that touch build files, `module-info.java`, resources or the processor): installs resilience4cata as a user does, from the published files, which the build's own tests never read (they use project dependencies). It publishes every module to `build/central-staging` (`--staged` checks what is already there), checks that the BOM lists exactly the published artifacts, then builds and runs a small application (`consumer/app`: an annotated interface and class, an async method, `resilience4cata.properties`) with `-Xlint:all -Werror`, with Gradle on the class path and as a named module (`consumer/gradle`) and with Maven on the class path (`consumer/maven`, own local repository in `build/consumer/m2`), and resolves every artifact of the BOM with its dependencies with both tools. Mutation-checked: `config` as an `implementation` dependency of `all`, `all`'s `module-info` without `config`, a module left out of the BOM.
- `opentelemetry` reports its version as the OpenTelemetry instrumentation scope version: `processResources` writes the build's `version` into `dev/resilience4cata/opentelemetry/version.properties`, so a release (including `-Pversion=…`) needs no manual step.
- Signing is skipped when no key is set, so `./gradlew build` and `./gradlew publishToMavenLocal` need no secrets.

Gradle properties (or `ORG_GRADLE_PROJECT_<name>` environment variables):

| Property | Used by | Meaning |
|---|---|---|
| `signingInMemoryKey` | signing | ASCII-armored secret key (`gpg --armor --export-secret-keys <id>`) |
| `signingInMemoryKeyPassword` | signing | Its passphrase |
| `signingInMemoryKeyId` | signing | Optional: a signing subkey's id |
| `centralPortalUsername`, `centralPortalPassword` | `centralUpload` | Central Portal user token |
| `r4c.scmRepository` | POM | GitHub `owner/repository`, in `gradle.properties` |
| `r4c.developerId`, `r4c.developerName` | POM | Developer entry, in `gradle.properties` |

Keep secrets in `~/.gradle/gradle.properties` or the environment, never in the repository. With the configuration cache on, Gradle stores property values in its (encrypted) cache under `.gradle/`; pass `--no-configuration-cache` when signing on a shared machine.

## One-time setup

1. Create an account at [central.sonatype.com](https://central.sonatype.com).
2. Verify the namespace `dev.resilience4cata`: in the portal, **Namespaces → Add namespace**, then add the verification key it shows as a DNS TXT record on `resilience4cata.dev` and press **Verify**.
3. Generate a user token (**View Account → Generate User Token**). Its two parts are `centralPortalUsername` and `centralPortalPassword`.
4. Create a signing key and publish the public part to a keyserver Central checks (for example `keys.openpgp.org` or `keyserver.ubuntu.com`):

   ```bash
   gpg --quick-gen-key "resilience4cata releases <you@example.com>" rsa4096 sign 2y
   gpg --keyserver keys.openpgp.org --send-keys <key id>
   gpg --armor --export-secret-keys <key id>     # value of signingInMemoryKey
   ```

5. For the GitHub workflow, create the environment `production` (Settings → Environments; the release job declares it) and add to it the secrets `SIGNING_KEY`, `SIGNING_KEY_PASSWORD`, and, to upload from CI, `CENTRAL_PORTAL_USERNAME` and `CENTRAL_PORTAL_PASSWORD`. Restrict the environment to `v*` tags so only a release tag can read them.
6. Set `r4c.scmRepository` (and the developer properties) in `gradle.properties` to the real GitHub repository.

## Release steps

1. Check the API changes since the last release: `./gradlew apiCompatibility`, then read the warnings and `*/build/reports/api-compatibility/api-changes.md`; every incompatible change goes in the changelog. Check the generated-code rule too (code generated by processor `1.a` runs on core `1.b` for every `b >= a`): `./gradlew :examples:check -Pr4c.generatedBy=<last release>` compiles the tests of `examples`, and the code generated from them, against the last release's processor, annotations and modules from Maven Central, then runs them on this build's modules. A method that generated code calls and that changed in a binary-incompatible way fails there with a `NoSuchMethodError`, even when its source still compiles. CI runs it on every change against `r4c.apiBaseline` (`-Pr4c.generatedBy=baseline`, the `generated-code` job of `build.yml`), so this step only reads its result. The test sources must compile against that release: a test that uses API added since goes in `examples/generated-code-exclusions.txt`. The other promises of the [compatibility page](reference/compatibility.md#how-it-is-checked) are checked by the `ContractTest`s against the files of `contract/`: every line removed there since the last release is an incompatible change. The weekly `platforms` workflow covers Windows and the newest JDKs; macOS is not a release step, since production runs on Linux (it stays available by hand, with *Include macOS*).
2. Set the release version in `gradle.properties`: `version=0.1.0`. Commit (`release 0.1.0`) and tag: `git tag v0.1.0`, then push the commit and the tag. `main` takes changes only through pull requests whose checks passed (`build` on JDK 21 and 25, `generated code (last release)`, `alloc-gate`, `sonar`; the ruleset `default`, which also forbids force pushes and deleting the branch); repository administrators bypass it, which is what lets the release commits of steps 2 and 6 be pushed directly.
3. Build the bundle, either:
   - in CI: run the **release** workflow (`.github/workflows/release.yml`) on tag `v0.1.0`. It first runs the whole build on JDK 21 and 25 (the same `build` workflow as CI, on the tagged commit), and only then builds, signs and checks the bundle, runs `consumer/check.sh --staged` on its files, archives `central-bundle.zip` as a workflow artifact, and uploads it if the token secrets are set; or
   - locally: `./gradlew build centralBundle --no-configuration-cache` with the signing properties set, then `consumer/check.sh --staged`.
4. Upload, if CI did not: `./gradlew centralUpload -x centralBundle`, or in the portal **Publish Component**, choose `build/central-bundle.zip`.
5. In the portal, open **Deployments**, wait for *Validated*, review the files, then press **Publish** (or **Drop** to discard it). Artifacts reach Maven Central within about 30 minutes.
6. Bump to the next development version: `version=0.2.0-SNAPSHOT`, commit.
7. Once the release is visible on Maven Central, update the version written in the docs and the root `README.md` (build snippets on the site, landing pages, changelog): `grep -rn "0\.1\.0" README.md docs/en docs/es`. Set `r4c.apiBaseline=0.1.0` in `gradle.properties` too, so `apiCompatibility` and the generated-code check compare with the new release, and empty `examples/generated-code-exclusions.txt`, whose tests now compile against it. Add `config/src/test/resources/upgrade/0.1.0.properties`, a configuration file that uses every key of the new release (copy the previous one and add what is new); `UpgradeTest` fails without it, checks that the release from Maven Central reads it, and from then on that every later version reads it the same way. Never edit an existing one to make the test pass.
8. Create the GitHub release from the tag, with the version's changelog section as notes (relative links made absolute: `errors.md#r4c-apt-007` → `https://resilience4cata.dev/en/errors?id=r4c-apt-007`) and an install line: `gh release create v0.1.0 --verify-tag --title 0.1.0 --notes-file notes.md`. A release candidate gets `--prerelease --latest=false`; once the install snippets show it (step 7), mark it *Latest* with `gh release edit v1.0.0-RC3 --prerelease=false --latest` (GitHub's *Latest* cannot be a prerelease), so the repository page shows the version the site installs.
9. Publish the API pages on javadoc.io, which no longer picks up new Maven Central versions by itself: its `/latest`, version list and badge show only versions uploaded by hand ([its maintainer's answer](https://github.com/maxcellent/javadoc.io/issues/252)). For each of the 13 modules with API pages (`annotations`, `config`, `core`, `junit`, `micrometer`, `micronaut`, `micronaut4`, `opentelemetry`, `quarkus`, `reactor`, `spring`, `spring-boot3`, `testkit`), open `https://javadoc.io/versions/dev.resilience4cata/resilience4cata-<module>`, press **Sync from Maven**, select the new version and press **Upload selected**. Done when [the group page](https://javadoc.io/doc/dev.resilience4cata), which the site's *Javadoc* link opens, shows the new version for every module.

To check a bundle without releasing anything, build it with a throwaway key and a release version:

```bash
gpg --quick-gen-key "throwaway <throwaway@example.invalid>" rsa3072 sign 1d
ORG_GRADLE_PROJECT_signingInMemoryKey="$(gpg --armor --export-secret-keys throwaway@example.invalid)" \
ORG_GRADLE_PROJECT_signingInMemoryKeyPassword=<passphrase> \
./gradlew centralBundle -Pversion=0.1.0 --no-configuration-cache
unzip -l build/central-bundle.zip
```
