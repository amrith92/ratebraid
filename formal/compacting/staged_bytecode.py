"""Bounded, normal-return model checking of actual javac stagedBatch and prepareKeys.

Invoke with a path to core/build/classes/java/main. No classpath instrumentation.
The interpreter rejects unknown instructions and calls on explored paths. This
abstracts callee bodies, JVM exceptions, scheduling and lock implementation.
"""
import itertools
import re
import subprocess
import sys

if not __debug__:
    raise SystemExit("assertions required")
limiter = "io.ratebraid.core.RatebraidLimiter"
dump = subprocess.check_output([
    "java", "-XX:ActiveProcessorCount=1", "-XX:TieredStopAtLevel=1",
    "-m", "jdk.jdeps/com.sun.tools.javap.Main", "-c", "-p", "-classpath", sys.argv[1], limiter
], text=True)


def method(name):
    body = dump.split("private long " + name + "(", 1)[1].split("Code:", 1)[1].split("\n\n", 1)[0]
    code = {}
    for line in body.splitlines():
        match = re.fullmatch(r"\s*(\d+):\s+(\w+)(.*)", line)
        if match:
            pc, op, tail = match.groups()
            arg, _, detail = tail.partition("//")
            detail = detail.partition(":")[0].split(".")[-1].split()[-1:] or [""]
            code[int(pc)] = (op, arg.strip(), detail[0])
    return code, dict(zip(code, list(code)[1:]))


methods = {name: method(name) for name in ("stagedBatch", "prepareKeys")}
arity = dict(acquireTargets=2, releaseTargets=2, effectiveNow=2, snapshot=2, acquireStage=2,
             prepareKeys=5, sameKey=2, advanceLedger=6, prepareTarget=4, prepare=5, max=2,
             commit=3, unlock=1, recordLocalPermits=3, record=3)


def run(name, local, invoke):
    code, next_pc = methods[name]
    s = []
    pc = 0
    for _ in range(2048):
        op, arg, member = code[pc]
        if op == "lreturn":
            assert len(s) == 1
            return s.pop()
        target = next_pc[pc]
        if op.startswith(("aload", "iload", "lload")):
            s.append(local[int(arg or op[-1])])
        elif op.startswith(("astore", "istore", "lstore")):
            local[int(arg or op[-1])] = s.pop()
        elif op.startswith(("iconst_", "lconst_")):
            s.append(int(op[-1]))
        elif op == "aaload":
            i, a = s.pop(), s.pop()
            assert 0 <= i < len(a)
            s.append(a[i])
        elif op == "getfield":
            s.append(s.pop()[member])
        elif op in ("isub", "lcmp"):
            b, a = s.pop(), s.pop()
            s.append(a - b if op == "isub" else (a > b) - (a < b))
        elif op == "iinc":
            idx, delta = map(int, arg.split(","))
            local[idx] += delta
        elif op in ("ifeq", "ifne", "ifle", "iflt", "if_icmpge", "if_acmpeq", "goto"):
            if op == "goto":
                jump = True
            elif op.startswith("if_"):
                b, a = s.pop(), s.pop()
                jump = a >= b if op == "if_icmpge" else a is b
            else:
                a = s.pop()
                jump = {"ifeq": a == 0, "ifne": a != 0, "ifle": a <= 0, "iflt": a < 0}[op]
            if jump:
                target = int(arg)
        elif op in ("invokestatic", "invokevirtual"):
            n = arity[member]
            args = s[-n:]
            del s[-n:]
            value = invoke(member, *args)
            if value is not None:
                s.append(value)
        else:
            raise AssertionError((name, pc, op))
        pc = target
    raise AssertionError("interpreter step bound")


def scenario(keys, shared, before, joined, after, root_retry):
    # Duplicate adjacent keys share a ledger. Distinct keys can also share a stripe.
    ledgers = [{"lock": i, "time": None} for i in range(len(keys)+1)]
    unique = list(dict.fromkeys(keys))
    root = len(keys)
    targets = [dict(key=k, probe=i, ledger=ledgers[0 if shared and k != root else k],
                    policyLedger=dict(staticRate=1, staticBurst=1)) for i, k in enumerate((*keys, root))]
    owner = dict(allocation="static", estimator="local")
    paid, probes, held = [], {}, set()
    linearized = False

    def prepare(t, key, probe):
        assert t is targets[probe]["ledger"] and key == targets[probe]["key"]
        assert "keys" in held
        if key == root:
            assert "root" in held and t["time"] == joined
            return root_retry
        assert t["time"] in (0, joined)
        probes[probe] = t["time"]
        return (after if t["time"] == joined else before)[key]

    def call(fn, *args):
        nonlocal linearized
        a = args
        if fn == "acquireTargets":
            assert not held and a == (targets, root)
            held.add("keys")
        elif fn == "releaseTargets":
            assert held == {"keys"} and a == (targets, root)
            held.remove("keys")
        elif fn == "acquireStage":
            assert held == {"keys"} and a[1] is ledgers[root]
            held.add("root")
        elif fn == "unlock":
            assert a[0] == root
            held.remove("root")
        elif fn == "effectiveNow":
            return max(a[1], joined if a[0] is ledgers[root] else 0)
        elif fn == "snapshot":
            return "static"
        elif fn == "prepareKeys":
            return run(fn, dict(zip((0, 1, 2, 3, 5), a)), call)
        elif fn == "advanceLedger":
            a[1]["time"] = a[4]
        elif fn == "sameKey":
            return int(a[0]["key"] == a[1]["key"])
        elif fn == "prepareTarget":
            t = a[0][a[1]]
            return prepare(t["ledger"], t["key"], t["probe"])
        elif fn == "prepare":
            return prepare(a[0], a[1], a[4])
        elif fn == "max":
            return max(a)
        elif fn == "commit":
            ledger, key, probe = a
            assert ledger is targets[probe]["ledger"] and key == targets[probe]["key"]
            if key == root:
                assert not paid and held == {"keys", "root"}
                assert all(probes.get(keys.index(k)) == joined for k in unique)
                linearized = True
            else:
                assert linearized and held == {"keys"} and probes[probe] == joined
            paid.append(key)
        elif fn == "recordLocalPermits":
            return "observation"
        elif fn != "record":
            raise AssertionError(fn)

    retry = run("stagedBatch", {0: owner, 1: targets, 2: root, 3: 0}, call)
    expected = max(*after, root_retry)
    assert not held and retry == expected
    assert paid == ([] if expected else [root, *unique]), (keys, before, after, paid)


def check():
    count = 0
    for n in range(1, 5):
        for increments in itertools.product((0, 1), repeat=n-1):
            keys = [0, *itertools.accumulate(increments)]
            for shared, joined, root in itertools.product((False, True), (0, 1), (0, 11)):
                for before in itertools.product((0, 7), repeat=keys[-1]+1):
                    states = itertools.product((0, 7), repeat=len(before)) if joined else (before,)
                    for after in states:
                        scenario(keys, shared, before, joined, after, root)
                        count += 1
    print("staged bytecode scenarios", count)


if __name__ == "__main__":
    check()
