# Conservation and isolation of pooled exact storage

The new mode refines the lifecycle-aware ledger without sharing quota,
overflow cells, observations, or policy locks. The model's unit is an
integer deadline, which can represent the fractional pair exactly.
It assumes the static-grant and transaction-lock invariants from
the parent lifecycle experiment.

## Definitions

Let mapping M(p,i) be the physical page corresponding to logical page i
of policy stripe p, or absent. The free-list and M partition the arena;
M is a partial injection. A page carries no authority for an owner other
than the one mapping it. A reserve and the max-published overflow sketch
are policy-local. A pending true deadline is bounded by either a live
exact authority or the cold estimate, normalized at the owner's clock.

* Borrow takes one free page (already cleared) and publishes its unique
  logical address under that stripe's lock. No debit is lost if it fails:
  the prepared deadline is published to the same policy's overflow cells.
* In the sparse layout release requires **all** deadlines on a page to recover,
  including fractional residues. Unmap under the owner lock, clear all
  slots, then return it to the free list. Neither old nor future owner
  sees another's live entry. No other stripe is consulted while holding
  an owner lock.
* The arena never moves quota. Live entries can relocate within their
  policy stripe; ordinary lifecycle spill publishes before overwrite.
* Maintenance uses the same monotonic timestamp domain as admission;
  it skips uninitialized owners and try-locks one owner at a time.
  No maintenance call may advance an owner's clock to a speculative time.
* Storage isolation is **not** end-to-end utility isolation. Private slots
  and cold state cannot be borrowed, but one policy may exhaust the
  unreserved pool, causing additional conservative denials in another.

## Packed segments

The packed prefix stores every shared record in logical positions below
the owner’s size. Append borrows at a page boundary. Compaction first
removes a recovered key, replaces its position with the last record, then
reduces the length. It returns a tail page only when the retained prefix
ends before that page. A page that previously held live records can thus
become reusable without publishing any of them to overflow.

Six additional Lean theorems establish preservation of live records
in both directions, key uniqueness, append semantics, disjointness
of the retained prefix from the released tail, a bound on unused tail
slots for a minimal page count, and another owner's unchanged reads
after repairing the destination and clearing the released source.
The waste bound covers unused positions. Expired records still awaiting
a sweep can consume additional space.

The Segments model has two owners, three keys each and two physical
pages of two slots each. It explores append, policy-local overflow,
arbitrary expiry, compaction, tail release and reuse. It abstracts debt
as live membership and checks physical ownership, packed representation
and conservation. Removing the tail copy or allowing page theft must
fail the corresponding invariant. The Java tests separately exercise
the bounded chain index, fractional timestamps, rebase and contention.
The model assumes lock serialization and abstracts index operations.

## Mechanical checks

The original 13 Lean theorems cover partial-injection preservation
on borrow/release, mapping/read noninterference, empty borrow, release
of recovered authority, conservative admission on failed allocation
and composition. The expiry lemma applies pointwise to every entry
checked by a page scan. The existing hybrid proofs establish the
min-of-max publication and one-hop relocation obligations.

TLC uses two policies, two identities per policy, distinct policy clocks,
one private slot per policy, one shared one-slot page, one conservative
overflow value per policy, cap one, and one- or two-policy atomic
attempts. It includes tick, rebase, borrow, release, overflow and
a snapshot transaction. This is an abstract one-slot page, not the
full 4/16/64-slot JVM allocator. BrokenRelease allows a live page to be
cleared and violates Conservation; BrokenOwnership allows stealing
another policy's live page and violates Isolation (the mutation checks
isolation independently of conservation). 

```sh
lean -DwarningAsError=true formal/pool/SharedMemory.lean
bash formal/pool/check.sh /path/to/tla2tools.jar
```

No proof claims JVM bytecode refinement, absence of all arithmetic bugs,
scheduler fairness, worst-case wait-free latency, or completeness of
real-world utility under competing memory demand.

## Fine-grained overflow

The six additional fine-overflow theorems in SharedMemory.lean model
individual fractional deadlines, arbitrary tag collisions, fallback,
expiry, rebasing and the grant test. The per-owner invariant upper-bounds
true spill debt by the maximum of the stripe clock, the matching tag
deadline and the conservative fallback. Live exact entries use the
existing exact-tier invariant. The proof relies on the parent rotation
model and atomic prepared commits. It does not prove Java lock behavior,
free-list implementation, latency or a probability of admission.

Fine.tla explores two independently ticking owners, one reusable slot and
three keys per owner, including a tag collision. A single conservative
deadline per owner abstracts the bank. Early release and forgetting the
fallback must each violate conservation. Run the existing pool commands
to check all models. Java tests cover chain reuse, observation reset,
concurrent pressure, fractional expiry and non-debit on rejection.

## Ordered single-permit queues

