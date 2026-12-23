# Compacting tag index verification

Run the following at the repository root with JDK 21, Python 3.10+ and Z3
(command or shared library). These checks target the class files produced
by the build. Use a clean build when comparing revisions.

```sh
bash gradlew :core:classes :core:test --tests '*CompactingTagIndexTest' --tests '*IndexedExpiryCertificateTest' --tests '*SharedRetry*' --tests '*OptimizedReserveIntegrationTest'
python3 formal/compacting/check.py
python3 formal/compacting/reserve.py
python3 formal/compacting/local.py
python3 formal/compacting/shared_retry.py
python3 formal/compacting/pressure.py
python3 formal/compacting/side_bytecode.py core/build/classes/java/main
python3 formal/quotient/interleave.py
python3 formal/compacting/packed_bytecode.py core/build/classes/java/main
python3 formal/compacting/staged_bytecode.py core/build/classes/java/main
```

## Safety argument

Fix a stripe, a key and an instant on its monotone virtual clock. A grant
incurs one permit of debt. While that debt is live, the exact tier or the
spill path must give this key a deadline no earlier than its real due time.
The key need not be recoverable from a tag. Multiple keys may depend on a
single witness. This invariant allows a safe refusal of an eligible key.

* A miss checks the tag and the rotating bank and uses the later deadline.
  A full directory or unavailable block routes a committed debit to the
  existing rotating bank. Its live bits must remain set until expiry, and
  a subsequent spill cannot shorten the bank deadline.
* A second lookup at commit handles an alias introduced by another member
  of the same transaction. Taking the maximum of two deadlines retains
  both debts. Fractional rounding is towards the future. Translation
  preserves remaining whole and fractional credit for a live lane.
* A renewed head can expire after its tail. Retirement tests every occupied
  lane in the compacting mode. Inside the filter, after consuming x lanes,
  y surviving lanes occupy the prefix and y ≤ x. Choose any still-live
  witness. Its position is either in the packed prefix or in the unread
  suffix. The next copy preserves its tag and a sufficient deadline in
  one of those regions. The base case has x = y = 0. At x = n the
  suffix is empty. The cleared partial tail and released whole blocks
  are disjoint from every survivor.
* The caller holds the target stripe locks. The directory is private to
  one stripe. The arena monitor serializes transfer of whole blocks.
  The free-list head outside the monitor is only a hint. A failed borrow
  results in fallback. No pointer returned by lookup is kept across a
  compaction. Lookup returns a one-based handle, storage uses zero-based
  indexes.
* At the joined time each mandatory permit is prepared, including the
  pinned root. A refusal leaves every debit unspent. Time advancement and
  reclaiming expired entries are permitted on refusal. Success linearizes
  at root commit. Although the root can unlock first, all affected keyed
  stripes remain locked through publication. The keys are prepared again
  if the root advances the common clock. The ledger deduplicates equal
  adjacent targets after sorting.

## What is checked

1. `check.py` searches for counterexamples to arithmetic, bit-vector,
   array, reclamation and publication obligations. It checks the inductive
   witness step for arbitrary input arrays. It also expects counterexamples
   to truncating a block ID, rounding down, relying on the tail, moving to
   the wrong position and charging on rejection.
2. The unchanged schedule checker in `formal/quotient` checks four transactions
   on two keyed resources and two roots. It explores 3,107 states and 5,460
   transitions across sixteen initial configurations in the correct model.
   Its negative controls exercise reversed locks, replay, partial spend and
   premature unlock. This model abstracts storage behind the witness invariant.
3. `packed_bytecode.py` reads the actual compiled instructions of
   `store`, `ticks`, `deadline`, `residue`, `replaceTag` and
   `BlockOverflow.matches`. For symbolic in-range positions, arbitrary
   input words and arrays, Z3 checks the stored halves, reconstructed
   deadline, four destination lanes and four match bits. Equality of the
   whole output array checks neighbouring tags. A no-op replacement is a
   negative control.
4. `staged_bytecode.py` executes the normal control flow of the compiled
   `stagedBatch` and `prepareKeys` methods in a small interpreter.
   It checks 2,816 scenarios with one to four keyed entries, adjacent
   duplicates, common or separate stripes, a stationary or advancing
   root clock and ready or blocked probes. It compares the returned retry,
   protected writes and their order with one atomic decision. It assumes
   sorted inputs, abstracts calls including locking, probe responses and
   storage commits, and rejects unsupported instructions on explored paths.
