# Getting started

Ratebraid is a Java 17+ composable admission-control engine. It decides
whether work may start within every applicable rate and burst budget. In this guide, we protect a checkout API with three limits: one
for the entire service, one for each account, and one for each source IP.
The goal is one safe, atomic admission decision, even if the service has only
a modest number of accounts.

Create one long-lived Ratebraid instance (a **gate**) for each independent
quota owner, then check each request before the expensive work begins.
Ratebraid runs inside your application; you do not need a separate rate-limit
server or remote store.

New to rates, bursts or budgets? Start with [concepts](CONCEPTS.md). For other
scenarios, see the [use cases](USE_CASES.md).

## 1. Install

This guide targets Ratebraid 1.1.0. Use Java 17 or newer. Check [Maven Central](https://central.sonatype.com/artifact/io.github.amrith92/ratebraid-api/1.1.0) or [GitHub releases](https://github.com/amrith92/ratebraid/releases) for availability.

Gradle consumer (`build.gradle`):

```groovy
repositories {
    mavenCentral()
}
dependencies {
    implementation 'io.github.amrith92:ratebraid-api:1.1.0'
    // Optional; not needed for plain Ratebraid:
    implementation 'io.github.amrith92:ratebraid-resilience4j:1.1.0'
}
```

Maven consumer:

```xml
<dependency>
  <groupId>io.github.amrith92</groupId>
  <artifactId>ratebraid-api</artifactId>
  <version>1.1.0</version>
</dependency>
```

The API artifact resolves core transitively. For Spring Boot, see the
[optional starter](SPRING_BOOT.md). Use a dependency manager to resolve the
runtime dependencies; the library JARs are not standalone executables.

### Build from source (development)

Use a full JDK and the Gradle wrapper from a pinned commit or release tag:

```sh
./gradlew build
```

For testing local changes against a consuming application, follow the
[local publication instructions](RELEASING.md#local-verification). Local
development coordinates are distinct from immutable releases. For the opt-in
modes in 1.1.0, use the [advanced admission guide](SOURCE_BUILD.md). Add
`mavenLocal()` to the development consumer only, and use the same
`releaseVersion` across all locally published modules.

## 2. Declare independent limits

Suppose checkout can safely start 500 requests/s, each account should be
limited to 5/s, and each source IP to 25/s. Each rate has its own burst:
the number of permits that can accumulate when idle.

| Budget | Rate/s | Burst |
| --- | ---: | ---: |
| All checkout traffic | 500 | 100 |
| Each account | 5 | 10 |
| Each source IP | 25 | 50 |

`match` selects checkout requests; `keyBy` selects who shares each budget.
Save as `limits.yaml` (illustrative values):

```yaml
policies:
  - id: checkout-global
    limitPerSecond: 500
    burst: 100
    match: {route: '/checkout'}
    keyBy: [policy]
  - id: checkout-account
    limitPerSecond: 5
    burst: 10
    match: {route: '/checkout'}
    keyBy: ['attribute:account']
  - id: checkout-source
    limitPerSecond: 25
    burst: 50
    match: {route: '/checkout'}
    keyBy: [ip]
```

If an account sends another request after using all its permits, that request
is denied. The shared checkout budget and the source's budget are not charged.
Every applicable budget must have a permit for the request to start. Unmatched routes **allow** by design;
configure critical routes explicitly and test coverage of your routing table.
For path templates use a canonical route value agreed with the application.

## 3. Integrate

The request context supplies the path, a source IP resolved through your trusted
network boundary, and the account ID obtained from authentication. Pass these
values to the gate once before checkout work starts.

```java
import io.ratebraid.api.Ratebraid;
import java.nio.file.Path;
import java.util.Map;

record Request(String ip, String route, Map<String, String> attributes)
        implements Ratebraid.RequestContext {}

final class Admission {
    private final Ratebraid gate = Ratebraid.builder()
            .withConfig(Path.of("limits.yaml"))
            .build();

    long retryNanos(String verifiedIp, String verifiedAccount) {
        return gate.checkNanos(new Request(verifiedIp, "/checkout",
                Map.of("account", verifiedAccount)));
    }
}
```

In your HTTP adapter, call the check **once**. Zero means admitted; invoke upstream
work only then. A positive delay means denied; return HTTP 429 and a whole-second
`Retry-After` (round up, not down). Alternatively use `gate.check(context)` once
and read `result.retryAfter().seconds()`. For `Long.MAX_VALUE` or a disabled policy,
the delay is not an actionable reservation: avoid automatic retries and choose an
application-specific response budget.

Never expose an authenticated private account ID, secret, or raw key in rejection
messages or high-cardinality metrics. Do not generate a new gate per request.

## 4. Run the examples

```sh
./gradlew :examples:run --args=resilience4j
./gradlew :examples:run --args=server
curl -i http://127.0.0.1:8080/checkout
curl -i http://127.0.0.1:8080/checkout
```

The Resilience4j example should admit accounts a and b once each and deny
the second a and subsequent c. The HTTP server demo binds loopback, uses a
very small default one-per-second limit and returns 429 under immediate repeated
requests. It is a local demonstration, not a hardened public ingress.

## 5. Choose deployment mode

- **One JVM:** default standalone gate. Initial tokens are available on first contact.
- **Several JVMs with a shared cap:** give each live member an immutable portion of
  the global budget and start empty. No runtime service is needed.
- **Existing authenticated quota allocator:** optionally enable expiring leases
  within each member's preassigned hard ceiling.

Continue with [policy reference](POLICY_REFERENCE.md), [production operations](PRODUCTION_GUIDE.md),
[Resilience4j integration](RESILIENCE4J.md), and [tuning](TUNING_GUIDE.md).

To try a complete HTTP boundary from the current source tree, run
`./gradlew :gateway:test` and follow the [reference checkout gateway](REFERENCE_GATEWAY.md).
It demonstrates shadow evaluation, enforced 429s, downstream completion and
unavailable-owner handling, rather than requiring changes to the released starter.
