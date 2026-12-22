# Evidence for the admission control essays

## Who may spend the last permit?

[Figure 11](assets/12-shares.svg) shows a shared Redis ledger, four fixed shares and a trial allocator that revises the refill rates every half second. The three arrangements served 60,480, 42,060 and 50,204 offers out of 80,000. Immediately after the crowd moved, the revised allocation did worse than fixed shares. The [allocation study](allocation/) includes the [per-trial summary](allocation/raw/summary.csv), compressed event records, memory and failure trials, scripts and proof checks. These synthetic experiments use one shared host. The reallocation code is experimental.

## Who was refused a second time?

The [return study](return/) covers the original cohorts, diagnostic overlays and the separate four-caller [warehouse pressure run](return/raw/pressure100.csv). The historical overlays predate the [retry-aware reserve](https://github.com/amrith92/ratebraid/pull/51) and [protected hints](https://github.com/amrith92/ratebraid/pull/52). See the [integrated reserve trials](https://github.com/amrith92/ratebraid/tree/87deb153ea7ca627953b8d3b2385a31d994243aa/benchmarks/retry-reserve) and the [Twitter replay](https://github.com/amrith92/ratebraid/tree/97daf5e1e0d953088b4d715f0fdc2301a91abb87/benchmarks/optimized-reserve/twitter) for later versions.

### An invitation to other limiter authors

In the original [Admission Bench replay](https://github.com/amrith92/admission-bench/blob/d79ea3dd0ab136729679fae6cf5a0476b68d01cb/logical.csv) of cluster006, Ratebraid missed 7,163 of the reference’s 373,624 approvals. The dense table missed none. If you maintain a limiter outside this project, would you [add an adapter of your own](https://github.com/amrith92/admission-bench#add-a-limiter) and try the same requests? Please include the full results, including the cases you lose, and describe any changes required to charge all three budgets together.

### Check both studies

From this directory with Python 3.11 or newer and Z3 on PATH or its shared library installed, run the following. Leave assertions enabled. These commands read the recorded trials and require no running Redis instance.

    sha256sum -c SHA256SUMS
    (cd allocation && python3 audit.py && python3 tables.py)
    python3 return/check.py
    python3 allocation-figure.py
    sha256sum -c SHA256SUMS

Use a fresh working copy for new trials. The two study READMEs list the historical dependencies and policy assumptions. Changing a caller's schedule or arrival order can change the result.

## Who got through on ten megabytes?

[Figure 9](assets/10-matched.svg) compares two million eligible requests after prefill. A quarter of the accounts change in each wave. The [extra memory run](headroom/table.md) asks how much difference another 4.5 MB makes to the dense exact table. It admitted all two million at 14.5 MB. This was one tested budget, with a smaller exploratory screen described in [headroom](headroom/README.md).

### Check the published measurements

Run from this directory with Python 3.11 or newer, assertions enabled and LF line endings.

    sha256sum -c SHA256SUMS
    python3 verify-matched.py
    python3 headroom/check.py
    python3 matched-figure.py
    sha256sum -c SHA256SUMS

The first Python command rebuilds the wave tables from [the recorded runs](matched/), including the 8 s and 4 s trials. The second checks the [eight extra waves](headroom/raw/) against their trace controls and the [printed results](headroom/table.md). The last rebuilds the SVG using just the drawing helpers from the essay. Read the decision and scheduled-arrival percentiles separately. A small decision time says little about the time spent waiting.

### Run new trials

Use a separate working copy. Follow the [matched setup](matched/README.md) and [headroom replay](headroom/README.md). Both use the historical staged build and experimental tag variants. The [integrated backend study](../compacting-tags/) uses a different workload. Do not pool their samples. These are single-caller runs on a shared VM with a nonbinding service budget. Reachable gate bytes exclude the workload and JVM overhead. The 100M dense footprint is a projection. The included quotient and compaction summaries are controls for the audit scripts.