5. Java tests exercise the real classes. Cases include all 65,536 live
   subsets of a 16-lane block, moving across a wrapped directory, wide
   IDs, fractional deadlines, origin translation, neighbour reclamation,
   fallback, concurrent callers and two 200,000-transaction histories
   through signed clock wrap with independent due times.

The argument assumes valid static grants, exclusive stripe ownership,
monotone effective time, stable hashing, functioning exact and rotating
tiers, and normal completion of the commit operations. The checkers trust
the disassembler, their instruction translations, the solver and the
stated call contracts. They do not cover arbitrary Java executions,
exceptions during publication, every JVM interleaving, process loss,
distributed ownership or a bound on false denials and latency.

## Retry-aware reserve

The reserve check models per-key coverage and joint debits. It includes
counterexamples for premature promotion, partial debit and live eviction.
The side-table checker symbolically unrolls the compiled eight-way scans for
one set. It checks expiry, owner lookup, hint-only marking and successful
publication to a single expired position. Exact ownership is unique initially
and preserved by commit. Removing uniqueness gives the duplicate-owner
counterexample. The packing checker verifies both 40-bit and 34-bit whole
fields, with eight fractional bits in each. These checks assume valid static
configuration, exclusive stripe locks, normal return and conservative coverage
on the ordinary spill path. They do not establish a minimum recovery rate.

The optimized option uses the same commit and staging rules. The compiled
scan check also covers pending hints, including reuse of the inactive key
word and retirement of an expired owner. A refusal may change placement
metadata. It must preserve every live debit. The clock and header model
checks field separation, sticky bits and translation of a local deadline.
This last part is a model, with the link to the implementation tested by
LocalEpochTest. It assumes serialized header writes under the stripe lock.
The rotating witness may miss collisions or cause redundant hints. It is
never a credential for admission.

## Sized directories and expiry slices

Run the following in addition to the packing, ownership, staged and pool
checks. Use Lean 4.19.0, Python 3.10+ and Z3.

```bash
lean -DwarningAsError=true formal/compacting/Overflow.lean
python3 formal/compacting/slices.py
```

The directory range obligation includes one through 65,536 buckets.
For each supported window count, the SMT model represents one arbitrary
live account, its deadline and the matching bits of each bank. It checks
insertion, order, retention on rotation, translation and lookup. One
permit period P uses S equal slices and S + 1 banks. The last insertion
into a bank is strictly before its start plus P/S, and reopening it takes
at least P + P/S. The Java path independently tests expiry before clearing.
The negative controls remove a bank or clear a live bank, spend only the
root or bypass a live account. Each must produce a counterexample.

Lean checks the newest-first scan for any sorted list, safe reuse,
translation of a live deadline and a conservative three-budget decision.
The existing run conservation and general composition proofs live in
`formal/lean/RatebraidFormal.lean`. The staging checker separately covers
the compiled decision path. This is a refinement argument over normal
completion under exclusive ledger locks. It assumes monotone virtual
time, correct hash insertion without lost bits and faithful conversion
of whole and fractional time. It does not model faults during publication,
arbitrary JVM executions, or a bound on false positives.

## Skipping expiry scans under pressure

The non-retry compacting index uses header bits 11 through 31 for a
lower bound on the earliest whole deadline relative to the current origin.
The stored unit is 2^19 nano-permits. The retry index already uses those
bits and the narrow FIFO has a different layout. Neither uses this bound.

* For a nonempty bucket, each stored deadline is at least the bound.
  First insertion initializes it. A new lane can only lower it until a
  full scan refreshes it from the survivors. Renewal takes the maximum.
  Removing a subset preserves the lower bound. Origin changes clear it.
* When whole virtual time is strictly below the bound, even the earliest
  deadline with zero residue is live. Skipping the scan leaves the same
  ordered lanes, tags, directory and free blocks as scanning. Equality
  takes the full path. An empty bucket ignores any previous bound.
* The segmented commit first rechecks the key in both tiers. It uses
  the first expired private slot in the same order as before. When all
  slots are live, it still appends to shared storage or spills. The private
  reserve consists of complete four-slot sets.

