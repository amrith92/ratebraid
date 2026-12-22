from trial import *
for seed in (333,334,335):
    trial("pipe","traffic",seed)
for mode in ["fixed","redis","lease","pipe"]:
    trial(mode,"light",336)
