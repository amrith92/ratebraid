# Indexed expiry implementation checks

The initial target is [the #46 integration on main](https://github.com/amrith92/ratebraid/commit/0edf9e1fd7cf7197e0fdad750e474f398af730ad).
Its Git tree is `266ef22bf600bded10649f0d4746cb14e4fe723f`.
The reviewed revision `29d39a67b02555e3dde7b74ad8594ee0a65ff783` has the
same tree. All 32 rebase steps were compared in order. The additional
proofs and regression tests here leave the runtime sources unchanged.

## What holds under the model

| Property | Bound and assumptions |
|---|---|
| Conservation | For one initially ready permit, each accepted transition records a deadline at least one period after its grant. Rejections leave logical debt unchanged. The grant at elapsed time t has at most floor(t / period) predecessors for positive period. |
| Atomic publication | The staged model relies on exclusive key ownership, a common clock, static grants and completion of the physical writes. A rejected composition debits no target. |
| Indexed lookup | An occupied prefix of n records needs at most 4 × ceil(n / 16) tag words. The maximum is 32 at 128 records. This excludes directory, exact-tier and fallback work. |
| Storage | A stripe has at most 32 × 8 × 16 = 4,096 indexed records. The per-policy ceiling is the smaller of the arena size and 262,144 for at most 64 stripes. Skew and partially occupied blocks lower usable capacity. |
| Deadline precision | Rounding a stored deadline forward adds at most ceil(3,906,249 / R) ns in isolation at positive allocated rate R in nano-permits per second. The one-minute case has enough surplus at the first eligible nanosecond. |
| Aliasing | Two distinct identities can share a bucket and tag. A safe decision using only that observation must deny both while one is live. There is no positive universal acceptance floor for arbitrary such probes. |

The bounds apply to abstract transitions. The lookup and storage
lemmas assume the Java directory geometry, exclusive assignment and
occupancy invariants. A found witness can cover a different key. Bank
fallback can also extend denials. Recovery and latency remain empirical.
See [the measured controls](../../benchmarks/analysis/indexed-expiry/).

## Repeatable checks

Run the normal [formal verification](../../.github/workflows/formal-verification.yml)
and the [regression suite](../../core/src/test/java/io/ratebraid/core/IndexedExpiryCertificateTest.java).

```sh
(cd formal/lean && lake env lean -DwarningAsError=true ../pool/SharedMemory.lean)
bash formal/pool/check.sh "$TLA2TOOLS_JAR"
./gradlew :core:test --tests '*IndexedExpiryCertificateTest' --tests '*FineOverflowTest'
```

The suite checks all occupied prefixes of every bucket, exact fractional
handoff from one owner to another, and an actual colliding fingerprint
pair. Two 200,000-step transaction histories cross signed clock wrap,
repeat targets, compare actual grants against independent earliest
times, and test a ready aggregate immediately after every rejection.
The histories detect unsafe grants and partial aggregate debits. They
do not exhaust thread schedules, arbitrary policies, all possible Java
states or failures during publication. A changed runtime, allocation
policy, clock or memory layout requires a fresh validation run.