The commands above cover this change. The bytecode translator proves
header field separation and rounding for all 40-bit inputs. The SMT
transition checks cover the lower bound, fractional comparison and
counterexamples for using equality or ignoring a new earlier lane.
Lean proves that the skipped filter is the identity for arbitrary lists
and that ignoring a live victim gives the same first free slot. These
arguments compose with the existing conservation and staged decision
checks. They assume correctly serialized calls to the checked primitives.

The translation check interprets one iteration of the compiled origin
change for an arbitrary in-range bucket under the non-retry layout.
It requires a shift of exactly now minus origin followed by a floor
reset. This guards against interpreting bits 11 through 23 as a local
retry epoch. The regression tests exercise both manual rebasing and
implicit translation at the deadline horizon.

## Shared placement and the retry reserve

The stripe lock protects each packed directory. `shared_retry.py` checks
address ranges and 16/24-bit ID round trips including all neighbors in
the affected quartet. The number of buckets is a power of two and the
array length is 5, 7 or 9 times this count, so its lowest set bit recovers
the count. The small FIFO directory keeps its original layout.

In the shared retry layout bits 0–10 hold the count and circular head.
Bit 31 stays set once the bucket could have a reserve entry. With bit 30
clear, bits 11–13 hold the epoch and 14–29 hold a lower bound rounded
down to a multiple of 2^18. Otherwise bits 11–23 hold the full epoch
and 24–29 hold a bound rounded down to a multiple of 2^28. Both
layouts retain all 34 bits of the actual lane deadline. An epoch spans
2^33 units. The bound excludes fractional residue.

* `packed_bytecode.py` translates the compiled conditional helpers into
  bit-vector expressions. It checks the epoch, lower bound, interest bit,
  head and count, including clearing the bound when moving the clock.
* `pressure.py` checks the bound for an arbitrary live or expired lane.
  An insertion takes the lower of the existing bound and the new deadline.
  Renewal cannot shorten a lane. Removing a subset preserves the bound.
  A scan recomputes it and clock translation clears it. An empty bucket
  ignores its old value. Strictly below the bound, every occupied lane
  survives, so the existing Lean filter identity applies. At equality
  the fractional comparison is required. Negative controls exercise
  equality, a stale bound and a lost interest bit.
* A single interest bit may cause extra probes. The proof assumes a
  stable mapping of key to group and a preceding observation for every
  matching hint or owner. The exact key, group and time checks still
  decide the result. A hint cannot authorize an admission.
* Block-wise iteration uses the same source lanes and copies a whole
  packed payload whenever a survivor moves. The staged admission protocol
  is unchanged. A rejection can advance time or mark a collision but
  cannot debit one of the budgets. Publication still requires every
  budget to be ready at the common time.

The checks compose storage invariants with the existing staged model,
compiled helper and bounded interleaving checks. They assume the stated
lock discipline, valid clocks and stable key mapping. They do not prove
every Java execution or guarantee an eligible retry will succeed.

## Reusing segmented probes

Run `lean -DwarningAsError=true formal/compacting/Prepared.lean` and
`bash gradlew :core:test --tests '*PreparedSegmentTest'`. The new Lean
module checks that version equality cannot mask a nonzero number of
invalidations below 2^64, even at wraparound. It proves slot selection
equivalent to the previous full search and lifts this equality through
a guarded publication. A separate lemma covers an exhausted page pool
at a page boundary. The volatile read can establish failure. Only the
synchronized transfer can establish success. A concurrent page release
after the read can still leave this request on the conservative fallback.

The refinement assumes a probe for the same key, stripe and joined time,
with exclusive ownership from prepare through commit. The staged protocol
rebuilds the probes if the root advances that time. The number of sibling
commits is bounded by Java array length. The proof assumes any change to
lookup results invalidates the version. In Java, private and shared writes
increment it, as do rebasing, sweeping and every segmented append attempt,
including a failed one that might have moved a record. A reserve update
cannot mutate an exact slot. Expired shared records retain a link and
always force the old lookup. The tests check fractional expiry, movement
without releasing a page, a partially filled last page and 25,000 writes
compared with the full-search path. The model does not prove JVM memory
ordering or a bound on scheduled latency.
