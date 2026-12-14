# Security policy

## Supported versions

| Version | Supported |
|---|---|
| 1.x, latest minor | yes: security fixes, released as a patch of the latest minor |
| older 1.x minors | upgrade to the latest minor; it stays compatible ([compatibility](https://resilience4cata.dev/en/reference/compatibility)) |
| 1.x once 2.0.0 is out | yes, on the latest 1.x minor, for 12 months after 2.0.0 |
| 0.x | no: upgrade to 1.x |

Bug fixes, supported Java and framework versions, and what to expect when you ask for help:
[support policy](https://resilience4cata.dev/en/reference/support).

## Reporting a vulnerability

Please report it privately, not in a public issue: on GitHub, open the repository's **Security** tab and choose
**Report a vulnerability** (private vulnerability reporting). Include the affected version, what an attacker can
do, and a way to reproduce it if you have one.

The maintainer aims to answer within seven days. Once a fix is ready, it is released and the report is published as a
GitHub security advisory, crediting you unless you prefer otherwise.

## Scope

resilience4cata runs inside your application and opens no network port of its own. Reports are welcome in
particular for:

- the Spring Boot and Micronaut endpoints and the Quarkus Dev UI, which expose policy state (read-only);
- the event history endpoints (`resilience4cataevents`, from 1.4.0), off unless you set a buffer size and expose
  them: they show each failure's class and message, and an exception message can carry data from the call, so
  expose them only where you would expose the actuator's other sensitive endpoints;
- the manifest the processor writes with `-Ar4c.manifest=true`, which lists the protected methods inside your jar;
- external configuration (`resilience4cata-config`): sources, profiles and the values it accepts;
- the annotation processor, which runs in your build and generates code from your sources.
