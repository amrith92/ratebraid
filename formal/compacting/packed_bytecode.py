"""Translate the compiled packing primitives into bit-vector and array terms.

Run on JDK 17+ with core/build/classes/java/main as the argument. Only the
straight-line subset used here is supported. Every array and the input word
are symbolic. Java array lengths and in-bounds indexes are separate obligations
in check.py. This does not model exceptions or racy array access.
"""
import re
import subprocess
import sys

from solver import solve

if not __debug__:
    raise SystemExit("assertions required")
text = subprocess.check_output([
    "java", "-XX:TieredStopAtLevel=1", "-XX:ActiveProcessorCount=1", "-m",
    "jdk.jdeps/com.sun.tools.javap.Main", "-c", "-p", "-classpath", sys.argv[1],
    "io.ratebraid.core.IndexedOverflow", "io.ratebraid.core.BlockOverflow"
], text=True)
retry = subprocess.check_output([
    "java", "-XX:TieredStopAtLevel=1", "-XX:ActiveProcessorCount=1", "-m",
    "jdk.jdeps/com.sun.tools.javap.Main", "-c", "-p", "-classpath", sys.argv[1],
    "io.ratebraid.core.IndexedOverflow$RetryStripe"
], text=True)
for dump, width in ((text, 40), (retry, 34)):
    assert re.search(r"int timeBits\(\);\s+Code:\s+0:\s+bipush\s+" + str(width) + r"\s+2:\s+ireturn", dump)
prelude = """(set-logic QF_AUFBV)
(declare-const i (_ BitVec 32))
(declare-const v (_ BitVec 64))
(declare-const origin (_ BitVec 64))
(declare-const high (Array (_ BitVec 32) (_ BitVec 32)))
(declare-const low (Array (_ BitVec 32) (_ BitVec 16)))
(declare-const tags (Array (_ BitVec 32) (_ BitVec 64)))
(assert (bvult i #x20000000))
"""
arrays = {k: k for k in ("high", "low", "tags")}


def constant(value, bits=32):
    return f"(_ bv{int(value) % (1 << bits)} {bits})"


def translate(name, frame, branch=None, guards=None):
    body = text.split(" " + name + "(", 1)[1].split("Code:", 1)[1].split("\n\n", 1)[0]
    stack = []
    pop = stack.pop
    push = stack.append
    target = None
    for line in body.strip().splitlines():
        main, _, note = line.partition("//")
        pc, op, *args = main.split()
        if target is not None:
            if int(pc[:-1]) != target:
                continue
            target = None
        if op == "goto":
            target = int(args[0])
            continue
        if op in ("ifne", "if_icmpge"):
            # Straight-line branches of the four pure retry header helpers.
            assert branch is not None and guards == []
            rhs = pop()
            cond = f"(distinct {rhs} #x00000000)" if op=="ifne" else f"(bvsge {pop()} {rhs})"
            guards.append(cond if branch else f"(not {cond})")
            if branch:
                target = int(args[0])
            continue
        if op.startswith(("iload", "lload", "aload")):
            push(frame[int(args[0] if args else op[-1])])
        elif op.startswith("istore"):
            frame[int(args[0] if args else op[-1])] = pop()
        elif op == "getfield":
            field = note.split(":")[0].split()[-1].split(".")[-1]
            assert pop() == ("self" if field in ("arena", "origin") else "arena")
            assert field in (*arrays, "arena", "origin")
            push(field)
        elif op in ("caload", "iaload", "laload"):
            idx, arr = pop(), pop()
            value = f"(select {arrays[arr]} {idx})"
            push(f"((_ zero_extend 16) {value})" if op == "caload" else value)
        elif op in ("castore", "iastore", "lastore"):
            value, idx, arr = pop(), pop(), pop()
            if op == "castore":
                value = f"((_ extract 15 0) {value})"
            arrays[arr] = f"(store {arrays[arr]} {idx} {value})"
        elif op in ("ldc2_w", "ldc", "ldc_w"):
            push(constant(note.split()[-1].rstrip("lL"), 64 if op == "ldc2_w" else 32))
        elif op in ("lconst_0", "lconst_1"):
            push(constant(op[-1],64))
        elif op.startswith("iconst_"):
            push(constant(op[-1]))
        elif op in ("bipush", "sipush"):
            push(constant(args[0]))
        elif op in ("lshl", "lushr", "iushr", "ishl"):
            shift, value = pop(), pop()
            width = 32 if op.startswith("i") else 64
            amount = f"(bvand {shift} {constant(width-1)})"
            if width == 64:
                amount = f"((_ zero_extend 32) {amount})"
            operation = "bvshl" if op.endswith("shl") else "bvlshr"
            push(f"({operation} {value} {amount})")
        elif op in ("land", "lor", "lxor", "ladd", "lsub", "iadd", "iand", "ior", "imul", "isub"):
            b, a = pop(), pop()
            push(f"(bv{op[1:]} {a} {b})")
        elif op == "i2l":
            push(f"((_ sign_extend 32) {pop()})")
        elif op == "l2i":
            push(f"((_ extract 31 0) {pop()})")
        elif op == "i2c":
            push(f"(bvand {pop()} #x0000ffff)")
        elif op == "invokestatic" and "java/lang/Integer.toUnsignedLong:(I)J" in note:
            push(f"((_ zero_extend 32) {pop()})")
        elif op == "invokevirtual" and "Method timeBits:()I" in note:
            assert pop() == "self"
            push(constant(bits))
        elif op == "invokevirtual" and "Method timeMask:()J" in note:
            push(translate("timeMask",{0: pop()}))
        elif op == "invokevirtual" and "Method packed:(I)J" in note:
            i, obj = pop(), pop()
            push(translate("packed",{0:obj,1:i}))
        elif op == "invokevirtual" and "Method ticks:(I)J" in note:
            i, obj = pop(), pop()
            push(translate("ticks", {0: obj, 1: i}))
        elif op in ("ireturn", "lreturn", "return"):
            result = None if op == "return" else pop()
            assert not stack
            return result
        else:
            raise AssertionError((name, line))
    raise AssertionError(name)


