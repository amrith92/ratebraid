# Who got through on ten megabytes?

[Figure 9](assets/10-matched.svg) compares two million eligible requests after prefill. A quarter of the accounts change in each wave. The [extra memory run](headroom/table.md) asks how much difference another 4.5 MB makes to the dense exact table. It admitted all two million at 14.5 MB. This was one tested budget, with a smaller exploratory screen described in [headroom](headroom/README.md).

## Check the published measurements

Run from this directory with Python 3.11 or newer, assertions enabled and LF line endings.

    sha256sum -c SHA256SUMS
    python3 verify-matched.py
    python3 headroom/check.py
    python3 matched-figure.py
    sha256sum -c SHA256SUMS

The first Python command rebuilds the wave tables from [the recorded runs](matched/), including the 8 s and 4 s trials. The second checks the [eight extra waves](headroom/raw/) against their trace controls and the [printed results](headroom/table.md). The last rebuilds the SVG using just the drawing helpers from the essay. Read the decision and scheduled-arrival percentiles separately. A small decision time says little about the time spent waiting.

## Run new trials

Use a separate working copy. Follow the [matched setup](matched/README.md) and [headroom replay](headroom/README.md). Both use the historical staged build and experimental tag variants. The [integrated backend study](../compacting-tags/) uses a different workload. Do not pool their samples. These are single-caller runs on a shared VM with a nonbinding service budget. Reachable gate bytes exclude the workload and JVM overhead. The 100M dense footprint is a projection. The included quotient and compaction summaries are controls for the audit scripts.
