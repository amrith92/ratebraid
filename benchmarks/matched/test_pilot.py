import csv
import subprocess
import tempfile
import unittest
from pathlib import Path

from assess import assess

HERE = Path(__file__).resolve().parent


def replay(source, rounds=1, success=True, variant=None):
    with tempfile.TemporaryDirectory() as d:
        path = Path(d) / "local.csv"
        path.write_text(source)
        p = subprocess.run(["bash", "run.sh", "pilot", str(path), "2", "2", "1", "1", "1",
                            "16384", str(rounds)] + ([variant] if variant else []), cwd=HERE, text=True, capture_output=True)
    if success:
        if p.returncode:
            raise AssertionError(p.stderr)
        return list(csv.DictReader(p.stdout.splitlines()))
    if not p.returncode or "Invalid pilot row" not in p.stderr or p.stdout:
        raise AssertionError("Expected rejected input before replay")


class PilotTest(unittest.TestCase):
    def test_labels_and_controls(self):
        rows = replay((HERE / "demo.csv").read_text(), 5)
        self.assertEqual(len(rows), 20)
        for row in rows:
            self.assertEqual([row[k] for k in ("offers", "reference", "knownGood", "goodReference",
                                               "goodGranted", "goodMissed", "decisionSHA256")],
                             ["10", "4", "7", "4", "4", "0", ""])
        self.assertEqual(assess(rows, "bucket", 5)["missed labelled approvals (ppm)"], 0)
        with self.assertRaises(ValueError):
            assess(rows[:-1], "exact", 5)
        rows[0]["unsafe"] = "1"
        with self.assertRaises(ValueError):
            assess(rows, "dense", 5)

    def test_retry_variants(self):
        for variant in ("retry", "optimized"):
            rows = replay((HERE / "demo.csv").read_text(), 5, variant=variant)
            self.assertEqual({r["tagSlots"] for r in rows if r["engine"] == variant}, {"12800"})
            self.assertEqual(assess(rows, "bucket", 5, variant)["repeat refusals (count)"], 0)
            with self.assertRaises(ValueError):
                assess(rows, "exact", 5)
            next(r for r in rows if r["engine"] == variant)["engine"] = "shared"
            with self.assertRaises(ValueError):
                assess(rows, "bucket", 5, variant)

    def test_unknown_labels(self):
        rows = replay("timeNs,tenant,account,knownGood\n0,0,0,\n", 5)
        self.assertTrue(all(not r["knownGood"] for r in rows))
        self.assertIsNone(assess(rows, "exact", 5)["missed labelled approvals (ppm)"])

    def test_invalid_input(self):
        for row in ("2,0,0,0", "4,0,2,0", "4,2,1,", "4,0,0,true", "4,0,-1,1", "4,0,0,1,other"):
            replay("timeNs,tenant,account,knownGood\n0,0,0,\n3,0,0,1\n" + row + "\n", success=False)


if __name__ == "__main__":
    unittest.main()
