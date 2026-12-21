---------------------------- MODULE SegmentedPair ----------------------------
EXTENDS IncrementalPair
\* Two accounts from distinct stripes compete for one page. A retired
\* unrelated record initially holds the page. After a commit, one account
\* can recover once. Maintenance must use committed time, even during the
\* gap before donor reclaim. No logical time passes while a key is held.
CONSTANTS DropSpill, FutureSweep
VARIABLES page, overflow, recovered
storage == <<page, overflow, recovered>>
allVars == <<vars, storage>>
Live == (grants \cup singles) \ recovered
Start == Init /\ page = 3 /\ overflow = {} /\ recovered = {}
Store(i) ==
    /\ CommitKey(i) \/ Single(i)
    /\ page' = IF page = 0 THEN i ELSE page
    /\ overflow' = IF page = 0 \/ (DropSpill /\ pc[i] = "writing") THEN overflow ELSE overflow \cup {i}
    /\ UNCHANGED recovered
Recover(i) ==
    /\ i \in Live /\ pc[i] \in {"start","gap","allowed","denied"}
    /\ recovered' = recovered \cup {i}
    /\ overflow' = overflow \ {i}
    /\ UNCHANGED <<vars,page>>
Sweep ==
    /\ page # 0 /\ (page \notin Live \/ (FutureSweep /\ page \in grants))
    /\ page' = 0 /\ UNCHANGED <<vars,overflow,recovered>>
Step ==
    \/ \E i \in W : Store(i) \/ Recover(i)
    \/ Sweep
    \/ /\ (Refill \/ Peer \/ (\E i \in W :
              LockKey(i) \/ Enter(i) \/ LocalMiss(i) \/ Reserve(i) \/ Decide(i)))
       /\ UNCHANGED storage
    \/ Done /\ UNCHANGED allVars
Stored == /\ Live \subseteq ({page} \cup overflow)
          /\ page \notin overflow
          /\ overflow \subseteq Live
          /\ page \in 0..3
=============================================================================
