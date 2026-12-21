"""Exercise the experiment's accounting checks without a timed JVM."""
from pathlib import Path
import tempfile
import unittest

import instrument
import summarize


class Results(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name) / 'trial.csv'

    def test_overlay_refuses_ambiguous_site(self):
        source = instrument.SOURCE.read_text()
        needle = '        if (!b.ledger.lock.tryLock()) {'
        self.assertEqual(1, instrument.instrument(source).count('PairTiming.capture('))
        with self.assertRaises(ValueError):
            instrument.instrument(source.replace(needle, ''))
        with self.assertRaises(ValueError):
            instrument.instrument(source.replace(needle, needle + needle))

    def test_elapsed_identity_and_worker_sum(self):
        rows = []
        for worker in (0, -1):
            for phase, duration in [('call', 11), ('routeWait', 4), ('stripeTry', 1), ('fallback', 0),
                                    ('bothHeld', 3), ('routeHeld', 4), ('unlock', 1), ('outside', 2)]:
                rows.append(f'{worker},stage,{phase},1,{duration},{duration},{duration},{duration},0')
            for deadline in (10000, 50000, 100000, 500000, 1000000):
                rows.append(f'{worker},deadline,{deadline},0,0,0,0,0,0')
        data = '\n'.join(rows)
        self.path.write_text(data)
        self.assertEqual(summarize.timing(self.path, 1)['routeWaitMeanNs'], 4)
        for bad in [data.replace('call,1,11', 'call,1,12'),
                    data.replace('-1,deadline,10000,0', '-1,deadline,10000,1'),
                    data.replace('routeHeld,1,4', 'routeHeld,1,3')]:
            self.path.write_text(bad)
            with self.assertRaises(ValueError):
                summarize.timing(self.path, 1)

    def test_paced_deadlines_count_late_starts_once(self):
        data = ('stage,calls,p50ns,p99ns,p999ns,at100us,at500us,at1ms,elapsedNanos\n'
                'late,500000,10,20,30,30,8,0,2000001000\n'
                'call,500000,10,20,30,15,2,0,2000001000\n'
                'scheduled,500000,20,40,60,40,10,0,2000001000\n')
        self.path.write_text(data)
        result = summarize.paced(self.path, 250000)
        self.assertEqual(20, result['crossedDuringCallat100usPpm'])
        for bad in [data.replace(',40,10,0,', ',25,10,0,'), data.replace('call,500000', 'call,499999')]:
            self.path.write_text(bad)
            with self.assertRaises(ValueError):
                summarize.paced(self.path, 250000)


if __name__ == '__main__':
    unittest.main()
