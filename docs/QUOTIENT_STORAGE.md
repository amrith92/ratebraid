# Exact quotient storage

Use `bindQuotient` before the first lookup of a new, static, full-start
policy with one locally allocated burst permit. Other policies keep their
existing storage. This binding requires staged admission. Leases, empty
start, conversion of live state and observation sketches for this key are
unsupported. A zero sketch estimate conveys no eligibility information.

```java
var limiter = RatebraidLimiter.builder()
        .withPolicies(List.of()).withSketch(4, 512)
        .withShardCapacity(16384).withSegmentedExactMemory(1024, 1024, 64)
        .withStagedAdmission(2, 1200).build();
var policy = new LimitPolicy("account", 1.0 / 64, 1, 60);
var account = limiter.bindQuotient(policy, 1_224_189, 0);
var service = limiter.bindPinned(new LimitPolicy("root", 10_000_000, 2_000_000, 60), 1);
var batch = limiter.newBatch(); // one reusable batch per caller
batch.add(account, accountId);
batch.add(service, 1);
long retryNanos = batch.checkNanos(System.nanoTime());
```

The last argument to `bindQuotient` is the clock grid in nanoseconds.
Use zero with a free-running monotonic clock. This may cost an extra
four bytes per position. The maximum interval is 16,000 times
Integer.MAX_VALUE nanoseconds. Choose a positive grid only when the
whole application already supplies aligned timestamps, including the
root. An otherwise eligible off-grid write returns a positive retry.
The grid must divide the permit interval into at most 16,000 ticks.
Keep clock differences within the signed long range.

## Placement and publication

A reversible permutation selects the stripe. Divide the remaining bits by
the stripe's prime capacity. The position, quotient and displacement
number uniquely identify the original key. A page of 256 slots shares a
time origin. Expired entries keep search markers so displaced live keys
remain reachable. The requested slot count is divided across stripes and
rounded down to a prime per stripe. The probe bound depends on spare
bits and is capped at 128 for grid storage and 32 for arbitrary time.
A key can be refused despite space elsewhere. No live debt is evicted.

A batch reserves separate slots for distinct keys and checks the root
after the keyed ledgers. If the root has advanced, the keys are checked
again at the common time. A failed placement or root check leaves the
earned budgets unspent. The generic path also handles alternatives.
A later key cannot depend on an empty position being filled by an
alternative which may never publish. A positive retry gives a backoff
interval without guaranteeing future space. State is process-local and
is lost on restart.

## Validation

Run the Java tests and the small models from the checkout root with
the Gradle wrapper, Python 3 and either Z3 or libz3 installed.
The first model writes its SMT queries next to the script. To avoid
writing generated queries into the checkout, run a temporary copy.

```sh
./gradlew :core:test --tests io.ratebraid.core.QuotientLedgerTest
tmp=$(mktemp -d)
cp formal/quotient/*.py "$tmp/"
python3 "$tmp/check.py"
python3 "$tmp/interleave.py"
python3 "$tmp/placements.py"
python3 "$tmp/alternatives.py"
```

The checks cover arithmetic, bit packing, staged schedules and finite
stripes with distinct keys, expiry, reservations and alternatives.
They include broken controls which must produce counterexamples.
The models assume exclusive access and uninterrupted publication.
They do not certify all Java executions or crash recovery.

## Shared VM measurements

The 64-second burst-one trace offered 8,000 new accounts per 4 ms of
virtual time, renewed them at exactly 64 seconds and replaced them at
128 seconds. The service root was nonbinding. Service percentages
use every eligible offer, including previously refused keys.

| Grid of 4 ms | State bytes | Initial and due service | Replacement service | Due p99 µs | Replacement p99 µs |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1M | 9,888,872 | 99.9951% | 99.8631% | 1.282 | 3.307 |
| 10M | 99,881,064 | 100% | 100% | 1.213 | 35.587 |
| 100M | 962,136,680 | 100% | 100% | 2.855 | 81.383 |

At 100M, grid replacement p99.9 reached 1.196 ms. The arbitrary-time
layout served only 79,962,949 of the first 100M under the same
962,243,032-byte ceiling, including 41,690 of the last 10M. Both
layouts renewed every previous winner. Their probe caps also differ.
The ceiling covers reachable limiter state, including the root and
batch. It excludes the driver, verification data and JVM overhead.
These are single-caller measurements with overlapping runs on a
shared VM. They are unsuitable for a latency guarantee.