def prove(label, claim, expected="unsat"):
    result = solve(prelude + f"(assert (not {claim}))\n(check-sat)\n")
    print(label, result)
    assert result == expected


original = arrays.copy()
translate("store", {0: "self", 1: "i", 2: "v"})
slot = {0: "self", 1: "i"}
handle = {0: "self", 1: "(bvadd i #x00000001)"}
prove("write", f"""(and (= {arrays['high']} (store high i ((_ extract 47 16) v)))
 (= {arrays['low']} (store low i ((_ extract 15 0) v))) (= {arrays['tags']} tags))""")
prove("raw", f"(= {translate('packed', slot)} (bvand v #x0000ffffffffffff))")
for bits in (34,40):
    mask=constant((1<<(bits+8))-1,64)
    prove("ticks"+str(bits),f"(= {translate('ticks', slot)} (bvand v {mask}))")
    prove("deadline"+str(bits),f"(= {translate('deadline',handle)} (bvadd origin (bvlshr (bvand v {mask}) {constant(8,64)})))")
prove("residue", f"(= {translate('residue', handle)} (bvmul ((_ zero_extend 24) ((_ extract 7 0) v)) {constant(3906250)}))")
arrays = original.copy()
translate("replaceTag", {0: "self", 1: "i", 2: "v"})
assert arrays["low"] == "low" and arrays["high"] == "high"
word = "(bvlshr i #x00000002)"
mask = translate("matches", {0: "v"})
for lane in range(4):
    shift = lane * 16
    keep = constant(~(65535 << shift), 64)
    new = f"(bvshl (bvand v #x000000000000ffff) {constant(shift,64)})"
    expected = f"(store tags {word} (bvor (bvand (select tags {word}) {keep}) {new}))"
    prove("tag_" + str(lane), f"(=> (= ((_ extract 1 0) i) #b{lane:02b}) (= {arrays['tags']} {expected}))")
    prove("match_" + str(lane), f"""(= (= ((_ extract {shift+15} {shift}) v) #x0000)
        (= ((_ extract {shift+15} {shift+15}) {mask}) #b1))""")
prove("bad_noop", f"(= {arrays['tags']} tags)", "sat")

# i has an index bound above. Use an independent unconstrained header,
# including the sign bit, to check the actual javac shift/mask sequence.
prelude += "(declare-const h (_ BitVec 32))\n"
header = translate("withFloor", {0: "h", 1: "v"})
floor = translate("floorOf", {0: header})
prove("preserve_head_size", f"(= ((_ extract 10 0) {header}) ((_ extract 10 0) h))")
prove("floor_round_down", f"""(=> (bvult v {constant(1<<40,64)})
 (and (= {floor} (bvand v {constant(~((1<<19)-1),64)})) (bvule {floor} v)))""")
