# What limits legitimate admissions?

These are conditional upper bounds. Distinguish an operator's configured rate from the rate of legitimate work, and a paired ready-set experiment from the queue that constructs such sets.

## Which class gets the marginal permit?

Count independently key-eligible distinct principals at one owner and instant. Let v,a be legitimate verified and open counts and c,r be compromised verified and attacker open counts. Then V=v+c and A=a+r. With no additional information within each class, take qv=v/V and qa=a/A, using zero for an empty class. In an exchangeable class, sampling k positions without replacement has mean kq and variance kq(1−q)(N−k)/(N−1) for N>1. A uniform hidden assignment limits *any* selection to the same mean. Randomizing positions achieves it even against a fixed adversarial ordering when the draws are unpredictable and eligibility is independent of placement. This minimax statement excludes adaptive labels and repeated or aliased keys.

Given p protected and s shared credits and an open floor f, define

    g = min(A,s,f)
    T = min(p+s,V+min(A,s))
    lo = max(0,T−min(s,A))
    hi = min(V,T−g)

Nonnegative rewards permit serving T. For x verified and T−x open the expected reward is Tqa+x(qv−qa). The ceiling uses x=hi if qv≥qa, otherwise x=lo. This is one linear objective on an integer interval. There is no rate parameter to fit. The crossover occurs at ac=vr. The offline endpoint knows class quality. A server must estimate it using independently labeled outcomes. The number of observed verified requests alone cannot tell whether those requests are legitimate.

For v=85, a=15, m=c, r=400−m, p=60, s=40, f=10, the fixed-priority allocation is x=min(85+m,90). The current verified FIFO with compromised requests first has a different mean

    max(0,x−m) + (100−x)15/(415−m).

Blind sampling is worth 20. The FIFO mean drops below 20 at m=71. Class qualities coincide at m=340. At that point every full feasible allocation is worth 20 under exchangeability. Above it using open first is preferable. A subsequent increase in goodput at extreme compromise is possible because moving attackers out of the open class makes that class cleaner. Neither 71 nor 340 is a safe operating threshold. To sustain an expected 80 good grants, at most 10 of 400 bots may qualify under FIFO and 11 under randomized verified order for this trace.

## What can anonymous traffic get?

The guaranteed number of legitimate open selections against arbitrary ordering is max(0,k−r). For an unpredictable uniform draw, the probability of at least one is 1 − choose(r,k)/choose(A,k). With 15 good candidates among 415, allocating 15 open permits gives 0.542 expected good selections and a 42.99% chance of at least one. Even 40 permits only gives 78.73%. Reaching 95% needs 74 permits, outside the shared allocation. At 15 permits, an expected 50% success rate for 15 good requests requires no more than 15 competing bots. An upstream signal would have to remove at least 96.25% of the 400 bots while preserving all 15 good requests.

Randomizing individual requests gives rotators more chances. A claim of identity fairness requires a stable principal and one entry per eligible principal. Authentication can bind an account. It cannot prove benign intent. With no bounded issuance source, no per-human service guarantee follows. Budget all unauthenticated debt collectively. Use a separate, issuance-limited newcomer credential class only if issuance has an enforceable independent cost or budget. Its grants must still count against global service and storage.

## How long can the ledger support a rate?

For burst-one keys with lifetime D, all successful new-key grants in a half-open interval of length D are simultaneously live just before the end of that interval. If capacity for that class is L then no more than L can be granted, and average long-run throughput is at most L/D. Equality is attainable in an ideal ledger by spacing the grants, subject to service and available demand. An allowance spent immediately can leave nearly D of silence. For a token bucket with burst b and spacing d=ceil(D/(L−b+1)) integer ns, any such interval contains at most b+floor((D−1)/d) ≤ L grants. The burst costs b−1 grants per lifetime in the limiting refill rate before integer rounding. Constant saturated eligible input on a 1 ms grid gives a grant at least every ceil(d/1ms) ticks if service and placement are available. A particular newcomer can still lose every draw. A predictable cadence can be targeted.

For a no-expiry episode of length H with K slots, N already occupied, and margin M, let B=K−N−M. A sufficient aggregate planning constraint is burst + rate × H ≤ B. This is sufficient for the count budget only. The guaranteed count under adversarial placement may be smaller. With 105M nominal slots, 100M live and no releases, the unsmoothed five million spare entries buy at most 50 seconds at 100k new grants/s if all slots are fungible. A one-million margin and 70 seconds give 57,143/s average with a 4M budget. A burst of 100 requires a refill period of at least 1,750,044 ns. The paired replay uses 1.8 ms, or 55,556/s. The margin is an experiment parameter, with no claim of optimality.

For time-varying releases replace B with initial usable room plus eligible expirations through each time t. Enforce the bound on every prefix, independently by owner. If 100M incumbents are renewed indefinitely, the extra 5M nominal slots support only 57.87 fresh daily debts/s before margin. If all 105M slots recycle the aggregate nominal ceiling is 1,215.27/s. The actual daily interval is 86,400,552,963,539 ns. No-expiry runway and long-run recycling answer different questions.

## Queueing boundary

For owner i with arrival share hᵢ and sustainable processing rate μᵢ, stability requires aggregate load λ ≤ minᵢ μᵢ/hᵢ, with slack for variation. If both rates are equal, changing one owner's share from 50% to 90% reduces this idealized bound to 55.6% of the balanced bound. Service rates depend on the mix of cheap refusals and expensive storage checks. The experiment does not assume they are equal. For an independently established lower service curve R(t−T)⁺ and an arrival envelope b+rt with r≤R, deterministic network calculus bounds backlog by b+rT and delay by T+b/R. A measured p99 is not such a service curve. With no reliable maximum stall or arrival envelope there is no finite deterministic delay guarantee on this VM.

## Scope and references

[Lean](../../../../formal/lean/Ceiling.lean) checks the allocation exchange, threshold comparisons, counting identity under uniform inclusion, interval accounting, pacing and necessary owner and capacity inequalities. The distributional assumptions, traffic model, session issuer, clocks and Java behavior are outside those proofs.

- [Penn State STAT 414, sampling without replacement](https://online.stat.psu.edu/stat414/Lesson07)
- [Le Boudec and Thiran, Network Calculus](https://infoscience.epfl.ch/record/282/files/netCalBook.pdf?version=1)
- [Douceur, The Sybil Attack](https://www.microsoft.com/en-us/research/publication/the-sybil-attack/)
- [NIST SP 800-63B, authentication assurance](https://pages.nist.gov/800-63-4/sp800-63b/aal/)
