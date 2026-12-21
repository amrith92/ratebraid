"""Linux, JDK 21. Run in a fresh directory with a built JMH jar."""
import argparse
import hashlib
import itertools
import json
import os
from pathlib import Path
import subprocess as sp

HERE = Path(__file__).resolve().parent
ENGINES = ("shared", "generic", "pair")
CASES = [(mode, shape) for mode in ("funded", "limited")
         for shape in ("balanced", "skewed", "bursty", "adversarial")]
CASES.append(("limited", "rotating"))


OVERLOAD = [("funded", "balanced")] + CASES[4:] + [("scarce", "balanced")]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("cpus", help="eight distinct allowed CPUs, comma separated")
    parser.add_argument("--blocks", type=int, default=6)
    parser.add_argument("--overload", action="store_true", help="compare the pair with certified escrow")
    parser.add_argument("--async-pairs", action="store_true", help="compare shared, certified and async pairs")
    args = parser.parse_args()
    if args.async_pairs and args.overload:
        parser.error("select one study")
    engines = ("pair", "certified") if args.overload else ENGINES
    cases = OVERLOAD if args.overload else CASES
    if args.async_pairs:
        engines = ("shared", "certified", "async")
        cases = OVERLOAD[:-1]
    cpus = list(map(int, args.cpus.split(',')))
    if len(cpus) != 8 or len(set(cpus)) != 8 or not set(cpus) <= os.sched_getaffinity(0):
        parser.error("select eight distinct CPUs")
    if args.blocks < 1:
        parser.error("positive block count required")
    args.out.mkdir()
    classes = args.out / "classes"
    sp.run(["javac", "-proc:none", "-cp", str(args.jar), "-d", str(classes),
            str(HERE / "PairStudy.java")], check=True)
    metadata = dict(cpus=cpus, blocks=args.blocks, engines=engines, sha256=hashlib.sha256(args.jar.read_bytes()).hexdigest(),
                    java=sp.check_output(["java", "-version"], stderr=sp.STDOUT, text=True))
    (args.out / "metadata.json").write_text(json.dumps(metadata, indent=2))
    orders = list(itertools.permutations(engines))
    with (args.out / "order.txt").open("w") as log:
        for block in range(args.blocks):
            for i, (mode, shape) in enumerate(cases):
                for engine in orders[(block + i) % len(orders)]:
                    key = f"{mode}-{shape}-{block}-{engine}"
                    print(key, file=log, flush=True)
                    cmd = ["taskset", "-c", args.cpus, "java", "-Dstudy.rate=" + ("1000" if mode == "scarce" else "80000"),
                           "-Xms512m", "-Xmx512m",
                           "-XX:-UsePerfData", "-XX:+UseSerialGC", "-cp", str(classes) + os.pathsep + str(args.jar),
                           "io.ratebraid.core.PairStudy", engine, shape, "limited" if mode == "scarce" else mode]
                    data = sp.check_output(cmd, timeout=60, text=True)
                    (args.out / (key + ".csv")).write_text(data)


if __name__ == "__main__":
    main()
