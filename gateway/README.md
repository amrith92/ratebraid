# Checkout gateway

Build from this branch with Java 17 or 21. The gateway is a local reference app. It accepts an empty POST at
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

## Optional verified capacity

Only enable `--gateway.reserve-verified=true` where the servlet container already authenticates
a principal and maps the `CHECKOUT_VERIFIED` role. The example ships without a login mechanism.
The gate selects verified capacity only when both checks pass. All other requests are anonymous.
A client header cannot set the classification. The default remains the original shared route.

[The opt-in policy](src/main/resources/reserved.yaml) reserves 50/s for each class. Each gets
12 burst permits after rounding down. Both classes still consume the same source budget of
5/s with burst two. A busy anonymous source can still affect verified users behind the same
address. Spare capacity stays with its class. Without authenticated principals this setting
strands half the rate. Change policies only after draining and fencing the previous generation.

### Reusing unused refill

With verified reservation enabled, `--gateway.reclaim-refill=true` selects
[reclaimed.yaml](src/main/resources/reclaimed.yaml). When one class is full, its new refill
can reduce the other class’s outstanding debt. The donor keeps its complete stored burst.
For example, if verified requests use 40/s of their 50/s allocation and the bucket stays full
between requests, anonymous traffic can use the spare 10/s as well as its own 50/s.
The two class caps still sum to 24. There is no separate queue of unused credits.
A source must still have credit before any request succeeds.

This changes the meaning of each class rate to a reserved refill rate. Use fixed reservations
when each class must also obey its own hard ceiling. Reclamation requires a common static
fixed-point owner, two positive whole-number effective rates, at least one local permit per
class and one aggregate-only partition in the compiled plan. It is incompatible with dynamic
grants or worker escrow. A reclaiming deployment must keep using the fenced compiled path.
Use a higher, drained generation when changing modes.

## Reproduce the local comparison

Run on Linux with Java 21, Python 3 and loopback addressing. The test-only server creates a
temporary owner directory, runs the checkout controller against a real local HTTP 204 backend,
and uses synthetic principals for one cohort. No request header or runtime switch selects the
algorithm. Competitor libraries and the fixture filter are confined to the test classpath.

```bash
./gradlew :gateway:gatewayTrial
python3 gateway/report.py gateway/build/trial
```

Eight synthetic verified peers each offer 5/s. Sixteen anonymous peers each offer 25/s.
All engines receive the same seeded arrival times within a block. Each peer uses one connection
and retains its original deadlines if it falls behind. The report reconciles every response and
upstream completion. Five blocks share a JVM. Each case runs for five seconds, discarding the first
second for traffic metrics. Reported values are medians across blocks. Goodput counts completed
verified requests per scheduled second, total includes anonymous completions, Jain fairness and
minimum count cover all eight verified peers. Latencies start at scheduled arrival. The two p99s
cover verified successes and all verified replies. Send lateness measures generator lag.
Allocation covers just the policy call on the request thread over all five seconds.

The three `reference` cases use the actual fenced source and route policies.
The `reference-reclaim` case additionally shares clipped refill. The other cases
isolate a 100/s route with burst ten, or two independent 50/s buckets with burst five.
Their shared implementation of class selection isolates the effect of reserving capacity.
Resilience4j refreshes every 100 ms. Its phase and burst behavior differ from continuous refill.
All classes are synthetic. The test makes no inference about legitimate anonymous traffic.
