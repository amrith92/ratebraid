# Redis and distributed allocation

This is an experimental adapter using public Ratebraid APIs. It is not part of the released library. See section P of the technical appendix for the measurements and limits. The harness starts only private loopback servers. It launches and stops real processes, including a forced termination of one synthetic worker.

## Files

* Owner.java wraps a staged exact quotient account and a pinned tenant budget. Its monitor owns the service and warehouse shares. A worker receives one envelope for its own boot identifier. A denied request can advance clocks but cannot consume any permit. An exception during publication must retire the worker. The harness treats it as a failed trial.
* allocate.lua publishes a single immutable vector of refill rates for a particular era and interval. The trusted dispatcher reports offer counts by partition and budget, including refused offers. Each allocation weights the preceding interval's counts plus one, rounds down and leaves any residual unassigned. Fixed burst ownership prevents accidental reissuance on a rate change. No token balance moves.
* central.lua checks the same four constraints with one HMGET and at most one HSET. Account fields are eight bytes, other fields are shorter. There is no eviction, background expiry or replication. Demand is drawn from a bounded universe. Never run this hash against unbounded input without a reclamation design.
* Worker.java is the loopback client and local owner process. trial.py is the trusted dispatcher and allocator client. It supplies the order, logical clock, canonical route, tenant, authority and process generation. It waits for each 10 ms batch before releasing the next one, even if late. The queue is implicit.
* Safety.java and test_server.py check Java and Lua against independent oracles. proof/ holds symbolic checks, an authority state explorer and recorded outputs. The earlier staged path checker is in the public repository.
* audit.py reads every result, checks each accepted account deadline and all three affected token budgets, reconstructs local allocations and decisions and checks denied central requests against the end of their tick. Equal-time Redis order between clients is not logged. The latter check is necessary and insufficient for full linearizability. No time sample is clipped. Quantiles use nearest rank.
* raw/ contains one JSON record and one compressed binary per trial. Each binary is a sequence of big-endian signed byte, unsigned 64-bit call nanoseconds and unsigned 64-bit scheduled-to-completion nanoseconds, in tick, owner and offer order. Codes are −1 unavailable, 0 refused and 1 admitted. Placeholders for dead workers have zero times. Arithmetic and histograms exclude unavailability from successful work and decision latency. All such offers count in the denominator. In summary.csv use shift, settled, reversal, adapted and back only for traffic, brief, long and after only for outage. Inspect events in the JSON for injected control durations in microseconds. Other timing fields in JSON are nanoseconds.
* memory.py fills one million simultaneous debts with a separate 128-second policy and larger exact tables. It pipelines Redis fills for sizing only. The four local owners still use the same grant protocol.

## Recorded environment and reproduction

Linux x86-64 shared AMD EPYC 7763 VM. OpenJDK 21.0.13.1, Serial GC, one active processor per JVM, four JVMs on CPUs 1 through 4. Redis 7.4.2 built with libc, standalone, localhost TCP with TCP_NODELAY. Python standard library, Java 21, Linux taskset and Z3 (executable or shared library) are required. All cases used a single host.

For a source build use [the merge revision](https://github.com/amrith92/ratebraid/tree/da90fe1fc8e51a3189b1f220dbf8af086ba6390c). Build the core classes and include their runtime dependencies. The recorded run used the compiled RatebraidLimiter, PermitLedger, IndexedOverflow and QuotientLedger classes from the integration study first on the classpath, then the core and YAML jars with hashes listed in ../matched/original-environment.txt. A fresh source build may have different object sizes.

Check the archive before regenerating files. Run from this directory.

    python3 audit.py

For a new experiment use an empty results directory and a temporary build directory. CORE_CP must be absolute, with the core classes and runtime dependencies separated by colons.

    export RB_REPO=/path/to/ratebraid
    export CORE_CP=/path/to/core/classes:/path/to/runtime/dependencies.jar
    export WORK=$(mktemp -d)
    export RESULTS=$(mktemp -d)
    export REDIS_SERVER=$(command -v redis-server)
    bash verify.sh
    python3 trial.py 333 334 335
    python3 follow.py
    python3 memory.py
    python3 audit.py

The original recorder used a 32-bit timing field during preflight. The field overflowed on a delayed run and that incomplete run was discarded. Recorded trials all use 64-bit timing fields. The three primary approaches ran in rotating order. The pipelined control and the light workload were added afterwards. The worker source includes that additional client path. The allocator, Java gate, central script, timing boundaries of the other arms and the traffic trace stayed the same.

## Required assumptions

The dispatcher is the sole authority for time, boot registration and stable partitioning. Each account belongs to exactly one tenant, and the tenant is the low two bits of the canonical key. Users cannot supply ticks, allocations or generations. There is one valid era. No owner can roll back, resume a retired process or start twice with the same identity. Fresh owners of existing partitions start with zero service and warehouse credit only after the previous process is known dead and the longest possible account and tenant debt has drained. A lease cannot fence an independent writer whose clock runs slowly. The process-death test has a one-second account horizon. The memory-only trace has a different horizon and never changes owners.

The Redis control record must not be restored to an earlier version. No automatic failover is assumed. A missing era fails closed. A stale but apparently valid replica can duplicate authority. The scheduler deliberately knows whether Redis is down, so the outage timings exclude detection, socket timeout and retry storms. Only completed saves are used to restore data. The study provides no clock synchronization, consensus service, secure transport, credential handling, idempotent receipt log or general resharding mechanism. Never point this test at a live deployment.

The reverse patches under provenance/ recover the pre-pipeline worker and driver used for the 27 primary trials. Apply both with patch -p0 in a fresh copy before compiling if the original code layout matters. Keep the current files for the pipeline and light-load controls. The Java gate, verification scripts and both Lua programs are the same in both phases. The summary retains every run, including long pauses. Run python3 tables.py after the audit to reproduce the latency tables in P.
