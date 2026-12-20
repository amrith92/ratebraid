# Service quality and queue tails at 100M identities

**Historical single-run comparison.** The [paired scheduled-deadline study](../../deadline/README.md) supersedes the latency interpretation below. The controls varied widely and the expiry arms conditioned latency on survivors. These data cannot establish an intrinsic speedup or isolate the mailbox effect. Keep these controls opt-in. Judge a rollout on scheduled latency and early loss as well as successful local decisions. The [integration guide](../../../../../docs/INCIDENT_CONTROL.md) covers ownership, policy constraints and failure handling.

## Conditional latency and early loss

[LatencyTrial](LatencyTrial.java) starts a fresh JVM per arm. BLOCKED holds 100M live daily debts. A selector schedules 2M offers/s for seven stages of ten seconds each. Each group of 500 contains 400 rotating bots routed to owner zero, then 15 legitimate open and 85 legitimate verified users spread across the two owners. Each arm sees 28M legitimate offers. There are no compromised verified identities in this trial. A server simulator passes 80% of legitimate open identities and 1% of bots through the eligibility check. Replay uses deterministic generators. Network, downstream service, production authentication and external label latency are excluded.

| Trial in execution order | Legitimate grants | Unaided legitimate | Legitimate lost early | Queue p99 | Successful legitimate p99 | Scheduled legitimate p99 |
|---|---:|---:|---:|---:|---:|---:|
| Control, 256 | 4,401,242 | 322,810 | 3.54% | 794 µs | 2,303 µs | 12.04 ms |
| 32, 50 µs expiry | 4,364,522 | 691,516 | 17.42% | 110 µs | 134 µs | 12.37 ms |
| 256, no expiry | 4,296,001 | 555,325 | 17.13% | 1,915 µs | 3,733 µs | 36.25 ms |
| 32, no expiry | 4,342,374 | 622,698 | 21.76% | 228 µs | 977 µs | 14.48 ms |
| Repeat control, 256 | 4,345,173 | 322,531 | 9.24% | 213 µs | 1,212 µs | 51.12 ms |
| 128, 100 µs expiry | 4,327,825 | 560,673 | 23.05% | 1,146 µs | 147 µs | 13.77 ms |

These are the medians across seven stages of the worse owner's sampled p99 in each stage. [Totals](results/queue.csv) and [stage results](results/stages.csv) give nanoseconds. Sample positions use the same logical indices across arms, approximately one in 128. Queue time begins at the selector before routing and ends at drain start. It includes expired work and excludes full-queue drops. Local successful time ends at decision, including ticket and ledger work. Scheduled successful time also includes generator lateness. Both condition on success. A descheduled owner can observe an age beyond expiry, which is checked once at drain start. The threshold is no latency guarantee. Unaided excludes tickets and verified applicants. Early loss counts both full queues and expired work among all legitimate offers.

The control mirrors the previous 256-entry volatile ring, manual global report, 85% reserve and no open floor. It runs on the current core with common measurement and classification code. Its printed age is ignored. The other arms use a single-producer single-consumer mailbox with cached peer positions, release/acquire publication and early slot release, plus per-owner sampling and a 10% open floor. For measurement they drain the low-level batch and compact expired prefixes before the guard. The separate MailboxAdmission convenience wrapper is covered by integration tests. No arm changes the underlying storage layout.

The new arms sample about one in 256 offers after issuance, including eventual denials. They return synthetic truth after the decision and seal roughly once a second. Owner one sees almost exclusively legitimate traffic. Its class estimates generally do not separate, so verified priority switches off there. This helps explain the increase in unaided grants. The results do not isolate the floor as the cause. The short queue with expiry improved successful local tails compared with the short queue without expiry. Its worst stage across both owners was 248 µs. Scheduled tail remained close to the better control. A credible experiment needs randomized repetitions, a separate load generator, stable CPU placement and a real issuer. The middle configuration was added after seeing early results.

Shared VM, Java 21, selector and owners on virtual CPUs 6–8, renewal replay on 0–3 and concurrent validation mostly on 4–5. Host scheduling was uncontrolled. The controls' different queue losses are a direct warning against estimating small causal effects from these arms. There is no basis here for a sub-200 ns or production latency claim.

## An open floor buys opportunities

[AuditTrial](AuditTrial.java) holds placement unconstrained and uses 128 sets of 500 distinct requests per window. Each of eight configurations runs ten windows. The sampled configuration draws one in four before selection and joins synthetic verdicts after selection. Ticket, open and verified reports are disjoint. The raw comparator feeds previous pre-ticket class proportions, starting clean. Priority changes only on a new report or TTL expiry. There are 90 ordinary and 10 ticket permits per set.

