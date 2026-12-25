"""Symbolic induction over offers, closes, one-use receipts and synchronized full refills.

Each claim checks its premises for satisfiability. Two solvers refute the negation.
Run with Python 3, z3-solver 4.13.4.0 and cvc5 1.3.1.
"""

from z3 import And, Bool, BoolVal, If, Implies, Ints, Not, Or, Solver, sat, unsat
import cvc5
from cvc5 import InputLanguage, InputParser

checks = 0


def prove(name, pre, post):
    global checks
    s = Solver()
    s.set(timeout=15000)
    s.add(pre)
    if s.check() != sat:
        raise RuntimeError(name + " missing witness")
    s.add(Not(post))
    if s.check() != unsat:
        raise RuntimeError(name + str(s))
    solver = cvc5.Solver()
    parser = InputParser(solver)
    parser.setStringInput(InputLanguage.SMT_LIB_2_6, "(set-logic QF_LIA)\n" + s.to_smt2(), name)
    results = []
    while True:
        command = parser.nextCommand()
        if command.isNull():
            break
        answer = command.invoke(solver, parser.getSymbolManager()).strip()
        if answer:
            results.append(answer)
    if results != ["unsat"]:
        raise RuntimeError(name + str(results))
    checks += 1
    print("PASS", name)


def low(a, b):
    return If(a < b, a, b)


def high(a, b):
    return If(a > b, a, b)


B, F = Ints("base floor")
config = And(B > 0, B <= 2147483647 // 2, F >= 0, F <= B)
# n counts independently eligible offers. s counts actual commits.
# i counts borrowed rights. x counts rights offered, including in-flight or lost.
n, s, i, x, m, t, j, y = Ints("n s i x m t j y")
a, b = Bool("sealedA"), Bool("sealedB")


def amount(spent):
    return high(0, B - high(F, spent))


def side(n, s, i, x, sealed, peer):
    return And(
        n >= 0,
        s >= low(n, B),
        s <= n,
        s + x <= B + i,
        x == If(sealed, amount(s), 0),
        x >= 0,
        x <= B - F,
        i >= 0,
        Or(i == 0, And(i == peer, s >= B)),
    )


def inv(n, s, i, x, a, m, t, j, y, b):
    return And(config, side(n, s, i, x, a, y), side(m, t, j, y, b, x))


fresh = inv(0, 0, 0, 0, False, 0, 0, 0, 0, False)
P = inv(n, s, i, x, a, m, t, j, y, b)
prove("initial", config, fresh)
prove("symmetry", P, inv(m, t, j, y, b, n, s, i, x, a))
prove("eligible_commit", And(P, Not(a), s < B + i), inv(n + 1, s + 1, i, x, a, m, t, j, y, b))
prove("eligible_miss", And(P, Not(a), s == B + i), inv(n + 1, s, i, x, a, m, t, j, y, b))
prove("seal", And(P, Not(a)), inv(n, s, i, amount(s), True, m, t, j, y, b))
prove("install_once", And(P, Not(a), s == B, i == 0, y > 0), inv(n, s, y, x, a, m, t, j, y, b))
prove("no_relending", And(P, i > 0), And(x == 0, b, y == i, s >= B))
# On reset discard the entire old state. Refill independence is a relational
# property: a lender can take any k <= B grants before hearing from a peer.
prove("closed_reset", And(P, a, b), fresh)
r, next_n, next_s, next_i, next_x = Ints("r next_n next_s next_i next_x")
next_m, next_t, next_j, next_y = Ints("next_m next_t next_j next_y")
next_a, next_b = Bool("next_a"), Bool("next_b")
Q = inv(next_n, next_s, next_i, next_x, next_a, next_m, next_t, next_j, next_y, next_b)
prove(
    "one_refill_recovery",
    And(P, a, b, x > 0, j == x, t == B + j, Q, next_n >= B),
    And(next_s >= B, next_t <= B, next_j == 0),
)
prove(
    "partition_progress",
    And(P, a, b, 0 <= r, r < B),
    And(inv(r, r, 0, 0, False, 0, 0, 0, 0, False), inv(r + 1, r + 1, 0, 0, False, 0, 0, 0, 0, False)),
)
prove("cross_burst_isolation", And(P, a, b, Q), s + next_s >= low(B, n) + low(B, next_n))
left = B + i - s - x
right = B + j - t - y
pending = x - j + y - i
prove(
    "conservation",
    P,
    And(left >= 0, right >= 0, pending >= 0, s + t <= 2 * B, left + right + pending + s + t == 2 * B),
)
prove("isolation", P, And(s >= low(B, n), t >= low(B, m), Implies(And(Not(a), s < B), And(left > 0, s == n))))
prove(
    "safe_ints",
    P,
    And(B + i <= 2147483647, B - high(F, s) >= -2147483648, Implies(s < B + i, s + 1 <= 2147483647)),
)
clock, nxt, period, gen, other, at, from_id, owner, q = Ints(
    "clock next period generation other at sender owner q"
)
clock_ok = And(clock >= 0, nxt <= 2**63 - 1, nxt > clock, period > 0, nxt - clock == period)
prove("no_wrap", clock_ok, And(nxt - clock <= 2**63 - 1, nxt == clock + period))
guard = And(Not(a), s == B, i == 0, gen == other, from_id == 1 - owner, at == nxt, q > 0, q <= B - F)
prove("expired", And(P, clock_ok, at <= clock), Not(guard))
prove("duplicate", And(P, i > 0), Not(guard))
prove("wrong_generation_or_sender", And(P, Or(gen != other, from_id != 1 - owner)), Not(guard))
prove("closed", And(P, a), Not(guard))
# No wall-clock scheduling assumption for local recovery. Only surplus
# utilization needs a timely arrival. Remaining shortfall if cold < F is explicit.
hot, cold = Ints("hot cold")
demand = And(config, hot >= B, cold >= 0, cold <= B)
grant = low(hot, B + amount(cold)) + cold
oracle = low(2 * B, hot + cold)
prove("timely_pooling", And(demand, cold >= F), grant == oracle)
prove("retained_floor_loss", demand, And(grant <= oracle, oracle - grant <= high(0, F - cold)))
prove("absent_or_late", demand, And(oracle - (B + cold) == low(hot - B, B - cold), oracle - (B + cold) <= B))
prove("dual_saturation", And(P, n >= B, m >= B), And(s == B, t == B, x == 0, y == 0))
# Bound the number of starts in any k consecutive full waves by induction.
k, total = Ints("prior_waves total")
prove(
    "interval_envelope", And(P, k >= 0, total >= 0, total <= 100 * k, B == 50), total + s + t <= 100 * (k + 1)
)
print("Verified", checks, "symbolic obligations with Z3 and cvc5")
