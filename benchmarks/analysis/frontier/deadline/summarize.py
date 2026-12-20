"""Rebuild all published summaries. Standard library only. Run without -O."""
import csv
from pathlib import Path
from statistics import mean, stdev
from sys import argv

if not __debug__:
    raise RuntimeError("Replay validation requires assertions enabled")
root = Path(argv[1])
out = root / "results"
out.mkdir(exist_ok=True)


def read(name):
    with (root / "raw" / (name + ".csv")).open() as stream:
        return [{k: int(v) if v.lstrip("-").isdigit() else v for k, v in row.items()}
                for row in csv.DictReader(stream)]


def write(name, rows):
    with (out / (name + ".csv")).open("w", newline="") as stream:
        w = csv.DictWriter(stream, rows[0].keys(), lineterminator="\n")
        w.writeheader()
        w.writerows(rows)


def ci(values):
    assert len(values) == 8
    delta = 2.364624251 * stdev(values) / 8**.5
    m = mean(values)
    return dict(mean=round(m, 4), low=round(m-delta, 4), high=round(m+delta, 4))


def summarize(name):
    cross = name == "cross"
    prefix = "cross-" if cross else ""
    arms = ("global0 global10 local0 local10 global0cut global10cut local0cut local10cut".split()
            if cross else "uncut fixed none quality proof pressure purge combined".split())
    fields = ("sourceLate noCredit pressure full ownerLate service key debt reserve "
              "onTime lateGrant onTimeTicket lateTicket").split()
    blocks, counts, samples = [], [], {}
    for fork in range(8):
        raw = read(f"{name}-{fork}")
        assert len(raw) == 48
        for arm in arms:
            data = [x for x in raw if x["arm"] == arm]
            assert len(data) == 6
            assert {(x["group"], x["owner"]) for x in data} == {
                (g, o) for g in ("verified", "open", "bot") for o in range(2)}
            for x in data:
                assert all(x[k] >= 0 for k in fields)
                assert 0 <= x["arrivedInTime"] <= x["offered"]
                assert x["onTime"] + x["onTimeTicket"] <= x["arrivedInTime"]
                assert x["fork"] == fork and x["offered"] == sum(x[k] for k in fields)
                assert x["sourceLate"] == (0 if (not arm.endswith("cut") if cross else arm == "uncut") else x["offered"]-x["arrivedInTime"])
                if arm not in ("proof", "pressure", "combined"):
                    assert not x["noCredit"]
            for o in range(2):
                owner = [x for x in data if x["owner"] == o]
                p = 2 if arm in ("pressure", "purge", "combined") else 0
                assert sum(100*x["pressure"] - p*x["offered"] for x in owner) <= 0
            for k in ("pos", "senderNs", "drainedNs"):
                assert len({x[k] for x in data}) == 1
            def total(k, group="all"):
                return sum(x[k] for x in data if group == "all" or x["group"] == group
                           or (group == "good" and x["group"] != "bot"))
            assert total("offered", "verified") == 680000 and total("offered", "open") == 120000
            assert total("offered", "bot") == 3200000
            for group in ("good", "bot", "verified", "open"):
                counts.append(dict(fork=fork, arm=arm, group=group,
                                   **{k: total(k, group) for k in ["offered", "arrivedInTime"] + fields}))
            timely = total("onTime", "good") + total("onTimeTicket", "good")
            late = total("lateGrant", "good") + total("lateTicket", "good")
            queued = total("offered") - sum(map(total, fields[:4]))
            sender = data[0]["senderNs"] / 1e9
            drained = data[0]["drainedNs"] / 1e9
            assert drained >= sender >= 1.9999995
            metrics = dict(timely=timely, timelyPct=timely/8000, timelyRps=timely/drained,
                           unaidedTimely=total("onTime", "open"), late=late, granted=timely+late,
                           attackerTimely=total("onTime", "bot")+total("onTimeTicket", "bot"),
                           senderRps=4000000/sender, withinRps=total("arrivedInTime")/sender,
                           queuedRps=queued/sender, selectedRps=(queued-total("ownerLate"))/drained,
                           generatorP99us=max(x["generator99"] for x in data)/1000,
                           ageP99us=max(x["queueAge99"] for x in data)/1000,
                           grantP99us=max(x["grant99"] for x in data if x["group"] != "bot")/1000)
            if cross:
                metrics["residenceP99us"] = max(x["residence99"] for x in data)/1000
            metrics["unaidedGranted"] = total("onTime", "open")+total("lateGrant", "open")
            metrics.update(verifiedTimely=total("onTime", "verified")+total("onTimeTicket", "verified"),
                           openTicketTimely=total("onTimeTicket", "open"),
                           earlyGood=sum(total(k, "good") for k in fields[:5]),
                           generatorLateGood=800000-total("arrivedInTime", "good"))
            assert timely == metrics["verifiedTimely"] + metrics["unaidedTimely"] + metrics["openTicketTimely"]
            samples[arm, fork] = metrics
            blocks.append(dict(fork=fork, arm=arm, pos=data[0]["pos"],
                               **{k: round(v, 5) for k, v in metrics.items()}))
    for fork in range(8):
        assert {x["pos"] for x in blocks if x["fork"] == fork} == set(range(8))
    for arm in arms:
        assert {x["pos"] for x in blocks if x["arm"] == arm} == set(range(8))
    write(prefix+"blocks", blocks)
    write(prefix+"dispositions", [dict(arm=a, group=g,
           **{k: sum(x[k] for x in counts if x["group"] == g and x["arm"] == a)
              for k in ["offered", "arrivedInTime"]+fields})
           for a in arms for g in ("good", "bot", "verified", "open")])
    comparisons = [("fixed","uncut"), ("none","fixed"), ("quality","none"), ("quality","fixed"),
                   ("proof","quality"), ("pressure","proof"), ("purge","quality"),
                   ("combined","pressure"), ("combined","purge"), ("combined","quality"), ("combined","fixed")]
    if cross:
        comparisons = [(arms[i], arms[i-bit]) for bit in (1, 2, 4) for i in range(8) if i & bit]
        effects = []
        for bit, label in ((1, "floor10-0"), (2, "local-global"), (4, "expiry-on-off")):
            for k in metrics:
                values = [mean(samples[arms[i], j][k]-samples[arms[i-bit], j][k]
                               for i in range(8) if i & bit) for j in range(8)]
                effects.append(dict(effect=label, metric=k, **ci(values)))
        write("effects", effects)
    # Leave one JVM out. Do not treat requests in a shared JVM as independent.
    stability = []
    for metric in ("timely", "attackerTimely", "earlyGood", "unaidedTimely", "granted"):
        diffs = []
        for j in range(8):
            if cross:
                delta = mean(samples[arms[i+4], j][metric] - samples[arms[i], j][metric] for i in range(4))
            else:
                delta = samples["fixed", j][metric] - samples["uncut", j][metric]
            diffs.append(delta)
        omitted = [(sum(diffs)-v)/7 for v in diffs]
        stability.append(dict(metric=metric, positive=sum(v>0 for v in diffs),
                              negative=sum(v<0 for v in diffs), minLeaveOneOut=round(min(omitted), 2),
                              maxLeaveOneOut=round(max(omitted), 2), **ci(diffs)))
    write(prefix+"expiry", stability)
    write(prefix+"intervals", [dict(arm=a, minus=b, metric=k,
          **ci([samples[a, i][k] - (samples[b, i][k] if b else 0) for i in range(8)]))
          for a, b in [(a, "") for a in arms] + comparisons for k in metrics])


