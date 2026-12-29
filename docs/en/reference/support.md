# Support

Which versions get fixes, what resilience4cata runs on, and what to expect when you ask for help. What a version
keeps from the previous one is on [Compatibility](compatibility.md); how to report a vulnerability is in the
[security policy](https://github.com/fabiangftech/resilience4cata/blob/main/SECURITY.md).

## Versions that get fixes :id=versions

| Version | Bug fixes | Security fixes |
|---|---|---|
| The latest 1.x minor | Yes, released as a patch of that minor | Yes, released as a patch of that minor |
| Older 1.x minors | No: upgrade to the latest minor | No: upgrade to the latest minor |
| 1.x once 2.0.0 is out | No | Yes, on the latest 1.x minor, for 12 months after 2.0.0 |
| 0.x | No: upgrade to 1.x | No: upgrade to 1.x |

Upgrading within 1.x is meant to need no change on your side: the API, the generated code, the configuration keys, the
metrics and the error codes stay compatible, and CI checks every change against the last release
([how it is checked](compatibility.md#how-it-is-checked)). That is why a fix goes only to the latest minor.

There is no date for 2.0.0. When there is one, the [changelog](../changelog.md) and this page will say when the
12 months end.

## Java and platforms :id=platforms

- **Java 21 or newer**, to compile and to run. Every module is built with `--release 21`, except
  `resilience4cata-micronaut`, which needs Java 25 like Micronaut 5.
- **Tested on every change:** Java 21 and 25 on Linux, and GraalVM native images of plain Java, Spring Boot and
  Micronaut applications.
- **Tested weekly:** the latest Java release and the next one's early-access build, and Windows. A failure on an
  early-access build is reported, not fixed in a hurry: the build may still change.
- **macOS is not tested on a schedule**, nor before a release: the library is meant to run on Linux in production.
  The weekly run can include macOS when started by hand.
- A bug that only shows on a newer Java release is a bug like any other, fixed in the latest minor.

## Frameworks :id=frameworks

| Integration | Oldest supported release |
|---|---|
| `resilience4cata-spring` | Spring Boot 4.1 |
| `resilience4cata-spring-boot3` | Spring Boot 3.5 |
| `resilience4cata-micronaut` | Micronaut 5.2, on Java 25 |
| `resilience4cata-micronaut4` | Micronaut 4.10, on Java 21 |
| `resilience4cata-quarkus` | Quarkus 3.40, Quarkus 4 included |

Each integration is tested on its oldest supported release and on the latest one of its line. A module for an older
line of a framework gets every release while that framework still fixes the line; when it stops, the module may stop
being published, announced a minor version ahead ([framework versions](compatibility.md#framework-versions)).

## Asking for help :id=help

resilience4cata has one maintainer. Questions and bugs are answered on a best-effort basis, with no deadline;
vulnerabilities get an answer within seven days.

- **Questions and ideas:** [GitHub Discussions](https://github.com/fabiangftech/resilience4cata/discussions).
- **Bugs:** an [issue](https://github.com/fabiangftech/resilience4cata/issues) with the `R4C-…` code if there is
  one, the annotation or configuration involved, and the versions of Java, resilience4cata and the framework. A
  failing test, or a few lines that reproduce it, gets it fixed fastest.
- **Vulnerabilities:** a
  [private vulnerability report](https://github.com/fabiangftech/resilience4cata/security/advisories/new), never a
  public issue ([security policy](https://github.com/fabiangftech/resilience4cata/blob/main/SECURITY.md)).

If your company relies on resilience4cata, [GitHub Sponsors](https://github.com/sponsors/fabiangftech) pays for the
time this takes.
