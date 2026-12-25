"""Induction lemmas for ContinuousEntitlement. Integer credit units are elapsed ticks.

Proof is conditional on trusted unique writers, identical settlement boundaries,
monotone clocks and the serialized admission protocol. See docs/CONTINUOUS_ENTITLEMENT.md.
"""

from z3 import And, If, Implies, Ints, Not, Or, Solver, sat, unsat
import cvc5
from cvc5 import InputLanguage, InputParser

checks = 0


def prove(name, pre, post):
    global checks
    s = Solver()
    s.add(pre)
    if s.check() != sat:
        raise RuntimeError("Empty premises for " + name)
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
    print("PASS", name)
    checks += 1


def low(x, y):
    return If(x < y, x, y)


def high(x, y):
    return If(x > y, x, y)


C, K, H, E, R, S, dt, grant, prev = Ints("cap cost home extra room clipped dt grant previous_room")
MAX = 2**63 - 1
plan = And(C >= K, K > 0, C <= MAX)


def state(h, e, r, s):
    return And(plan, h >= 0, e >= 0, r >= 0, h + e + r <= C, s >= 0, s <= C)


P = state(H, E, R, S)
prove("initial", plan, state(C, 0, 0, 0))
earned = low(C - H, dt)
spill = dt - earned
h = H + earned
e = low(E, C - h)
r = low(R, C - h - e)
s = S + low(C - S, spill)
A = And(P, dt >= 0, dt <= MAX)
prove("advance", A, And(state(h, e, r, s), r <= R, h == low(C, H + dt)))
prove("only_earned_spill", A, And(spill >= 0, s - S <= spill, h + e + spill <= H + E + dt))
prove("arithmetic_bounds", A, And(0 <= earned, earned <= dt, h <= MAX, s <= MAX, e <= MAX))
# Splitting a gap at an arbitrary time gives the same state. Thus any
# interval cut can be placed after settlement, before admission.
gap = Ints("gap")[0]
hh = low(C, h + gap)
ee = low(e, C - hh)
prove(
    "split_gap",
    And(A, gap >= 0, gap + dt <= MAX),
    And(
        hh == low(C, H + dt + gap),
        ee == low(E, C - hh),
        low(r, C - hh - ee) == low(R, C - hh - ee),
        low(C, s + gap - (hh - h)) == low(C, S + dt + gap - (hh - H)),
    ),
)
prove("reset_report", P, state(H, E, C - H - E, 0))
take = low(grant, low(prev, R))
I = And(P, grant > 0, grant <= C, 0 <= prev, prev <= C)
prove(
    "install",
    I,
    And(0 <= take, take <= grant, take <= prev, state(H, E + take, R - take, S), H + E + take <= MAX),
)
spend = Or(H >= K, E >= K)
home1, extra1 = If(H >= K, H - K, H), If(H >= K, E, E - K)
prove("commit", And(P, spend), And(state(home1, extra1, R, S), home1 + extra1 + K == H + E))
prove("decline", And(P, Not(spend)), And(H < K, E < K))
# Coupling to a private token bucket driven by exactly the same eligible offers.
shadow = Ints("shadow")[0]
prove("home_advance", And(A, shadow == H), h == low(C, shadow + dt))
prove(
    "home_decision",
    And(P, shadow == H),
    And(Implies(shadow >= K, spend), If(spend, home1, H) == If(shadow >= K, shadow - K, shadow)),
)
prove("recovery", A, And((h >= K) == (dt >= K - H), (h == C) == (dt >= C - H)))
# For an arbitrary cut, classify receipts by interval START, not delivery.
# At most the previous and current windows can still contribute old credit.
# While the current interval straddles the cut, R never grows. Acceptance
# consumes R, including when a previous report arrives after the cut.
balance, old, remaining = Ints("balance_at_cut old_receipts remaining")
prove("cut_base", And(P, balance == H + E), R <= C - balance)
cut = And(balance >= 0, old >= 0, remaining == C - balance - old, remaining >= 0)
prove("old_advance", And(A, cut, R <= remaining), r <= remaining)
prove(
    "old_receipt",
    And(I, cut, R <= remaining),
    And(old + take <= C - balance, R - take <= C - balance - old - take),
)
# Once rolled, only that last closed report may be old. The guard permits
# a single receipt. Its limit is the old R, copied into priorRoom.
prove("old_roll", And(P, cut, R <= remaining, prev == R), prev <= C - balance - old)
prove("last_old", And(I, cut, prev <= remaining), old + take <= C - balance)
start, end, newer, packet_start, packet_end, installed = Ints("start end newer from_tick to_tick installed")
guard = And(installed == 0, packet_start == start, packet_end == end)
prove("duplicate", installed == 1, Not(guard))
prove("expired", And(start < end, end < newer, packet_end <= start), Not(guard))
# Fresh reports start at or after the cut. A receiver cannot accept more
# than once per disjoint source interval. Lost reports may be discarded.
fresh, sent, overflow = Ints("fresh_receipts sent source_spill")
prove("fresh_accumulate", And(A, S <= overflow), s <= overflow + spill)
prove("fresh_prefix", And(I, 0 <= fresh, fresh <= sent, grant <= overflow), fresh + take <= sent + overflow)
# Local flow inequality for a cut interval, in credit units.
T, W, D, incoming = Ints("elapsed used clipped_total incoming")
flow = H + E + W + D <= balance + T + incoming
prove("flow_start", And(P, balance == H + E), H + E <= balance)
prove("flow_advance", And(A, flow), h + e + W + D + spill <= balance + T + dt + incoming)
prove("flow_commit", And(P, flow, spend), home1 + extra1 + W + K + D <= balance + T + incoming)
prove("flow_receipt", And(I, flow), H + E + take + W + D <= balance + T + incoming + take)
other_balance, other_used, other_spill, other_old, other_fresh = Ints("v w d o f")
prove(
    "any_interval_global_envelope",
    And(
        P,
        flow,
        T >= 0,
        D >= 0,
        other_spill >= 0,
        incoming == old + fresh,
        old <= C - balance,
        other_old <= C - other_balance,
        fresh <= other_spill,
        other_fresh <= D,
        other_used + other_spill <= other_balance + T + other_old + other_fresh,
    ),
    W + other_used <= 2 * C + 2 * T,
)
print("Verified", checks, "obligations with Z3 and cvc5")