summarize("block")
if "--primary" not in argv:
    summarize("cross")

quality = read("quality")
assert len(quality) == 960
by_window = []
for leak in (1, 10):
    for censor in (0, 50):
        for w in range(10):
            for floor in (0, 10, -1):
                xs = [x for x in quality if (x["leak"],x["censor"],x["window"],x["floor"]) ==
                      (leak,censor,w,floor)]
                assert {x["seed"] for x in xs} == set(range(8))
                assert all(0 <= x["used"] <= 15 and x["vg"]+x["og"] <= x["grants"] <= 12800 for x in xs)
                good = [(x["vg"]+x["og"])/128 for x in xs]
                by_window.append(dict(leak=leak, censor=censor, window=w, verifiedBots=xs[0]["compromised"],
                       floor=floor, used=mean(x["used"] for x in xs),
                       unaided=round(mean(x["unaided"] for x in xs)/128, 4), **ci(good)))
write("quality", by_window)
if "--primary" in argv or "--queue" in argv:
    raise SystemExit


def renewal(rows, days):
    assert len(rows) == days*4
    for d in range(1, days+1):
        day = [x for x in rows if x["day"] == d]
        assert {x["owner"] for x in day} == set(range(4))
        assert sum(x["incumbents"] for x in day) == 100_000_000
        assert sum(x["spare"] for x in day) == 5_000_000
        assert sum(x["offered"] for x in day) == 10_000_000
        for x in day:
            assert x["incumbents"] + x["spare"] == 26_250_000
            assert 0 <= x["witness"] <= x["miss"] <= x["incumbents"]
            assert 0 <= x["added"] <= x["offered"] - x["denied"]
            assert x["live"] <= x["spare"] and x["added"] <= x["spare"]
            assert x["guarded"] in ("true", "false")
            assert 0 <= x["other"] <= x["miss"]
            assert x["witness"] <= x["evicted"] and x["witness"]+x["other"] == x["miss"]


