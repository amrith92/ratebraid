# Reference checkout gateway (source build)

This source-tree Spring Boot application demonstrates how
admission, ownership and successful downstream work fit together. It is
separate from the [published Spring Boot starter](SPRING_BOOT.md); it is a
local reference application, not a production ingress proxy.

## What it protects

A POST to `/checkout` checks two independent budgets before calling a
configured downstream endpoint. The route has 100 permits/s and burst 25;
each socket source has 5/s and burst 2. The request either pays both budgets
or neither. The example uses one whole-budget, fenced owner with empty-start
refill. It deliberately ignores forwarded IP headers. Only an empty POST
goes downstream; no client payload, credentials, query strings or redirects
are forwarded. The downstream must return HTTP 204.

There are 32 separate downstream concurrency slots, a one-second connect
timeout and a two-second response-header timeout. An admission is spent even
if downstream work subsequently fails.

## Run it locally

Check out a reviewed [release or source revision](https://github.com/amrith92/ratebraid/releases), then run the self-contained
integration test:

```sh
./gradlew :gateway:test
```

The test starts a loopback HTTP backend and gateway, checks real POSTs,
ignored forwarding headers, observed and enforced quota denials, invalid
control, bypass, downstream failures and an inactive owner.

To try the gateway with your own loopback backend returning 204 at
`http://127.0.0.1:9000/work`, from the repository root:

```sh
./gradlew :gateway:installDist
umask 077
state="$PWD/gateway-state"
mkdir "$state" || exit 1  # fresh directory for this new test member only
printf 'SHADOW\n' >"$state/mode"
gateway/build/install/gateway/bin/gateway --gateway.state="$state" \
  --gateway.generation=1 --gateway.upstream=http://127.0.0.1:9000/work
```

From a second terminal:

```sh
state="$PWD/gateway-state"
for i in {1..12}; do curl -si -X POST http://127.0.0.1:8080/checkout; done
curl -s http://127.0.0.1:8080/metrics
printf 'ENFORCE\n' >"$state/next" && mv "$state/next" "$state/mode"
```

Wait for the mode displayed at `/metrics` to change (the app polls every
second) and repeat the burst. The owner starts empty, so a cold denial is
expected before its first permit is earned.

## Rollout without resetting admission history

| Mode | Effect |
| --- | --- |
| SHADOW | Evaluate the gate and debit allowed requests. Record would-be quota denials, but forward even when quota denies. |
| ENFORCE | Keep the same gate and history. Return HTTP 429 with rounded-up Retry-After when quota denies. |
| BYPASS | Skip the gate entirely. Use only when protected by a separate external control. Bypass traffic is not accounted for. |
| Missing/invalid control | Return HTTP 503 rather than bypassing. |

Replace the control file atomically as shown. In-flight requests keep their
sampled mode. Shadow and enforce both return 503 when no finite retry is
available or the owner is unavailable; they never construct another gate.
A failed upstream call returns 502 and does not refund an admitted permit.
After deliberate bypass, warm up in shadow before enabling enforcement.

## Observe actual work

The `/metrics` endpoint reports approximate cumulative counters while work
runs: offered, wouldReject, rejected, bypassed, unavailable,
downstreamFailures, completed, admissionNanos, active and mode. Compare
completed work per second and downstream failure rate alongside admission
denials; the cumulative admission-time counter is not a p99 latency. No
per-client labels are exported.

A real deployment needs authenticated ingress, trusted proxy handling, stable
identity mapping, private metrics, downstream idempotency, external fencing
across hosts and application-specific load testing. Keep the example bound to
loopback. Never run the whole-budget example once per replica against a
shared entitlement. For restarts, keep the persistent private directory and
use a strictly higher generation after closing the old owner; do not delete
its generation record. See [ownership constraints](SOURCE_BUILD.md#one-live-owner-for-a-fixed-share)
and [production operations](PRODUCTION_GUIDE.md).

The [gateway source and detailed repository runbook](https://github.com/amrith92/ratebraid/tree/6109f5df62cce5ccc3133e713e0e095b6145f75f/gateway)
and [Java 17/21 build](https://github.com/amrith92/ratebraid/actions/runs/50745909882) provide the implementation
and test evidence.
