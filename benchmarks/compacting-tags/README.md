# Compacting tag replay

Run these commands at the repository root with a JDK 21, Python 3 and
sufficient memory for the largest study. Start with one million to check
the environment. Each invocation writes fresh CSVs and logs under
`build/tag-replay` unless `RESULTS` is set.

```sh
bash benchmarks/compacting-tags/run.sh 1000000
bash benchmarks/compacting-tags/run.sh 1000000 10000000 100000000
```

The launcher uses the Gradle core runtime classpath including SnakeYAML.
Set `CORE_CP` to that classpath to use a prebuilt copy. Each trial gets a
fresh JVM, one caller, a separate 500,000-offer warmup gate, a 2,350 MiB
maximum heap and the sizing agent. The recorded caps are for a 64-bit
HotSpot VM with compressed object references. A different object layout
may cause the cap guard to fail. The driver does not resize the gate.
The original runs used OpenJDK 21 on a shared AMD EPYC 7763 VM. The
two series overlapped, so timings include contention and host pauses.
Different random salts can change decisions on another run.

## Protocol

The gate combines a static burst-one account every 64 seconds with a
pinned 10 million per second service budget and a two-million burst.
The aggregate is sized to stay available. The admission path uses one
reusable staged batch. Keys are a permutation of distinct nonzero
ordinals. Each scored wave contains N eligible offers. The warmup,
oracle, guard calls, additional offers and JVM memory are outside the
gate footprint. The count includes the limiter, batch, root, exact
reserve, observation state, directories, arena and fallback banks.

* **compact** uses the earlier grouped trace with seed 331, 8,000 arrivals
  every 4 ms, and the earlier tag graph as the cap. First offers, the
  same offers exactly 64 seconds later, then entirely new identities
  another 64 seconds later. A previous refusal remains in the next
  wave. Extra fresh names at the final timestamp fill any remaining
  places after the last wave.
* **individual** uses seed 333 and arrival times 137 + 500i nanoseconds
  plus the wave offset. No offer is aligned with the 4 ms grid. The cap
  is the smaller of the historical grid and nanosecond quotient graphs
  for the corresponding size. Each eligible refusal is followed by
  separately counted fresh names at the same instant until one succeeds.
  The ordinal of each winner is kept by the external oracle. All N winners
  return precisely 64 seconds later. All N positions get new accounts in
  wave three. The driver aborts if extra offers exceed 1% of a wave.

With either schedule all grants in the same wave coexist at the last
timestamp. The largest wave spans just under fifty seconds of supplied
time. Consequently the last wave can start with N outstanding debts in
the individual experiment even if some prior winners were refused at
renewal. These are logical debts including those represented conservatively.
Wall-clock throughput and production queueing are separate questions.

## Reading the measurements

`summary.csv` holds the recorded rows. The script checks fresh driver
outputs with `python3 benchmarks/compacting-tags/verify.py build/tag-replay`
after all sizes finish. A list of completed sizes can follow the directory.

* Times are nanoseconds. Phase 0 fills, 1 renews and 2 replaces. The first
  histograms cover all scored calls including refusals. The g-prefixed
  fields count grants only. Percentile bins have width 1 ns below 100 µs
  and 1 µs above that. The final bin starts at 10.099 ms. Maxima are
  uncapped. The slow columns count calls taking at least 100 µs.
* Grants divided by offers measure service. Renewed divided by previous
  measures conditional renewal. Late counts grants in the last tenth.
  Extra counts attempts outside the scored population. Live counts
  grants made in the wave including successful extras.
* Early, duplicate and pending count tests of forbidden requests. A single
  success aborts the trial. Samples at ordinal multiples of 64 check the
  instant just before refill, immediate retries and, during replacement,
  an outstanding key due in the next group or position. The individual
  trial also probes outstanding neighbours during renewal.
* Wall includes generation, guards, and histogram work. It includes the
  interleaved extras in the individual trial. The grouped top-up happens
  outside the timed waves. Decision percentiles exclude these costs.

See [the backend guide](../../docs/COMPACTING_TAG_INDEX.md) for limitations.
