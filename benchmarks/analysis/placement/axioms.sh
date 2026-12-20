set -euo pipefail
mkdir -p ../evidence
lean --version | tee ../evidence/lean-version.log
# Reject custom axiom declarations; Lean warnings are errors. The
# explicit theorem audits in all modules list dependencies.
if grep -nE '^[[:space:]]*(axiom|constant)[[:space:]]' *.lean; then
  echo 'Custom axiom declaration found' >&2
  exit 1
fi
for module in RatebraidFormal Synchronization Storage Packed Frontier Ceiling Survival Incident Deadline; do
  lake env lean -DwarningAsError=true "$module.lean" | tee "../evidence/$module.log"
done
python3 - <<'PYTHON'
import pathlib, re
for module, namespace in [("RatebraidFormal", "RatebraidFormal"),
                          ("Synchronization", "RatebraidFormal.Synchronization"),
                          ("Storage", "RatebraidFormal.Storage"),
                          ("Frontier", "RatebraidFormal.Frontier"),
                          ("Ceiling", "RatebraidFormal.Ceiling"),
                          ("Survival", "RatebraidFormal.Survival"),
                          ("Incident", "RatebraidFormal.Incident"),
                          ("Deadline", "RatebraidFormal.Deadline"),
                          ("Packed", "RatebraidFormal.Packed")]:
    source = pathlib.Path(f"{module}.lean").read_text()
    log = pathlib.Path(f"../evidence/{module}.log").read_text()
    expected = set(re.findall(r"^theorem (\w+)", source, re.M))
    audited = set()
    allowed = {"propext", "Classical.choice", "Quot.sound"}
    name_pattern = "'" + re.escape(namespace) + r"\.(\w+)' "
    for name, deps in re.findall(name_pattern + r"depends on axioms: \[([^\]]*)\]", log):
        audited.add(name)
        assert {a.strip() for a in deps.split(",") if a.strip()} <= allowed, (name, deps)
    audited.update(re.findall(name_pattern + "does not depend on any axioms", log))
    assert expected == audited and expected, (expected - audited, audited - expected)
    print(f"{module} allowlisted kernel axioms for {len(audited)} theorems")
PYTHON
