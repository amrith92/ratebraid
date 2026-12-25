# Would this work for our service?

Run this exercise on a team-controlled machine. It never enforces a limit, calls a service,
or sends a report. A useful negative result is a reason to keep your current limiter.
See the [public measurements](README.md) before choosing a memory budget.

## 1. Decide what would change your mind

Pick one Java service and one operation where each request must spend one permit from
**all three** of service, tenant and account, or spend nothing. The pilot models one local
owner, starting full. Tenant and account are independent identities. Account burst is one.
If you require a global quota across machines, weighted costs, zero false refusals with a
hard guarantee, or a different refill rule, record the mismatch and stop here.

Before seeing results, record your current implementation, the cost it causes, whether
dense IDs are already available, the placement size you can afford and your acceptance
criteria. Compare against the strongest feasible control. Use a dense table if a stable,
compact ID space already exists. Otherwise consider the exact map or Bucket4j with Caffeine.
If a new dictionary would be needed, measure its memory and lifecycle separately.

Choose caps on missed reference approvals per million, missed independently labelled reference
approvals per million, repeat refusals per window and all-call p99 in microseconds. Choose
a minimum percentage saving in end-of-run reachable heap against your control. These are
team decisions. The example numbers below only illustrate the command syntax.

## 2. Check the setup before handling data

Use Linux, Bash, a full JDK 21 on PATH, curl, tar, sha256sum and Python 3.10+.
Run from this directory in a clean checkout. The setup downloads pinned open-source
dependencies and verifies their checksums. It needs no team data or credentials.

```bash
bash run.sh prepare
bash run.sh demo
python3 test_pilot.py
bash run.sh conformance > out/local-histories.csv
```

The [ten-row demo](demo.csv) exercises overlapping IDs, simultaneous arrivals, refusals and
refill. Expect four reference approvals, seven known-good offers and four known-good reference
approvals. Ignore demo timing. After setup, demo, tests, conformance and pilot work offline.
Disconnect networking or use an isolated machine before bringing in private inputs.
The separate public replay downloads Twitter samples.

## 3. Make the smallest useful trace

Use only team-approved data. Keep the trace, ID mapping, output and logs outside source control
in an access-controlled directory. Treat even remapped events as sensitive. No raw keys, request
bodies, customer identifiers, absolute timestamps or unsalted hashes belong in this file.

Export one chronological offer per line before any decision, including rejected offers.
Use the exact header and four fields in [demo.csv](demo.csv), with no quoting or extra columns.

| Column | Meaning |
| --- | --- |
| timeNs | Elapsed integer nanoseconds starting at zero. Preserve order within ties and original gaps. |
| tenant | Map first appearances to 0, 1, 2 and so on. Reuse that number on every return. |
| account | Use a separate stable dense numbering. If accounts are tenant-local, number the pair together. |
| knownGood | 1 for independently established legitimate traffic, 0 for known other traffic, empty for unknown. Retain the trailing comma. |

A previous grant is a biased label. Avoid sampling requests independently, dropping retries,
or removing other tenants that compete for the same service. Include normal load, a burst,
churn and returning accounts after refill. Run separate representative and adverse windows
with comparable durations. Each file restarts full, so select long enough windows to expose
startup bias. This harness keeps the complete trace and exact controls in memory.

## 4. Replay locally

Arguments after the file are service rate and burst, tenant rate and burst, account rate,
slot budget, rounds and optionally the Ratebraid variant. Rates are positive integer permits per second that divide one billion.
Bursts are 1 through 1,000,000. Use a multiple of 16 for slots, from 16 through 536,870,912.
The default maximum Java heap is 6 GiB. Adjust HEAP for the whole runner, including controls.
An out-of-memory run provides no comparison.

```bash
set -eu
umask 077
private=$(mktemp -d)
bash run.sh pilot /secure/offers.csv 8000 800 16 4 1 16384 5 > "$private/scores.csv"
python3 assess.py "$private/scores.csv" --rounds 5 --control bucket \
  --max-missed-ppm 500 --max-good-missed-ppm 100 --max-repeats 0 \
  --max-p99-us 10 --min-saving-pct 30
```

### Check repeat refusals under both placements

The default is `shared`. If the same accounts lose again at refill, repeat the same window
with `optimized`. This selects the optimized retry-aware reserve. The original reserve
uses `retry`. Each invocation still compares one candidate against all three exact controls.
Pass the matching variant to the assessor to prevent accidental mixing.

```bash
bash run.sh pilot /secure/offers.csv 8000 800 16 4 1 16384 5 optimized > "$private/optimized.csv"
python3 assess.py "$private/optimized.csv" --variant optimized --rounds 5 --control bucket \
  --max-missed-ppm 500 --max-good-missed-ppm 100 --max-repeats 0 \
  --max-p99-us 10 --min-saving-pct 30
```

Both reserve variants use the [64-stripe sizing rule](../../docs/COMPACTING_TAG_INDEX.md#optimized-reserve)
and need a slot budget of at least 3,600. The CSV reports the remaining arena in tagSlots.
For example, 16,384 buys 12,800 tag positions and eight exact positions per eligible stripe.
This assumes one eligible policy. Additional burst-one policies can allocate more reserves.
Compare measured bytes. Check total and labelled misses as well as repeats. The reserve
changes placement for eligible keys, and can lose more approvals under capacity pressure.
See the [paired replay](README.md#retry-aware-placement).

Use one fresh output file per window and variant. Scores are aggregates with no per-offer decision digest.
The runner stops on an observed unsafe grant or exact-control disagreement. A truncated CSV,
failed process or different workload across rounds invalidates the comparison. Use a single
invocation per assessment. Aggregate counts alone cannot prove that two private traces are identical.

The assessor uses the worst round for each criterion and the smallest paired saving.
Exit 0 qualifies only for a shadow evaluation. Exit 1 means hold, including missing or zero
labelled reference approvals. Exit 2 indicates invalid arguments or invalid scores.
Inspect the raw counts too. Five placements of one trace say little about future demand,
and zero misses on a small labelled sample gives weak evidence for a stringent target.

- Divide missed by reference and goodMissed by goodReference. Extra grants do not cancel misses.
- Compare goodGranted and goodReference, then inspect repeatRefusals. Repeatedly refusing
  the same eligible account can be unacceptable even with a low global miss rate.
- Check bytes against the actual process budget. It excludes input conversion and runtime overhead.
  p99Ns measures the decision call. Validate queueing, GC, peak memory and application latency separately.

## 5. Keep the decision local

If all representative and adverse windows pass, the next step is a separately approved shadow
trial with the current limiter still authoritative. Stop on safety discrepancies, partial debit,
unacceptable concentration of misses, or missed operational thresholds. No automatic rollout,
data collection or outreach is part of this pilot.

Record one short decision per team. Share only approved, sufficiently aggregated observations
if you choose to share anything. Remove local inputs and outputs under your retention policy.

| Question | Team response |
| --- | --- |
| Which independent budgets must commit together, and why? | |
| What fails or costs too much today? Can dense IDs solve it? | |
| Which windows, control, limits, placement size and thresholds were fixed in advance? | |
| How many offers, reference approvals and independently labelled approvals were available? | |
| Worst missed ppm overall and labelled, repeats, unsafe grants and p99? | |
| Smallest paired saving, peak process footprint and integration cost? | |
| Keep the control, investigate more, or sponsor a shadow trial? Why? | |
