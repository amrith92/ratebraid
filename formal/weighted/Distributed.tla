--------------------------- MODULE Distributed ---------------------------
EXTENDS Integers
CONSTANT Fault
VARIABLES free, held, spent, status, generation, live, sent, received,
          network, stale, grant
vars == <<free, held, spent, status, generation, live, sent, received,
          network, stale, grant>>

Nodes == 1..2
Dims == 1..2
Zero == <<0,0>>
Initial == <<3,4>>
Cost == << <<2,3>>, <<4,4>> >>
Move == <<1,1>>
Add(x,y) == [d \in Dims |-> x[d] + y[d]]
Sub(x,y) == [d \in Dims |-> x[d] - y[d]]
Fits(x,y) == \A d \in Dims : x[d] >= y[d]

Init ==
    /\ free = <<Initial,Initial>> /\ held = <<Zero,Zero>> /\ spent = held
    /\ status = <<"new","new">> /\ generation = <<1,1>> /\ live = Nodes
    /\ sent = FALSE /\ received = FALSE /\ network = FALSE /\ stale = FALSE /\ grant = FALSE

\* One immutable request per home. Admission, finalization, export and import
\* are durable local transactions. A crash before commit leaves no change.
Reserve(n) ==
    /\ status[n] = "new"
    /\ LET ok == Fits(free[n],Cost[n]) IN
       /\ status' = [status EXCEPT ![n] = IF ok THEN "held" ELSE "declined"]
       /\ free' = [free EXCEPT ![n] = IF ok THEN Sub(@,Cost[n])
                      ELSE IF Fault = "partial" THEN Sub(@,<<1,0>>) ELSE @]
       /\ held' = [held EXCEPT ![n] = IF ok THEN Add(@,Cost[n]) ELSE @]
    /\ UNCHANGED <<spent, sent, received, network, grant>>

Finish(n,commit) ==
    /\ status[n] = "held"
    /\ status' = [status EXCEPT ![n] = IF commit THEN "spent" ELSE "released"]
    /\ held' = [held EXCEPT ![n] = Zero]
    /\ free' = [free EXCEPT ![n] = IF commit THEN @ ELSE Add(@,Cost[n])]
    /\ spent' = [spent EXCEPT ![n] = IF commit THEN Cost[n] ELSE @]
    /\ UNCHANGED <<sent, received, network, grant>>

Export ==
    /\ ~sent /\ Fits(free[1],Move)
    /\ sent' = TRUE /\ free' = [free EXCEPT ![1] = Sub(@,Move)]
    /\ UNCHANGED <<status, held, spent, received, network, grant>>

Import ==
    /\ network /\ (~received \/ Fault = "replay")
    /\ received' = TRUE /\ free' = [free EXCEPT ![2] = Add(@,Move)]
    /\ UNCHANGED <<status, held, spent, sent, network, grant>>

Renew ==
    /\ ~grant \/ Fault = "grant"
    /\ grant' = TRUE /\ free' = [free EXCEPT ![1] = Add(@,<<1,0>>)]
    /\ UNCHANGED <<status, held, spent, sent, received, network>>

Act(n,e) ==
    /\ n \in live /\ (generation[n] = e \/ Fault = "stale")
    /\ stale' = (generation[n] # e)
    /\ UNCHANGED <<live,generation>>
    /\ \/ Reserve(n) \/ Finish(n,TRUE) \/ Finish(n,FALSE)
       \/ (n = 1 /\ (Export \/ Renew)) \/ (n = 2 /\ Import)

\* Network drops, retransmissions and repeated delivery can occur arbitrarily
\* late. No response or timeout grants the sender any new capacity.
Wire ==
    /\ (network \/ (sent /\ 1 \in live))
    /\ network' = ~network
    /\ UNCHANGED <<free, held, spent, status, sent, received, live, generation, stale, grant>>

CrashOrRecover(n) ==
    /\ live' = IF n \in live THEN live \ {n} ELSE live \cup {n}
    /\ free' = IF Fault = "refund" /\ n = 1 /\ sent /\ ~received
               THEN [free EXCEPT ![1] = Add(@,Move)] ELSE free
    /\ UNCHANGED <<held, spent, status, sent, received, network, generation, stale, grant>>

Handoff(n) ==
    /\ n \in live /\ generation[n] < 2
    /\ generation' = [generation EXCEPT ![n] = @ + 1]
    /\ UNCHANGED <<free, held, spent, status, sent, received, network, live, stale, grant>>

Next ==
    \/ Wire
    \/ \E n \in Nodes : CrashOrRecover(n) \/ Handoff(n) \/ (\E e \in 1..generation[n] : Act(n,e))

Flight == IF sent /\ ~received THEN Move ELSE Zero
Stock(n) == Add(Add(free[n],held[n]),spent[n])
Safe ==
    /\ ~stale /\ (received => sent)
    /\ Add(Add(Stock(1),Stock(2)),Flight) = Add(Add(Initial,Initial),IF grant THEN <<1,0>> ELSE Zero)
    /\ \A n \in Nodes :
        /\ Fits(free[n],Zero)
        /\ held[n] = IF status[n] = "held" THEN Cost[n] ELSE Zero
        /\ spent[n] = IF status[n] = "spent" THEN Cost[n] ELSE Zero
=============================================================================
