# Which accounts came back?

These are experiments on a supplied clock. Only the pressure run uses the integrated limiter without diagnostic changes. The single-caller overlays are research code for one fixed policy, with no lifecycle transitions. They must stay off the production classpath.

## Audit

Run `python3 check.py` here with Python 3.11+, assertions enabled and either Z3 on PATH or libz3 installed. In each diagnostic row the audit prints the initially refused cohort still denied on that particular pass, then a slash and the total refused, summed over three salts. A first-pass miss which subsequently got through can be refused again. The counter does not measure a consecutive streak.

* `raw/r-*.csv` includes early and immediate duplicate checks. A row is emitted only after all expected refusals pass. `raw/plain-*.csv` has no added checks. Each replay starts with an empty gate. All scored offers are eligible. The account permits one use per 64 s. The service permits ten million/s with a burst of two million. No top-ups.
* `false` and `diagnostic` use fixed fingerprints. `true` changes the fingerprint with the virtual permit window and looks back one window. `reserve` marks a tag on a live match, then tries to put a future legal grant in a spare exact slot. `owner` keeps that copy authoritative until displaced. Its assumptions include a single writer and a single representation for the selected account. These variants return only a Boolean outcome to the driver. They do not implement production retry times.
* The 24-bit hint combines eight directory bits and sixteen tag bits. The tag's low seven bits choose a slot in that stripe. Full keys and fractional deadlines live independently of the hint. A later mark may overwrite a hint. It cannot displace an unexpired exact owner. Direct mode uses 64 stripes, 128 slots apiece, and 1,135,408 main positions instead of 1,156,720. In this trace 1/64 permit per second is exactly representable in the time units used by the side array. The code aborts outside its tested range.
* `raw/pressure100.csv` contains one run. Latencies are nanoseconds, with nearest-rank order statistics over the one million primary offers only. `timedNs` sums elapsed primary rounds including dispatch and barriers. Neither is time from scheduled arrival. `w0` through `w3` count wins per caller. A successful exit requires all per-round assertions in Pressure.java. Initial fill and serial debit checks are separate. `stillAvailable` counts direct account grants immediately after failed three-way calls with the service empty. A failed follow-up is ambiguous in an approximate ledger.
* `proof/check.py` checks small transition models with explicit assumptions. The two SAT cases deliberately remove a necessary safeguard. The mask log records a separate execution of the integrated implementation test. Neither analysis proves the overlays or the concurrent Java program correct.

## Recreate

Use a clean checkout of [the tested source](https://github.com/amrith92/ratebraid/tree/da90fe1fc8e51a3189b1f220dbf8af086ba6390c), Bash, Python 3, Git and JDK 21. Give the JVM space for a 2,350 MiB heap. From this directory run

    export RB_REPO=/absolute/path/to/ratebraid
    bash launch.sh diagnostics
    bash launch.sh pressure

Each invocation writes to a separate fresh directory. The launcher builds the core test classpath using Gradle unless CORE_CP is set to an absolute test runtime classpath. The recorded runs used the four integrated class overrides (PermitLedger, RatebraidLimiter, QuotientLedger, IndexedOverflow), the core and YAML jars identified in ../matched/original-environment.txt and the test class for the mask check. The Java mask test ran via a standalone wrapper. CheckMask.java calls its block method directly. No jar is redistributed.

Replay keys use seed 331. The overlays seed tag and exact placement salts with 17, 31 and 73. Fallback salts may vary. The pressure experiment uses seed 229 and ordinary randomized salts. Size.of measures the reachable gate graph including actual batch workspaces. Static instrumentation, the request generator, executor, measurement buffers, class metadata and unrelated heap are outside that count. Timing is from one shared VM with other work in progress. Do not infer a sustainable request rate or rank implementations from this trial.
