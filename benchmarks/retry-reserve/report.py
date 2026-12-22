from pathlib import Path
import csv, sys
def rows(path):
    with Path("raw",path+".csv").open() as fd:
        return [{k:int(v) for k,v in r.items()} for r in csv.DictReader(l for l in fd if not l.startswith('['))]
def pct(r):
    return f"{r['recovered']*100/r['initialMiss']:.2f}%"
def num(x):return f'{x:,}'
def total(rs,key):return sum(r[key] for r in rs)
def sizes(n):return [rows(f'{n}-17-64-{a}')[:2] for a in ('ref','paired')]
ns=[1000000,10000000,100000000]
if '--partial' in sys.argv:ns.pop()
print('''# Ratebraid • Retry-aware exact reserve

A refusal can indicate that a customer has already spent a permit. Treating every such refusal as a collision lets retries exhaust the exact reserve. The candidate requires a mismatch in a six-bit part of the granting key’s hash before it marks a group for promotion. A mark never grants a permit. The next eligible holder can be stored in full, leaving the short tag available to its neighbour.

## Same accounts, one refill later

Each row is a separate matched pair with placement seed 17. Every initial refusal was offered again at its own 64-second boundary. Both arms reached the indicated number of simultaneous account debts before the return. True retries sampled every 64th position were checked immediately and one nanosecond early. The service allowance had headroom.

| Live debts | Initially refused | Recovered by candidate | Recovery | Return denials, baseline → candidate | Previous winners lost, candidate |
| --- | ---: | ---: | ---: | ---: | ---: |''')
for n in ns:
    a,b=sizes(n);v=b[1]
    print(f"| {n//10**6}M | {num(v['initialMiss'])} | {num(v['recovered'])} | {pct(v)} | {num(a[1]['denied'])} → {num(v['denied'])} | {num(v['previousLost'])} |")
print('''
The compacting control recovered zero of the initial misses in each pair. The table distinguishes the initial cohort from previous winners who lost a renewal. Previously refused identities remain in the scored population throughout the comparison. Extra attempts to top up debts were recorded separately.

| Live debts | Both passes, scored false denials | Including top-ups | Reachable bytes, baseline → candidate | Candidate tag positions | Exact slots per stripe |
| --- | ---: | ---: | ---: | ---: | ---: |''')
for n in ns:
    a,b=sizes(n);v=b[1]
    print(f"| {n//10**6}M | {num(total(a,'denied'))} → {num(total(b,'denied'))} | {num(total(a,'extras'))} → {num(total(b,'extras'))} | {num(a[1]['bytes'])} → {num(v['bytes'])} | {num(v['slots'])} | {v['side']:,} |")
print('''
The candidate uses a smaller main array to pay for exact records. The reported maximum is the reachable limiter graph at the measured checkpoints. It excludes driver and JVM overhead. These sizes assume one eligible account policy with 64 stripes and a pinned service.

## What changed when I turned the retries up?

At 1M, sums over three placements of the same names give 1,398 initial refusal events. The placements reuse the same names, so these counts can include a person more than once. The previous owner prototype is specific to this size. Both reserves faced the same first refusal sets by checksum.

| Early and immediate checks | Original exact reserve recovered | New reserve recovered | Return false denials, original reserve → new |
| --- | ---: | ---: | ---: |''')
for step,label in [(0,'None'),(64,'Every 64th position'),(1,'Every winner')]:
    old,new=[[rows(f'1000000-{s}-{step}-{arm}')[1] for s in (17,31,73)] for arm in ['legacy','paired']]
    def show(a):return f"{total(a,'recovered'):,} ({100*total(a,'recovered')/total(a,'initialMiss'):.2f}%)"
    print(f"| {label} | {show(old)} | {show(new)} | {total(old,'denied'):,} → {total(new,'denied'):,} |")
print('''
The two extreme retry settings produced the same account-by-account outcomes in separate diagnostic runs. The 28 initial refusals that remained refused shared the six extra bits. Two previous winners also missed the first renewal. These six bits cannot distinguish every pair. Under independent uniform bits the chance of an extra match, conditional on the primary collision, is 1/64. This calculation describes one pair. It gives no guaranteed aggregate recovery rate.

A separate 1M replay used off-grid timestamps and three complete retry sweeps before any account refilled. All 2,998,734 retries of paid accounts were refused, as were 1,266 still-eligible attempts from the initially refused cohort. On the first return 413 of 422 recovered (97.87%). The recovery count stayed at 413 through pass 20. Across those 20 passes and the eligible retry attempts, false denials fell from 9,725 to 1,860, excluding top-ups. The remedy operates at renewal. It does not compensate an earlier eligible refusal while a conflicting debt remains live.

## Return decision latency

| Live debts | Median µs, baseline → candidate | p99 µs | p99.9 µs | Max ms |
| --- | ---: | ---: | ---: | ---: |''')
for n in ns:
    a,b=sizes(n)
    print(f'| {n//10**6}M | '+' | '.join(f'{a[1][k]/scale:.3f} → {b[1][k]/scale:.3f}' for k,scale in [('p50',1e3),('p99',1e3),('p999',1e3),('max',1e6)])+' |')
print('''
At 100M the two largest return-pass differences worth watching were p99, up about 22%, and p99.9, up about 89%. Both arms lost 2,109 previous winners on renewal. The gain came from 71,988 first-pass refusals getting through at the boundary. Of that original cohort, 1,206 remained refused. The large replay did not log individual reasons. The candidate took 435.7 seconds to process the scored return loop and its probes, versus 370.0 seconds for the baseline.

All original decisions are included. These are histograms from single-caller, supplied-time replays on a shared VM. They cannot establish sustained throughput, arrival-to-completion latency or a reliable latency ranking. The shorter timestamp horizon entails more frequent per-stripe translations. Test that cost at the intended refill rate before deploying.

## Verification and decision

The model checks cover conservation, exclusive ownership, safe reuse, whole-transaction debit and no charge on refusal. The compiled packing and eight-way reserve methods were checked symbolically, with 2,816 bounded scenarios through the compiled staged path. Standalone Java checks include real alias pairs, refused service, duplicate keys, concurrency, fractional time and wraparound. These results are conditional on the model assumptions, including lock discipline, normal completion and conservative fallback. They do not prove end-to-end JVM correctness or a universal recovery rate.

Keep the candidate opt-in. Persistent alias failures survive when the extra bits coincide. New customers, many colliding names, a saturated reserve and changing traffic can produce different outcomes. The main operational trade-off is an extra exact lookup and a shorter deadline horizon. This directory contains the recorded data, protocol and audit. No production traffic was used.''')