prove("broken_exact_floor", f"(=> (bvult v {constant(1<<40,64)}) (= {floor} v))", "sat")

# Interpret one loop iteration of the actual origin translation. Assume
# compacting, non-retry stripes, so local() is false and tracksFloor() true.
# In particular, reject bytecode that can read an expiry floor as an epoch.
def check_translation():
    body = text.split(" void translate(long);", 1)[1].split("Code:", 1)[1].split("\n\n", 1)[0]
    ops = {}
    for line in body.strip().splitlines():
        main, _, note = line.partition("//")
        pc, opcode, *args = main.split()
        ops[int(pc[:-1])] = opcode, args, note.strip()
    pcs = list(ops)
    pc = pcs[0]
    frame = {0: "self", 1: "now"}
    stack, events = [], []
    for _ in range(len(ops)):
        op, args, note = ops[pc]
        if op == "iinc":
            assert not stack and events == ["translate", "clear"]
            print("translation guard and floor invalidation passed")
            return
        nxt = pcs[pcs.index(pc) + 1]
        if op.startswith(("aload_", "iload_", "lload_")):
            stack.append(frame[int(op[-1])])
        elif op in ("iconst_0", "lconst_0"):
            stack.append(0)
        elif op == "istore_3":
            assert stack.pop() == 0
            frame[3] = "bucket"
        elif op == "getfield" and note == "Field origin:J":
            assert stack.pop() == "self"
            stack.append("origin")
        elif op == "lsub":
            rhs, lhs = stack.pop(), stack.pop()
            stack.append(lhs if rhs == 0 else (lhs, "-", rhs))
        elif op in ("invokevirtual", "invokespecial"):
            method = note.split()[1]
            if method in ("local:()Z", "tracksFloor:()Z", "buckets:()I"):
                assert stack.pop() == "self"
                stack.append({"local:()Z": False, "tracksFloor:()Z": True, "buckets:()I": "count"}[method])
            elif method == "translateBucket:(IJ)V":
                assert stack == ["self", "bucket", ("now", "-", "origin")]
                events.append("translate")
                stack.clear()
            elif method == "setFloor:(IJ)V":
                assert stack == ["self", "bucket", 0]
                events.append("clear")
                stack.clear()
            else:
                raise AssertionError(method)
        elif op == "if_icmpge":
            assert stack == ["bucket", "count"]  # arbitrary in-range bucket
            stack.clear()
        elif op == "ifeq":
            if not stack.pop():
                nxt = int(args[0])
        elif op == "goto":
            nxt = int(args[0])
        else:
            raise AssertionError((pc, op))
        pc = nxt
    raise AssertionError("missing loop increment")


check_translation()

# Translate both paths of each pure retry header helper. No assumptions
# about the input header. Epochs are unsigned 13-bit values, times 34-bit.
def conditional(name, args):
    yes, no = [], []
    a = translate(name, args.copy(), True, yes)
    b = translate(name, args.copy(), False, no)
    assert len(yes) == len(no) == 1 and no[0] == f"(not {yes[0]})"
    return f"(ite {yes[0]} {a} {b})"

prelude += "(declare-const epoch (_ BitVec 32))\n"
epoch_header = conditional("retryEpoch", {0:"h", 1:"epoch"})
retry_header = conditional("retryFloor", {0:epoch_header, 1:"v"})
bound = conditional("retryBound", {0:retry_header})
offset = conditional("retryOffset", {0:retry_header})
reset = conditional("retryBound", {0:epoch_header})
valid = f"(and (bvult epoch #x00002000) (bvult v {constant(1<<34,64)}))"
expected = f"""(ite (bvult epoch #x00000008)
 (bvand v {constant(~((1<<18)-1),64)}) (bvand v {constant(~((1<<28)-1),64)}))"""
prove("retry_owner_head_size", f"""(=> {valid}
 (= (bvand {retry_header} #x800007ff) (bvand h #x800007ff)))""")
prove("retry_floor_bound", f"(=> {valid} (and (= {bound} {expected}) (bvule {bound} v)))")
prove("retry_epoch_offset", f"""(=> {valid}
 (= {offset} (bvshl ((_ zero_extend 32) epoch) {constant(33,64)})))""")
prove("retry_floor_reset", f"(=> {valid} (= {reset} {constant(0,64)}))")
prove("retry_lost_interest_mutant",f"(=> {valid} (= (bvand {retry_header} #x7fffffff) {retry_header}))","sat")