def totals(xs):
    return dict(**{k: sum(x[k] for x in xs) for k in (
        "incumbents", "spare", "offered", "added", "denied", "miss", "evicted", "witness", "other", "retries")},
        minHour=min(x["minHour"] for x in xs), maxHour=max(x["maxHour"] for x in xs))


ten, swap = read("ten"), read("swap")
renewal(ten, 10)
renewal(swap, 4)
for x in swap:
    y, = [z for z in ten if z["day"] == x["day"] and z["owner"] == x["owner"]]
    assert x["guarded"] != y["guarded"]
    assert (x["guarded"] == "true") == (x["owner"] < 2)
    assert all(x[k] == y[k] for k in ("incumbents", "spare", "offered"))
rows = []
for trial, data, length in (("ten", ten, 10), ("matched", [x for x in ten if x["day"]<=4]+swap, 4)):
    for d in range(length+1):
        for guarded in ("false", "true"):
            group = [x for x in data if x["guarded"] == guarded and (d == 0 or x["day"] == d)]
            rows.append(dict(trial=trial, day=d, guarded=guarded, **totals(group)))
write("renewals", rows)
h = read("headroom")
assert len(h) == 12 and sum(x["incumbents"] for x in h) == 300_000_000
write("headroom", [dict(held=16, **{k: sum(x[k] for x in h) for k in (
    "incumbents", "renewed", "offered", "added", "placementDenied", "retryChecks")})])
grace = read("grace")
renewal(grace, 2)
assert all(x["guarded"] == "true" for x in grace)
paired = [x for x in ten + swap if x["day"] <= 2]
write("grace", [dict(arm=arm, **totals(data)) for arm, data in (
    ("control", [x for x in paired if x["guarded"] == "false"]),
    ("grace", grace), ("graceAndOne", [x for x in paired if x["guarded"] == "true"]))])

def population(xs):
    return sorted(tuple(x[k] for k in ("day", "owner", "incumbents", "spare", "offered")) for x in xs)


for guarded in ("false", "true"):
    assert population([x for x in paired if x["guarded"] == guarded]) == population(grace)

# The guard is exclusive. Hold the renewal delay fixed and vary grace by one ns.
lag_rows = []
for nanos in (1_000_000, 1_000_001):
    data = read(f"lag-{nanos}")
    renewal(data, 2)
    assert all(x["guarded"] == "true" for x in data)
    config = (root / "checks" / f"lag-{nanos}.log").read_text().splitlines()[0]
    assert config == f"days=2 lagNs=1000000 graceNs={nanos} graceOnly=true swap=false"
    assert population(data) == population(grace)
    lag_rows.append(dict(lagNs=1_000_000, graceNs=nanos, **totals(data)))
write("lag", lag_rows)