| Verified bots among 400 | Sampled good without floor | Sampled good with 10% floor | Unaided good without floor | Unaided good with floor |
|---|---:|---:|---:|---:|
| 0, after calibration | 92.52 | 88.67 | 0.06 | 0.09 |
| 40 | 68.74 | 63.03 | 0.00 | 0.10 |
| 200 | 35.10 | 32.71 | 0.00 | 0.13 |
| 340 | 27.17 | 26.06 | 0.00 | 0.53 |
| 400, first affected window | 25.80 | 27.93 | 0.00 | 3.73 |

Values are means per 100 available permits, at 1% bot eligibility. When all bots became verified, they vacated the open class. This is why the floor helped in that case. When clean traffic returned, the sampled policy with floor temporarily delivered 23.55 good grants, then 88.57 after a fresh report. At 10% bot eligibility, legitimate ticket grants with the floor fell from 7.59 to 2.13 in the calibrated clean window. In a separate arm, withholding about half the labels for compromised verified and legitimate open applicants widened uncertainty. It did not change the priority decisions at the tested 1% leakage points. See the [whole trajectory](results/quality.csv). The synthetic data exercise ingestion, lag and censoring. They establish no real issuer quality.

## Three days of renewals

[RenewalTrial](RenewalTrial.java) uses a separate JVM per policy, four owners and simulated time. Prefill 100M keys spread evenly across one rounded daily period, then offer each again at its exact daily boundary for three periods. Reserve their counts in the policy margin. Every 1,000 incumbent renewals add 100 globally distinct new offers, ahead of that block, routed by canonical owner. This supplies 10M new offers/day. The inventory is the approximately 5M slots left across the owners. The incident comparator uses a 71-second recurring horizon. Both configurations use an ordinary service burst of 32 per millisecond. The issuer lane is disabled. Sampled successful keys must reject an immediate retry.

| Day | Fresh, sustained | Fresh, incident | Minimum owner-hour, sustained | Minimum owner-hour, incident | Missed renewals, sustained / incident |
|---:|---:|---:|---:|---:|---:|
| 1 | 4,889,842 | 5,000,000 | 42,813 | 0 | 0 / 1 |
| 2 | 4,819,108 | 5,000,000 | 40,104 | 0 | 7 / 2 |
| 3 | 4,808,545 | 5,000,000 | 44,958 | 0 | 9 / 7 |

Sustained pacing delivered 14,517,495 fresh grants, or 96.8% of the incident total. It kept every tested owner-hour active but missed 16 incumbent renewals against 10. On day three, 4.79M fresh candidates reached the ledger and failed there under sustained pacing, compared with 2.31M under incident pacing. Both policies face the same physical placement constraints. The higher refusal count also reflects how often the planner lets eligible candidates reach storage. A service that requires uninterrupted renewals needs separate placement headroom or stronger isolation.

[Renewal counters](results/renewal.csv) include refusals of fresh candidates by the physical ledger, the end-of-day conservative count and the lowest and highest number served by any owner in a simulated hour. The per-owner extrema are not global hourly totals. The sustained schedule intentionally holds a conservative expiry bin. The nominal ideal ceiling is 57.87 new daily debts/s with continuously renewing incumbents. Placement and rounding reduce it further. Exposure to synchronized renewals, variable lifetimes, failover and multi-day wall-clock pauses remains untested.

## Verification and rerun

[Lean](../../../../../formal/lean/Incident.lean) checks ten results, including the token-spacing bound for any subinterval, retention time, pessimistic classification under missing labels, the verified cap and queue accounting. [TLA+](../../../../../formal/tla/Incident.tla) explores 1,817 distinct states for four offers, a two-slot queue, age checks, two slots of inventory and an atomic route. Five mutants lose, duplicate or admit stale work, take the open share or leak a route debit. These models omit the Java memory model, clocks across machines and real label provenance.

From the repository root on Linux with a suitable JDK, Python and CPU IDs, run the following. The script uses separate JVMs sequentially, so timing will vary from these shared-VM observations. The original trials overlapped validation and renewal work. A four-owner trial is memory intensive.

```bash
here=benchmarks/analysis/frontier/ceiling/incident
WORK="$(mktemp -d)" RENEW_CPUS=0-3 CPUS=6-8 bash "$here/run.sh"
(cd formal/lean && lake build Incident)
bash formal/check-tlc.sh /absolute/path/to/tla2tools.jar
```

Run `python3 -B "$here/summarize.py" /path/to/extracted/evidence` to reconstruct all four CSVs from saved raw data.
