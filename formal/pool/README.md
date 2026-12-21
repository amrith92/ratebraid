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
  sees another's live entry. The free-list monitor never acquires an owner lock.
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

## Route and account integration

The SegmentedPair model extends IncrementalPair with a single shared page
and policy-local overflow. Two stripes compete with single-key writers.
An unrelated expired record initially occupies the page. Each account
can spend once and recover once. Recovery removes the storage obligation
without enabling another spend in this finite history. Route reservations,
donor refunds and the two stores remain distinct transitions. A key commit
must retain every unrecovered debit in its page or overflow. The model
checks the original atomicity and conservation invariants together with
storage coverage. Dropping a spill or sweeping a live page must fail.

In Synchronization.lean, segmentedPairCommit establishes the route balance
and exact-credit envelope for a funded pair. It uses the SharedMemory
authority invariant, a positive debit in integer units, and a lower bound
on overflow publication if the append fails. segmentedPairAbort checks
the balance after refund. The proofs assume exclusive access during
commit and a common monotonic time domain. Java tests separately exercise
the packed cell layout, fast refill, rejected transactions, contention
and the escrow clock. Index correctness and JVM scheduling remain outside
the model.

## Mechanical checks

The original 13 Lean theorems cover partial-injection preservation
on borrow/release, mapping/read noninterference, empty borrow, release
of recovered authority, conservative admission on failed allocation
and composition. The expiry lemma applies pointwise to every entry
checked by a page scan. The proof assumes conservative min-of-max publication. The relocation
argument is in the separate lifecycle study on PR #38.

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
(cd formal/lean && lake build --wfail)
bash formal/check-tlc.sh /path/to/tla2tools.jar
```

No proof claims JVM bytecode refinement, absence of all arithmetic bugs,
scheduler fairness, worst-case wait-free latency, or completeness of
real-world utility under competing memory demand.
