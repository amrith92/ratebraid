"""Build a throwaway overlay for the standalone diagnostic JVM."""
from pathlib import Path
import subprocess
import sys

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parents[1] / "core/src/main/java/io/ratebraid/core/RatebraidLimiter.java"


def instrument(text):
    start = text.index("    private long checkPair(")
    end = text.index("    private static void acquireTargets(", start)
    pair = text[start:end]

    def inject(old, new):
        nonlocal pair
        if pair.count(old) != 1:
            raise ValueError("Unexpected pair implementation at " + old)
        pair = pair.replace(old, new)

    inject("        long retry;", """        long retry;
        long begin = System.nanoTime();""")
    inject("        if (!b.ledger.lock.tryLock()) {", """        long route = System.nanoTime();
        boolean missed = !b.ledger.lock.tryLock();
        long tried = System.nanoTime();
        long ready = tried;
        if (missed) {""")
    inject("            acquireTargets(targets, 2);", """            acquireTargets(targets, 2);
            ready = System.nanoTime();""")
    inject("            b.ledger.lock.unlock();", """            long leaving = System.nanoTime();
            b.ledger.lock.unlock();""")
    inject("        }\n        record(retry,", """            PairTiming.capture(begin, route, tried, ready, leaving, System.nanoTime(), missed);
        }
        record(retry,""")
    return text[:start] + pair + text[end:]


if __name__ == "__main__":
    jar, destination = map(Path, sys.argv[1:])
    out = destination.resolve()
    out.mkdir(parents=True, exist_ok=False)
    generated = out / SOURCE.name
    generated.write_text(instrument(SOURCE.read_text()))
    subprocess.run(["javac", "-proc:none", "-cp", str(jar), "-d", str(out),
                    str(generated), str(HERE / "PairTiming.java")], check=True)
