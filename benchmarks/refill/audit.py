#!/usr/bin/env python3
"""Recheck the byte logs independently. Only the Python standard library required."""

import struct, csv, sys, statistics, math, hashlib
from pathlib import Path
from collections import defaultdict, Counter
from contextlib import ExitStack

if not __debug__:
    raise RuntimeError("Enable assertions for the replay audit")
U = 10**9
RATE = 1666666666


def take(f, fmt):
    fmt = ">" + fmt
    return struct.unpack(fmt, f.read(struct.calcsize(fmt)))


def read(f, epoch, node, n):
    e, who, count, *stats = take(f, "iii9q")
    assert (e, who, count) == (epoch, node, n)
    waves = []
    for _ in range(count):
        num, q, code, opening, ex, im, late, last, extra = take(f, "iiii5q")
        raw = f.read(num * 13)
        assert len(raw) == num * 13
        waves.append((q, code, opening, ex, im, late, last, extra, list(struct.iter_unpack(">hh?q", raw))))
    return stats, waves


def quant(arr, q):
    return sorted(arr)[math.ceil(q * len(arr)) - 1] / 1000 if arr else None


def write(path, data):
    with open(path, "w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(data[0]))
        w.writeheader()
        for r in data:
            w.writerow({k: round(v, 6) if isinstance(v, float) else v for k, v in r.items()})


def run(root, partial=False, continuous=False):
    dest = Path(root)
    allrows = []
    ids = {}
    grid = []
    seen = set()
    for sub in sorted(dest.glob("f[0-9]*")):
        with open(sub / "cases.csv") as cf:
            cases = list(csv.DictReader(cf))
        if len(cases) != (32 if continuous else 36):
            if partial:
                continue
            raise ValueError(sub)
        with ExitStack() as handles:
            streams = [handles.enter_context(open(sub / f"node{i}.bin", "rb")) for i in range(2)]
            for case in cases:
                epoch, n, period = map(int, (case["epoch"], case["waves"], case["period_us"]))
                prof, mode = case["profile"], case["mode"]
                pair = [read(f, epoch, j, n) for j, f in enumerate(streams)]
                if case["fork"] == "0":
                    continue
                key = (sub.name, prof, mode, period)
                assert key not in seen
                seen.add(key)
                traces = hashlib.sha256()
                calls, flushes, redisbytes, status, moves, received, drops, waits, wait_ns = [
                    sum(x) for x in zip(*(p[0] for p in pair))
                ]
                assert received <= moves + status
                arr = []
                gr = []
                den = []
                own = []
                late = []
                maintenance = []
                ends = []
                counts = Counter()
                pool = gold = 100 * U if continuous else 0
                home = [50, 50]
                bonus = [0, 0]
                spilled = [0, 0]
                window = {"each": 1, "batch4": 4}.get(mode, 0)
                consumed = set()
                total = good = ref = ideal = 0
                dynamic = mode == "assist"
                reclaimed = mode == "reclaim"
                entitled = honored = quiet = served = short = worst = step_miss = 0
                prev_ex = [0, 0]
                prev_im = [0, 0]
                transfer = borrow = 0
                for w in range(n):
                    inc = 10 * U if continuous else min(100 * U, RATE * 61)
                    pool = min(100 * U, pool + inc)
                    gold = min(100 * U, gold + inc)
                    eligible = allowed = 0
                    cap = 0
                    by = []
                    local_snapshot = []
                    for side, (stats, waves) in enumerate(pair):
                        q, z, opening, ex, im, delay, end, extra, events = waves[w]
                        assert 0 <= delay <= end and end - delay < 10**9, (
                            "wall TTL hazard",
                            key,
                            w,
                            side,
                            end - delay,
                        )
                        late.append(delay)
                        maintenance.append(extra)
                        ends.append(end)
                        if continuous:
                            earned = 5 if w else 0
                            raw = home[side] + earned
                            home[side] = min(50, raw)
                            spilled[side] += raw - home[side]
                            bonus[side] = min(bonus[side], 50 - home[side])
                            unit = 12_200_000_000
                            assert ex % unit == im % unit == 0 and 0 <= im <= 50 * unit
                            if w and window and w % window == 0:
                                assert ex == min(50, spilled[side]) * unit
                                spilled[side] = 0
                            else:
                                assert ex == 0
                            if im:
                                boundary = w - 1 - (w - 1) % window
                                assert boundary > 0
                                assert (side, boundary) not in consumed
                                assert im <= pair[1-side][1][boundary][3]
                                consumed.add((side, boundary))
                                bonus[side] += im // unit
                            limit = home[side] + bonus[side]
                            assert limit <= 50
                            transfer += int(ex > 0)
                            borrow += ex // unit
                        elif dynamic:
                            other = pair[1 - side][1][w]
                            assert 10 <= z <= 90 and 10 <= opening <= 90
                            assert (
                                z == 50 - ex + im
                                and 0 <= prev_ex[side] <= ex
                                and 0 <= prev_im[side] <= im <= other[3]
                            )
                            assert opening + prev_ex[side] - 50 <= im
                            assert prev_im[side] <= opening + prev_ex[side] - 50
                            # Later receipts can be installed only during the single assist.
                            limit = z + ex - prev_ex[side]
                            assert opening <= limit <= 90
                            if limit > opening:
                                assert opening <= 50
                            if ex > prev_ex[side]:
                                transfer += 1
                            borrow += ex - prev_ex[side]
                            prev_ex[side] = ex
                            prev_im[side] = im
                        elif reclaimed:
                            assert opening == 50 and 0 <= ex <= 40 and 0 <= im <= 40 and z == 50 + im - ex
                            assert im in (0, pair[1 - side][1][w][3])
                            assert not (im and ex)
                            limit = 50 + im
                            borrow += ex
                            transfer += int(ex > 0)
                        else:
                            assert mode == "pooled"
                            limit = 0
                        cap += limit
                        # Different owners always have separate merchant/account sets.
                        mcount = Counter()
                        accounts = set()
                        passed = 0
                        accepted = 0
                        blocked = False
                        prev = delay
                        for m, a, ok, lat in events:
                            assert m // 64 == side and a // 16 == m and prev <= lat <= end
                            traces.update(struct.pack(">hhh", w, m, a))
                            prev = lat
                            total += 1
                            arr.append(lat)
                            own.append(lat - delay)
                            (gr if ok else den).append(lat)
                            if a in accounts:
                                counts["acc"] += 1
                                assert not ok
                            elif mcount[m] >= 5:
                                counts["mch"] += 1
                                assert not ok
                            else:
                                mcount[m] += 1
                                accounts.add(a)
                                passed += 1
                                # Eligible requests granted per owner must form a prefix.
                                if ok:
                                    assert not blocked
                                else:
                                    blocked = True
                            if ok:
                                accepted += 1
                        assert passed == q, (key, w, passed, q)
                        if mode != "pooled":
                            assert accepted <= min(limit, q)
                            if dynamic:
                                assert accepted == min(limit, q), (key, w, side, q, limit, accepted)
                                assert accepted <= z
                                assert z in (max(10, accepted), min(limit, max(50, accepted)))
                            if reclaimed:
                                assert accepted == min(limit, q)
                                assert ex == max(0, 50 - max(10, accepted))
                                assert im == 0 or accepted >= 50
                        entitlement = min(home[side], q)
                        if continuous:
                            if mode != "pooled":
                                assert accepted == min(limit, q)
                                bonus[side] -= accepted - entitlement
                            home[side] -= entitlement
                        entitled += entitlement
                        honored += min(entitlement, accepted)
                        worst = max(worst, entitlement - accepted)
                        short += int(accepted < entitlement)
                        if q < pair[1 - side][1][w][0]:
                            quiet += q
                            served += accepted
                            if prof == "step" and w >= 60:
                                step_miss += q - accepted
                        by.append(accepted)
                        eligible += q
                        allowed += accepted
                        local_snapshot.extend([q, accepted, limit if mode != "pooled" else ""])
                    if dynamic:
                        assert sum(prev_ex) - sum(prev_im) >= 0
                        assert sum(pair[j][1][w][1] for j in range(2)) + sum(prev_ex) - sum(prev_im) == 100
                    if reclaimed:
                        pending = sum(x[1][w][3] - x[1][w][4] for x in pair)
                        assert pending >= 0 and sum(x[1][w][1] for x in pair) + pending == 100
                    take_ref = min(eligible, gold // U)
                    if mode == "pooled":
                        assert allowed == take_ref, (key, w, allowed, take_ref)
                    assert allowed * U <= pool, (key, w, pool, allowed)
                    pool -= allowed * U
                    gold -= take_ref * U
                    grid.append(
                        dict(
                            fork=sub.name,
                            profile=prof,
                            period=period,
                            mode=mode,
                            wave=w,
                            pooled=take_ref,
                            admit=allowed,
                            **dict(
                                zip(
                                    ("eligible0", "grants0", "cap0", "eligible1", "grants1", "cap1"),
                                    local_snapshot,
                                )
                            ),
                        )
                    )
                    good += allowed
                    ref += take_ref
                    ideal += eligible
                tid = (sub.name, prof, period)
                digest = traces.hexdigest()
                assert ids.setdefault(tid, digest) == digest
                if mode == "pooled":
                    assert calls == total
                if mode != "pooled":
                    assert calls == flushes == redisbytes == 0
                if dynamic or reclaimed:
                    assert transfer == moves and waits <= 2 * n
                if continuous and mode != "pooled":
                    assert transfer == moves and len(consumed) == received and waits == 0
                    assert short == 0 and entitled == honored
                if reclaimed:
                    assert honored == entitled and short == 0 and step_miss == 0
                    assert status + moves <= 2 * n
                assert ref >= good and total == ideal + counts["acc"] + counts["mch"] and good == len(gr)
                frames = status + moves
                payload = redisbytes + 46 * frames
                r = dict(
                    profile=prof,
                    period=period,
                    mode=mode,
                    fork=sub.name,
                    epoch=epoch,
                    waves=n,
                    attempts=total,
                    grants=good,
                    account_blocks=counts["acc"],
                    merchant_blocks=counts["mch"],
                    pooled=ref,
                    util=100 * good / ref,
                    accept=100 * good / total,
                    arrival_rps=total * 1e6 / (n * period),
                    elapsed_ms=int(case["elapsed_ns"]) / 1e6,
                    drain_ms=max(0, int(case["elapsed_ns"]) / 1e6 - n * period / 1000),
                    p50=quant(arr, 0.5),
                    p99=quant(arr, 0.99),
                    p999=quant(arr, 0.999),
                    grant99=quant(gr, 0.99),
                    deny99=quant(den, 0.99),
                    node99=quant(own, 0.99),
                    start99=quant(late, 0.99),
                    close99=quant(maintenance, 0.99),
                    end99=quant(ends, 0.99),
                    entitled=entitled,
                    honored=honored,
                    isolation=100 * honored / entitled,
                    quiet_pct=100 * served / quiet if quiet else None,
                    short=short,
                    worst=worst,
                    step_miss=step_miss,
                    moved_units=borrow,
                    waits=waits,
                    wait_us=wait_ns / 1000,
                    calls=calls,
                    flushes=flushes,
                    status=status,
                    moves=moves,
                    recv=received,
                    drops=drops,
                    ctlframes=frames,
                    bytes=payload,
                    rpc_per_k=1000 * calls / total,
                    flush_per_k=1000 * flushes / total,
                    control_per_k=1000 * frames / total,
                    bytes_per_attempt=payload / total,
                    digest=digest,
                )
                allrows.append(r)
            for f in streams:
                assert f.read(1) == b""
    grouped = defaultdict(list)
    for d in allrows:
        grouped[d["profile"], d["period"], d["mode"]].append(d)
    rows = []
    for (prof, period, mode), ds in sorted(grouped.items()):
        row = dict(profile=prof, period=period, mode=mode, forks=len(ds))
        for k in ds[0]:
            if k in ["fork", "epoch", "digest"] or k in row:
                continue
            x = [d[k] for d in ds if d[k] is not None]
            row[k] = statistics.median(x) if x else None
            if x and k in [
                "p99",
                "grant99",
                "util",
                "quiet_pct",
                "isolation",
                "control_per_k",
                "bytes_per_attempt",
            ]:
                row[k + "_lo"] = min(x)
                row[k + "_hi"] = max(x)
        rows.append(row)
    profiles, groups = (6, 24) if continuous else (10, 30)
    assert len(grouped) == groups and all(len(ds) == len(ids) // profiles for ds in grouped.values())
    write(dest / "forks.csv", allrows)
    write(dest / "summary.csv", rows)
    write(dest / "waves.csv", grid)
    print(
        "OK:",
        len(allrows),
        "cases,",
        sum(d["attempts"] for d in allrows),
        "decisions,",
        sum(d["grants"] for d in allrows),
        "grants.",
    )
    print(
        "profile      us  mode     util%  p99_us min_p99 max_p99 grant99 node99  start99 calls/k ctrl/k B/offer"
    )
    for d in rows:
        print(
            "%-11s %4d %-9s %5.1f %7.1f %7.1f %7.1f %7.1f %7.1f %7.1f %6.1f %6.2f %6.2f"
            % tuple(
                d[k]
                for k in "profile period mode util p99 p99_lo p99_hi grant99 node99 start99 rpc_per_k control_per_k bytes_per_attempt".split()
            )
        )


if __name__ == "__main__":
    run(sys.argv[1], "--partial" in sys.argv, "--continuous" in sys.argv)
