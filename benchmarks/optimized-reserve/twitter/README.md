# Twitter cache replays

Run `python3 audit.py` for the aggregate checks. See the parent directory for
reproduction. The [protocol](https://github.com/amrith92/admission-bench/blob/d79ea3dd0ab136729679fae6cf5a0476b68d01cb/PROTOCOL.md)
describes the four March 2020 Twitter samples, upstream licence, score and
policy mapping. Credit to Juncheng Yang, Yao Yue and K. V. Rashmi, OSDI 2020.
No raw trace is distributed here. Each digest covers one million records in
order, encoded as big-endian 64-bit scheduled ns and two 32-bit dense IDs
for client and key. The raw byte parser and Java loader agreed on all four.

Each logical profile includes the exact token balance, dense GCRA and
serialized Bucket4j with Caffeine controls. We use the upstream primary
and tight limits. The additional mixed profile uses rates 1000, 320, 400
and 1250 for 001, 002, 003 and 006, bursts of a tenth of each, tenant 8/2
and account 1/1. All three dimensions blocked offers on every mixed trace.
The counts overlap. No service budget blocked any primary offer.

Both reserve variants matched every reference decision in 11 of the 12
trace and policy combinations across three seeded placements. All three
controls agreed in all 12. Neither safety audit found an illegal grant.
Every adapter is single-caller here. Synthetic budgets and subsecond
spacing preclude claims about actual production throttling.

Primary cluster006 exposed the difference. With seed 17 the optimized
configuration missed 7,270 reference grants and made 5,760 different legal
grants. Against its own grant history it refused 4,941 eligible requests.
Of those, 1,217 followed a prior eligible refusal for that key without an
intervening grant. These are events. The dense control needed 1,091,720
reachable bytes, less than either reserve at 1,109,608. Dense assumes a
known ID universe. The input dictionaries are outside the measured graphs.

The separate size study adds a single-thread counter to both arms.
At 16,384 positions it reproduced every logical score and counted
35,319–35,789 spills. At 32,768, spills fell to 0–2 and eligible denials
to 0–11. This costs 128 KiB more. Doubling again removed all spills and
left the same eligible denials. A spill counts a write to the fallback.
It does not imply one refusal.

The four paced rows use scheduled time for decisions and real time for
completion latency. Only cluster006 was paced. The optimized p99.9 was
lower in both pairs but its largest delay in one was 4.24 ms against
1.95 ms. These are two single-caller pairs on a shared VM, with reversed
order and no confidence interval. No competitor timing claim follows.
