# Indexed expiry under concentrated churn

## Final paired results

At the original fresh-identity checkpoint the direct profile recovered
**99.05%** of ideal grants. It exceeded 95% in all 84 extended churn
phases. Single-caller p99.9 improved most consistently on fresh keys.
The 150k refill tail varied enough to leave the size of any general
latency benefit uncertain. Keep the profile opt-in.

Recovery is the fraction of ideal grants matched on the same requests.
Latencies cover all offers and exclude explicit maintenance. Values
are medians across seven JVMs per treatment in the third phase. The
last column counts paired JVMs with a lower p99.9 for direct.

| Workload | Recovery, renewal → direct | p99 µs | p99.9 µs | Lower p99.9 |
|---|---:|---:|---:|---:|
| [120k refill](frontier.csv) | 99.853% → 99.949% | 2.521 → 2.084 | 13.638 → 12.083 | 6/7 |
| [150k refill](frontier-heavy.csv) | 99.660% → 99.856% | 2.985 → 2.348 | 19.505 → 16.203 | 4/7 |
| [Fresh keys](sustained.csv) | 85.160% → 99.053% | 2.264 → 1.432 | 12.108 → 5.619 | 7/7 |

Median legal denials at the fresh-key checkpoint fell from 17,872 to
1,154 per 120,000 offers. Grant-only p99.9 fell from 11.928 to 3.835 µs.
The direct profile admitted more requests while reducing the tail.
The 150k p99.9 was up to 15.3% slower in one pair. Against the older
blocks profile it won only three of seven 150k pairs while matching
99.856% versus 85.508% of oracle grants. Seven pairs cannot establish
a population tail bound.

**What mattered.** Changing the split by itself left fresh-key recovery
at 83.50%. With the same slot counts the indexed directory raised that
to 98.71%. It doubles the maximum reachable records per concentrated
policy and cuts tag traffic. Bypassing shared exact pages then reduced
fresh-key p99.9 from 11.316 to 4.337 µs. The final adjustment increased
recovery from 98.35% to 99.05% but cost 1.282 µs in median p99.9 versus
bypass on this VM. The bypass alone also lost five of seven 150k p99.9
pairs against indexed. There is no uniformly fastest profile.

**Drift.** The [extended replay](churn.csv) uses twelve 120k phases
starting 30 seconds apart with fresh route identities, overlapping
device and tenant budgets, and deliberate repeats. Across the seven
timed seeds, weighted recovery rose from 87.37% to 98.15%. The worst
individual phase improved from 78.75% to 96.17%. The new p99.9 was
lower in 78 of 84 paired phases. Observations within one JVM are
correlated. In the first phase median recovery slipped slightly from
99.983% to 99.963%.

**Reachable memory.** The one-route graph fell from 2,684,704 to
2,670,984 bytes. Eight keyed policies, one pinned root and the reusable
batch fell from 4,621,000 to 4,579,632 bytes. Instrumentation excludes
process overhead, warm-up buffers and transient allocations. These
figures are specific to this JVM layout and binding count.

## What is feasible at fixed memory?

The original sustained replay peaked near 269,000 live ideal debts across
policies. The previous profile had 73,728 shared exact slots plus 94,208
compact slots and 2,048 private slots per keyed policy. It could cover
more debts with conservative rotating filters, at the cost of false
denials. Cutting lookup work alone would leave that capacity problem.

One segmented exact slot needs 22 payload bytes across key, deadline,
residue and link arrays. Giving up 72,704 such slots releases 1,599,488
payload bytes. Buying another 198,656 compact records costs 1,589,248
bytes. Both figures exclude directories, array headers and page
metadata. The graph measurements below check the complete trade.

The new queue groups 16 tags into four adjacent 64-bit words. It reads
the two parts of a matching deadline by slot. A miss examines at most
eight blocks or 32 tag words, down from 256 full words. Those bounds
exclude the directory, bank and other budget checks. A single block's
tags are contiguous. Successive blocks can be scattered. There is no
guarantee that cache misses disappear.

Each of 64 stripes has 32 buckets holding at most 128 records apiece.
One policy therefore reaches at most 262,144 indexed records, before
fragmentation, even with spare space elsewhere. Concentrating all keys
into one bucket, exhausting the fallback or repeating a colliding tag
can defeat any 95% recovery target for this layout. A preempted JVM
thread also has no fixed wall-clock bound. The claims below apply to
the measured workloads.

