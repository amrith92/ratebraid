# Checkout gateway

Build from the current source tree (after 1.0.0) with Java 17 or 21.
See the [documentation site guide](../docs/REFERENCE_GATEWAY.md) for the admission and rollout concepts. The gateway is a local reference app. It accepts an empty POST at
`/checkout` and issues an empty POST to one operator-configured endpoint. Success requires HTTP 204.
The source is the socket peer. This example intentionally ignores forwarded headers and does not pass
credentials, client bodies, query strings or redirects downstream.

## Try it

Run `./gradlew :gateway:test` for a self-contained test with a real loopback backend, live HTTP requests,
faults and mode changes. To run the app with your own local 204 backend, start a fresh test deployment
from the repository root.

```bash
./gradlew :gateway:installDist
umask 077
state="$PWD/gateway-state"
mkdir "$state" || exit 1
printf 'SHADOW\n' >"$state/mode"
gateway/build/install/gateway/bin/gateway --gateway.state="$state" --gateway.generation=1 \
  --gateway.upstream=http://127.0.0.1:9000/work
```

From another terminal in the same directory, send a burst and inspect the counters.

```bash
state="$PWD/gateway-state"
for i in {1..12}; do curl -si -X POST http://127.0.0.1:8080/checkout; done
curl -s http://127.0.0.1:8080/metrics
printf 'ENFORCE\n' >"$state/next" && mv "$state/next" "$state/mode"
```

| Mode | Behavior |
| --- | --- |
| SHADOW | Debit the independent gate and count would-be denials. Forward requests even on quota denial. |
| ENFORCE | Retain that gate's history. Return 429 with rounded-up Retry-After on quota denial. |
| BYPASS | Skip the gate entirely. Use only for an explicit rollback to external protection. |
| Missing or invalid control | Return 503 until the control file is repaired. |

Replace the file atomically as shown. Polling runs every second. Check the observed mode at `/metrics`
before evaluating a change. In-flight requests keep their sampled mode. After bypass, warm up in shadow.
The gate does not account for bypass traffic. A lost owner or unavailable quota returns 503 in both
evaluating modes. No fallback owner is created. A failed downstream call consumes its grant and returns
502. The upstream has 32 slots, a one-second connect timeout and a two-second response-header timeout.

The limits in [limits.yaml](src/main/resources/limits.yaml) apply together. Each source has five attempts/s
and a burst of two. The route has 100/s and a burst of 25. At startup the first attempt establishes
a common empty epoch. A normal cold rejection is expected. Track completed work per second, downstream
failures, would-be rejections and actual rejections together. Metrics are cumulative and approximate
while requests are running. No per-client labels are exported.

## Ownership contract

`ConservedOwner` uses the fixed-point ledger and compiler elimination. Only the fenced admission method
is exposed. Every evaluation is covered by a read lock, and close waits for decisions before releasing
the member's OS lock. Drain downstream work separately. On restart keep the same persistent private
directory and use a strictly higher generation, including after failed activation. A corrupt or truncated
epoch record blocks activation. Stop and recover the last trusted generation under external exclusion.
Never delete or roll back the record to clear an error.

Use one trusted class loader and a Linux local filesystem with durable directory sync and file locking.
Keep all file descriptors for the epoch under the owner's control. Exclude hard links, file replacement
and shared network mounts. Preserve the member, policy, weights and directory across restarts.
State starts empty, discarding unused credit. Handing off one member does not change the shares of others.
An optional local lease uses a monotonic clock and a five-minute ceiling. Expiry during evaluation burns
any debit and closes admission. Close the owner to release the lock, then acquire a higher generation.
An external allocator must authenticate grants, exclude overlapping hosts, account for clock uncertainty
and fence old parents before repartitioning. This example allocates the whole budget to one process.

Keep the default loopback bind. Production rollout needs authenticated ingress, trusted proxy handling,
private metrics, stable identity mapping, downstream idempotency, durable fencing across hosts and
load tests against an application-specific completion SLO. Never run this whole-budget example once
per replica against the same global entitlement.
