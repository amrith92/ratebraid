# Lifecycle-aware exact-first replay

The opt-in hybrid is tested against the existing mirrored sketch and
strong exact alternatives, with full transaction semantics. The
narrow/wide configurations (8,192 sketch columns and 57,344/360,448
exact slots per keyed policy) were selected from an exploratory local
sweep; the five dedicated seeds and 4x independent pressure amplitude
are needed to avoid treating the tuning trial as validation.

`hybrid-matrix.py` runs 5 independent warmed forks on the normal trace
for 4/64-second horizons, 3 forks at 4x offered and service rate with
unchanged 64-second recovery, separate instrumented footprints and
5 four-worker waves. It randomizes configuration order within seed
blocks. No timing rank is claimed from the virtual trace alone.
All controls use the same arrival sequence per seed (not necessarily
identical admission decisions). The full reference is a separate oracle;
the safety monitor follows actual grants. Late cohort is a measurement
label, not a privileged lane. Every raw phase, offer, denial and timing
summary is retained with command, per-JVM GC/safepoint log and process
RSS (harness+oracles+JVM included), and independent reachable-state
graphs at phase boundaries. Warmup uses another seed and a fresh gate;
the measurement gate starts empty of request history.

Primary criterion: at the 17 MiB reachable limiter-state envelope,
compare aggregate and late-cohort grants of wide hybrid, wide legacy
sketch and 524,288-slot-per-scope fixed exact. At 5 MiB compare narrow
hybrid, narrow legacy sketch and 131,072-slot fixed exact. Include
deadline FIFO dynamic and fixed as lifecycle baselines, and Caffeine
as an object-rich baseline. Dynamic exact peak array payload may exceed
the graph snapshot. No claim of hard JVM RSS equality.

The 4x workload deliberately exceeds the provisioned state of some
controls, exposing overflow behavior. Compare per-phase grant utility,
late-cohort utility, live debt and recovery; do not rank p99/p99.9 at
unmatched utility as a speedup. Dedicated timing uses same-socket
physical CPU affinity, fresh JVMs and warmups. It is not open-loop
admission under wall-clock or network latency. The exact synchronized
wave controls use a coarse lock around the whole transaction; that is
not an optimal concurrency claim.

See `formal/hybrid/README.md` for the proof boundary. No paid-run
results belong in the local evidence directory until retrieved and
verified from the private dedicated lab.