The nine additional lemmas in SharedMemory.lean use a list of (fingerprint,
deadline) pairs. For each key, its debt has expired or has a witness at
least as late in the queue or the conservative fallback. This permits
duplicate fingerprints. Dropping any fully expired prefix preserves
coverage. For a static one-permit stripe, adding one interval to the
monotone clock and saturating both timestamps on rebase preserve order.
Testing the last occupied lane therefore suffices to reclaim a group.
The unpack lemma checks all four unsigned fields of a 64-bit metadata
word, including the link. The publication lemmas model one all-ready
decision for the complete batch under exclusive ownership.

Ordered.tla explores two independent clocks, three keys per owner, a
collision, two shared logical slots and a fallback bound. Each step can
drop a recovered prefix, advance a clock or attempt a one- or two-owner
batch. The model visits 2,585 distinct states. Early release, skipping a
lane and discarding prior records violate conservation. Committing the
eligible subset on rejection violates atomicity.

The model flattens physical nodes into their occupied lanes. It assumes
owner locks, a correctly transferred free list, monotonic fixed-point
arithmetic and publication under those locks. It does not verify JVM
execution, progress under starvation, or the distribution of collisions.
The Java tests and [differential probe](../../benchmarks/analysis/ordered-expiry/QueueAudit.java)
exercise the circular representation and reuse of the actual arena.

## Directories of packed blocks

Eight additional Lean results cover unpacking four 16-bit lanes, the
carry bound and zero test in each XOR lane, XOR equality, circular
directory uniqueness, disjoint block addresses, bounds, expired block
recycling and safety when the newest matching witness is used. These
reuse the coverage, monotonicity and atomic publication results above.

Blocks.tla models two owners, two physical blocks, two lanes per block,
two tags per owner, independent clock ticks and conservative fallback.
TLC explores 15,403 distinct states. Four mutations permit premature
reclamation, skip a lane, alias a block across owners or debit a subset
on rejection. Each triggers an invariant violation. This verifies safe
reuse under atomic ownership transfer. Eventual reclamation still
requires maintenance and clock progress.

The model assumes exclusive locking and abstracts the Java free list,
word loads, duplicate tag lookup and retry sequence. It is a safety
model. The [Java audit](../../benchmarks/block-study/BlockAudit.java)
checks the directory against a per-tag deadline table during partial
fills, clock rebases, releases and reuse. It tracks successful appends
only. Separate admission replays include the fallback.

## Staged admission and owner-relative expiry

The staged path sorts every keyed stripe before every pinned lock. A
single mandatory root can linearize after the last common-clock probe,
while the keyed owners are locked. The root is released first. A
pending keyed debit is part of logical debt until the physical write
finishes. Any request sharing that key must wait for publication.
Disjoint keyed transactions can proceed using the newly charged root.
A failed decision advances clocks and can reclaim expired records but
does not charge any budget.

Eight additional Lean results cover the two-budget debit and rejection
rules, materialization of an exclusive pending debit, common timestamp,
the 16/40/8 packing, exact carry on the grid and the effect of sliding
the time origin for live and expired records. These compose with the
existing per-key coverage and batch publication lemmas. Packing requires
that the fractional residue is divisible by 3,906,250. A record outside
this grid follows the conservative fallback rule.

Staged.tla checks 129 distinct states. Two workers share a root with
two credits and choose between two individually refillable keys.
The model distinguishes preparation, decision and physical publication.
Mutations expose a pending key, charge on rejection or ignore the root
limit. Each fails an invariant. Stalls and parking do not grant credits.
The bounded model has no root replenishment. It assumes exclusive locks,
unique owners, static grants and completion of physical writes without
exceptions. It does not establish liveness, JVM-level refinement or a
minimum recovery percentage.

## Indexed expiry

The FIFO stores four tag words and sixteen 48-bit deadlines per block.
The indexed lemmas in SharedMemory.lean check its 32-bucket directory,
one-based indexing, zero sentinel, split timestamp and newest-match
rule. They reuse the four-lane arithmetic, exclusive block ownership,
expired-prefix and staged-debit arguments above. The private-reserve
shortcut relies on a live single-permit match being ineligible and on
writing only expired slots. Distinct targets can share a stripe. Each
write rechecks expiry while holding that stripe.

The ceiling lemmas bound the error strictly below 1/256 nano-permit.
Forward rounding preserves FIFO order and conservative debt coverage.
For a one-per-minute policy the allocated integer rate is 16,666,666.
The last early instant is 60,000,002,400 ns after a grant. At the next
nanosecond the excess earned credit covers even the worst rounding.
The minute theorem assumes a continuous static clock, no hash collision
or bank fallback and a single outstanding permit. Other rates can incur
extra delay. The staged TLA+ model is unchanged. No model establishes
a lower bound on admission percentage or an upper bound on wall latency.
