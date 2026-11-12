import pathlib
import subprocess
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))
from android_boot import wait_for_boot


class BootWaitTest(unittest.TestCase):
    def setUp(self):
        self.now = 0
        self.observations = []
        self.notes = []

    def pause(self, duration):
        self.now += duration

    def wait(self, probe, timeout=30, process=None):
        class Running:
            def poll(self): return None
        wait_for_boot(process or Running(), probe, timeout, lambda: self.now, self.pause, self.notes.append)

    def test_timed_out_observation_does_not_replace_or_fail_live_emulator(self):
        def probe(timeout):
            self.observations.append(timeout)
            if len(self.observations) == 1:
                self.now += timeout
                raise subprocess.TimeoutExpired('public boot probe', timeout)
            return '1\n'
        self.wait(probe)
        self.assertEqual([10, 10], self.observations)
        self.assertEqual(1, len(self.notes))

    def test_timeouts_cannot_extend_overall_deadline(self):
        def probe(timeout):
            self.observations.append(timeout)
            self.now += timeout
            raise subprocess.TimeoutExpired('public boot probe', timeout)
        with self.assertRaisesRegex(RuntimeError, 'Android boot timed out'):
            self.wait(probe, timeout=15)
        self.assertEqual([10, 3], self.observations)
        self.assertEqual(15, self.now)

    def test_terminal_process_fails_without_another_probe(self):
        class Exited:
            def poll(self): return 1
        with self.assertRaisesRegex(RuntimeError, 'Emulator exited'):
            self.wait(lambda **_: self.fail('Must not probe a terminal emulator'), process=Exited())


if __name__ == '__main__': unittest.main()
