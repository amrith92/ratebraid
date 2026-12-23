"""Print one hottest sampled offset per compiled Ratebraid method on x86-64."""
import csv
import re
import subprocess
import sys
from pathlib import Path


def mnemonic(image, offset):
    if not image.exists():
        return ""
    asm = subprocess.check_output(
        ["objdump", "-D", "-b", "binary", "-mi386:x86-64", "-Mintel", str(image)],
        text=True,
    )
    for line in asm.splitlines():
        fields = line.split("\t")
        if len(fields) >= 3 and fields[0].strip() == f"{offset:x}:":
            return fields[2].split(" ")[0]
    return ""


def report(folder, case, arm):
    ticks = re.search(r"ticks=(\d+)", folder.with_suffix(".log").read_text())[1]
    with (folder / "pc.tsv").open() as f:
        pcs = list(csv.reader(f, delimiter="\t"))
    with (folder / "hot.tsv").open() as f:
        for hits, method, level, name in csv.reader(f, delimiter="\t"):
            if not name.startswith("io.ratebraid.core."):
                continue
            samples, offset = max(
                ((int(h), int(x)) for h, i, x, _ in pcs if i == method),
                default=(0, 0),
            )
            op = mnemonic(folder / (method + ".bin"), offset)
            short = name.split("(")[0].removeprefix("io.ratebraid.core.")
            writer.writerow([case, arm, short, level, hits, ticks, offset, samples, op])


writer = csv.writer(sys.stdout, lineterminator="\n")
writer.writerow(["workload", "arm", "method", "level", "samples", "ticks",
                 "hottestByte", "pcSamples", "operation"])
for shape in ("churn", "returning"):
    for version, label in (("baseline", "before"), ("tuned", "after")):
        report(Path(sys.argv[1]) / f"{version}-{shape}", shape, label)
