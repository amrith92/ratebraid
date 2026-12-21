# Exact-first lifecycle hybrid: conservation obligations

Opt in via `RatebraidLimiter.builder().withLifecycleAwareLedger()`.
This experimental static fixed-point mode keeps the existing transaction
lock protocol and existing pinned aggregate representation. It does not
change the default sketch-mirrored hot cache. Leased mode is explicitly
rejected, since there is no generation-change refinement for nonmirrored
exact state yet.

## Representation invariant

For each key k, let T(k) be its ghost true finish deadline after actual
admissions, N the shared virtual clock, and U(k) the effective deadline
from either a live exact slot or the minimum of the key's overflow cells.
The invariant is max(N,T(k)) <= max(N,U(k)). Time/residue pairs are
interpreted lexicographically, equivalently as a mathematical integer
with sub-nano-permit precision. Before a permit is accepted,
max(N,U(k)) + cost <= N + cap; therefore the true debt also fits.

* Expiry: exact state at or before (N,remainder) is recovered. The fallback
  to an older cold estimate cannot create credit.
* Reclamation: reusable slots are discovered at lookup/insertion (two
  four-way sets). No expiry scan proportional to identity cardinality.
  Fixed arrays are not shrunk back to the JVM; the configuration bounds
  their size, not the total process heap.
* Live displacement: publish componentwise max of the victim deadline
  and every addressed overflow cell **before** overwriting the slot.
  This makes the victim's minimum at least the old deadline and cannot
  reduce any other key's cold estimate. Do not subtract or clear cells
  when transitioning a key back to exact authority.
* Promotion: preflight a cold key using the current conservative estimate.
  An admitted key stores its prepared next deadline in exact or overflow.
  A key with a longer-lived exact victim may instead go directly to
  overflow. All prepared targets use the same locked snapshot; an earlier
  commit may move a subsequent target's exact slot but cannot change its
  true debt. Reselect the slot at commit.
* Time translation: when the fixed-point clock rebases, translate exact
  deadlines and the overflow cells by the same origin. Expired values
  saturate at zero; the residual component is preserved when applicable.

The Lean file checks these implications over arbitrary mathematical
deadlines and keys, including monotonicity of min-of-max cells, moment
of grant and rejected-transaction nondebit. It does not prove bytecode,
hash implementation, JVM overflow, locks, arbitrary policy changes or
distributed ownership. The existing fixed-point arithmetic and transaction
locking remain assumptions of this refinement. The TLC model has three
identities, two rows (four cells), one exact slot, one/two distinct targets
per atomic transaction, cap two and a rebasing bounded clock. The
intentional missing-spill mutation must violate Conservation.

Local checks (Lean 4.19.0, TLC 2.19, Java 21 compiling --release 17):
```sh
lean -DwarningAsError=true formal/hybrid/Lifecycle.lean
bash formal/hybrid/check-tlc.sh /path/to/tla2tools.jar
./gradlew :benchmarks:jmhJar
java -cp benchmarks/build/libs/<jmh.jar> io.ratebraid.benchmarks.LifecycleHybridContracts
```

Local TLC exhausted 6,004 distinct states (42,773 generated, depth 20).
BrokenSpill violates Conservation at depth three. The Java contract
executable covers migration, direct overflow, recovery boundaries,
multi-target atomicity, a rebase through live debt, unsupported leases,
1,000,000 fractional-rate random offers and 40,000 shared-root concurrent
offers. No observed unsafe grants. Checkstyle for changed Java sources
passes. Full Java production proof and dedicated workload results are
separate from these checks.
