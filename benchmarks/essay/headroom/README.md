# Buying a little more memory

This follow-up to Figure 9 changes the memory ceiling for the dense arm. It keeps the original two 64-second waves, seed 331, nanosecond schedule, guard calls, lower-edge latency bins, prefill and warm-up. The compacting control is the earlier experimental build from the matched comparison. See Appendix N7.

Run `python3 check.py` in this directory to audit the archived results. Each raw CSV follows the header of ../data/matched.csv. Each log records the initial and post-fill reachable graph. The Java driver also checks the final size. The 10 MB dense arm is a repeat control. The 14,130,953 byte budget allows 512 bytes for the driver's header allowance and exactly 1,086,957 slots of 13 bytes. The fourth arm is a round 14,500,000 byte allowance. The reported sizes are measured, not these caps.

An exploratory unpaced replay of the same logical trace tested dense budgets of 10,000,000, 14,130,953, 14,200,000, 14,500,000, 15,000,000 and 16,000,000 bytes. This informed the choice of the two larger paced budgets. The archived measurements are from the subsequent four-arm paced run. No minimum budget is inferred.

For a fresh run, prepare core.jar and yaml.jar in ../matched as described in ../matched/README.md. The original dependency hashes and Java version are in ../matched/original-environment.txt. From this directory, with CPUs 1 through 4 available, run

    bash replay.sh
    python3 check.py fresh

The script builds in a temporary directory, replacing only the CAP constant in the driver with an environment lookup. It writes to fresh/ and refuses to overwrite the CSVs. The retained size can vary across JVMs. Fresh salts and scheduling can change results. Running these checks does not test the integrated backend at 100M.

