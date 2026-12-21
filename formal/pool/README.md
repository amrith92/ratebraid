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
* Release is legal only if **all** deadlines on the page are recovered,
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

## Mechanical checks

Lean has 13 audited theorem statements: partial-injection preservation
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