## Experimental design

Each workload ran as a separate job on a shared two-vCPU Linux VM with Temurin
21, Serial GC, 512 MiB initial heap and 2 GiB maximum. Each of seven
key sets was replayed in randomized treatment order on its workload's
VM. A fresh JVM warmed on a full trace before timing. Instrumented
memory forks ran separately. The [harness](../../indexed-study/)
retains order, individual percentiles, grant-only and denial-only
latencies and oracle outcomes. Compare treatments within a row. Do
not pool absolute times across machines.

| Profile | Shared exact | Spill slots | Lookup | Eligible routes borrow pages |
|---|---:|---:|---|---|
| blocks | 81,920 | 42,912 | Block FIFO | Yes |
| renewal | 73,728 | 94,208 | Compact FIFO | Yes |
| split | 4,096 | 278,528 | Compact FIFO | Yes |
| indexed | 4,096 | 278,528 | Indexed FIFO | Yes |
| bypass | 4,096 | 278,528 | Indexed FIFO | No |
| direct | 1,024 | 292,864 | Indexed FIFO | No |

The staged profiles share request generation, four checks per offer
and the same explicit maintenance budget. The older blocks control also
differs in locking. The split-to-indexed comparison changes directory
geometry as well as lookup. Indexed-to-bypass isolates shared-pool
access at equal slot counts. All settings retain the private reserves.
The direct profile targets many one-permit routes and few live debts
on larger-burst budgets. It can penalize other workloads. Defaults are
unchanged.

## Boundary behavior and a failed variant

At the 64-second refill, median single-route recovery for previously
granted keys was 99.999% at 120k and 99.998% at 150k. The lowest of
100 measurements from ten consecutive refills and five key sets per
size was 99.9973%. These periods are correlated. A repeated grant for
a previously rejected key cannot boost that metric. [Initial
boundaries](Boundary.csv) and [repeated refills](Renew.csv) also
record the dropped keys.

The [first experiment](initial/) used the original on-grid restriction.
A **local** one-per-minute control showed a severe regression. Median
recovery fell from 47.02% to 1.63% because nearly all off-grid spills
went straight to the rotating filters with few shared exact pages left.
The correction rounds each indexed deadline forward to the next
representable tick. It carries a fractional overflow before translating
the clock. On-grid values stay unchanged. At one per minute, the
allocated rate of 16,666,666 nano-permits per second gives an actual
refill period of 60,000,002,401 ns. The worst rounding still fits the
credit surplus at this instant. The [final shared-VM control](OffGrid.csv)
recovered 99.998% versus 47.075% for renewal at 150k. This does not
establish the same result for every rate. At some rates the next tick
comes after the exact boundary.

The shared-VM tests on each implementation revision checked 79.2
million measured offers, including separate graph forks and controls.
The actual-debit oracle detected no unsafe grants. No early or immediate
duplicate probe succeeded. The [indexed queue audit](CompactAudit.csv)
compared 21,758,400 on-grid deadlines against a separate table per
revision. The [formal arguments](../../../formal/pool/) assume static
rates, exclusive stripe ownership and completion of published writes.
They do not verify the entire JVM implementation or promise a recovery
rate.

## Reproduction and selection

Use the [builder example](../../SHARED-POOL.md) and [measurement
commands](../../indexed-study/). The initial revision was
`bf039d6db2beda9dec425f0b613d06e267a0494a`. Its minute probe was
run locally against that implementation with OffGrid.java from the
final revision. All other initial probes used shared VMs. Final
measurements used `bbf48bfc1bfa5c8cd9deebaf2b922998ca25a42a`. The
[hosts](hosts.csv) varied across workloads. The measurements used the
same supporting benchmark JAR for all profiles with the changed core
classes and replay compiled from the indicated revision first on
the classpath. The supporting JAR SHA-256 was
`b227fe6e1992a11f7c2aee2780781134f2ed13e74c2dfc9b8d6f3a93cf38f0b7`.
The benchmark harness can also run from a full build.

Use the new layout for similar one-permit traffic only after sizing
the remaining shared pool for the other policies. More than a thousand
concurrent multi-permit debts beyond the private reserves can force
additional sketch fallback in the direct configuration. A policy with
more than one burst token cannot borrow from the indexed arena.
