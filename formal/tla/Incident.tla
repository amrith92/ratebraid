---------------------------- MODULE Incident ----------------------------
EXTENDS Naturals, Sequences, FiniteSets
CONSTANT Fault
VARIABLES t, nextId, q, dropped, expired, refused, paid, route, spentV, unsafe
vars == <<t,nextId,q,dropped,expired,refused,paid,route,spentV,unsafe>>
Ids == 1..4
Init ==
    /\ t = 0 /\ nextId = 1 /\ q = <<>>
    /\ dropped = {} /\ expired = {} /\ refused = {} /\ paid = {}
    /\ route = {} /\ spentV = 0 /\ unsafe = FALSE
Tick == /\ t < 3 /\ t' = t+1
        /\ UNCHANGED <<nextId,q,dropped,expired,refused,paid,route,spentV,unsafe>>
Offer ==
    /\ nextId \in Ids /\ nextId' = nextId+1
    /\ IF Len(q) = 2 THEN
         /\ q' = q
         /\ dropped' = IF Fault = "lose" THEN dropped ELSE dropped \cup {nextId}
       ELSE /\ q' = Append(q, <<nextId,t>>) /\ dropped' = dropped
    /\ UNCHANGED <<t,expired,refused,paid,route,spentV,unsafe>>
Serve(verified, keyOk, routeOk) ==
    /\ q # <<>>
    /\ LET id == Head(q)[1]
           late == t-Head(q)[2] >= 2
           denyAge == late /\ Fault # "late"
           allow == ~denyAge /\ Cardinality(paid)<2 /\ (~verified \/ spentV=0 \/ Fault="floor")
           success == allow /\ keyOk /\ routeOk
       IN /\ q' = IF Fault="duplicate" THEN q ELSE Tail(q)
          /\ paid' = IF success THEN paid \cup {id} ELSE paid
          /\ route' = IF success \/ (Fault="leak" /\ allow /\ routeOk) THEN route \cup {id} ELSE route
          /\ expired' = IF denyAge THEN expired \cup {id} ELSE expired
          /\ refused' = IF ~denyAge /\ ~success THEN refused \cup {id} ELSE refused
          /\ spentV' = IF success /\ verified THEN spentV+1 ELSE spentV
          /\ unsafe' = (unsafe \/ (late /\ success))
    /\ UNCHANGED <<t,nextId,dropped>>
Done == /\ nextId=5 /\ t=3 /\ q = <<>> /\ UNCHANGED vars
Next == Done \/ Tick \/ Offer \/ (\E v,k,r \in BOOLEAN : Serve(v,k,r))
Spec == Init /\ [][Next]_vars
Pending == {q[j][1] : j \in 1..Len(q)}
Conservation ==
    /\ ~unsafe /\ spentV <= 1 /\ paid = route /\ Cardinality(paid) <= 2
    /\ Pending \cup dropped \cup expired \cup refused \cup paid = 1..(nextId-1)
    /\ Len(q)+Cardinality(dropped)+Cardinality(expired)+Cardinality(refused)+Cardinality(paid)=nextId-1
=============================================================================
