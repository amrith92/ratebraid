# Why more frequent sweeps did little for admission

The route switches every 30 seconds. Single-token route debt takes
64 seconds to recover. At the third switch the first cohort's oldest
debits have four seconds left. Traffic can fill the new route's overflow
sketch before the earlier exact records start expiring.

These supplemental runs used the same shared host, Java 21, one CPU
and seeds 82–84. They are separate from the main study. Apply
`periodic.patch` to 4a432a2 and use the shared-pool driver with
`--engines packed,compact,shared,shared-16,wide --seeds 82,83,84 --shapes overlap,overlap-periodic --cpu 2`.
The periodic variant spreads exactly the same registry-check budget
over 120 maintenance calls, one every 100 ms of replay time.
The original runs one sweep at phase start. Both charge maintenance
separately. The 40 JVMs processed 14.4 million measured offers.

| Packed layout, phase 3 | Phase start | Periodic |
|---|---:|---:|
| Median free pages at end | 0 | 1,428 |
| Median pages returned by explicit sweeps | 0 | 1,547 |
| Median grants / oracle | 6.725% | 6.720% |
| Median sweep time, ms | 9.72 | 45.54 |

The additional `diagnostic.patch` applies independently to the same
commit and includes the periodic change. It records the failing
constraints in the single-threaded runner. Run `SharedPoolReplay packed`
with each shape, seed and `time` as arguments. The diagnostic rows go to
stderr. These six runs are excluded from latency and graph measurements.
The phase column is zero-based.

In the third phase every legal denial occurred with a route miss
whose conservative estimate blocked admission. No other constraint
blocked those requests. With periodic sweeps, 61,741–61,845 legal
denials per seed occurred with at least one free arena page.
The exact-credit oracle follows actual grants for this classification.
Fresh storage helps only once the local overflow estimate permits a
new admission. Reusing a slot cannot safely erase that estimate.
This is a different failure mode from unused positions in mapped pages.
