"""Control/error handling tests only; actual offline acceptance uses an emulator."""
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from android_offline import OfflineNetwork


class Radios:
    def __init__(self):
        self.airplane, self.wifi, self.mobile = 'disabled', '1', '1'
        self.mutations = []
        self.fail = None
        self.active_override = None

    def __call__(self, *args):
        command = args[1:]
        if command == ('cmd','connectivity','airplane-mode'):
            return self.airplane
        if command == ('settings','get','global','wifi_on'):
            return self.wifi
        if command == ('settings','get','global','mobile_data'):
            return self.mobile
        if command == ('dumpsys','connectivity'):
            active = self.active_override or ('none' if self.wifi == self.mobile == '0' else '100')
            return f'Active default network: {active}\n'
        self.mutations.append(command)
        if command == self.fail:
            self.fail = None
            raise RuntimeError('controlled command failure')
        if command[:3] == ('cmd','connectivity','airplane-mode'):
            self.airplane = 'enabled' if command[3]=='enable' else 'disabled'
        elif command[:2] == ('svc','wifi'):
            self.wifi = '1' if command[2]=='enable' else '0'
        elif command[:2] == ('svc','data'):
            self.mobile = '1' if command[2]=='enable' else '0'
        else:
            raise AssertionError(command)
        return ''


class OfflineNetworkTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.radio = Radios()
        self.guard = OfflineNetwork(self.radio, Path(self.temp.name))

    def test_offline_checkpoints_and_restore_original_disabled_wifi(self):
        self.radio.wifi = '0'
        self.guard.disable()
        self.guard.check('afterTests')
        self.guard.restore()
        self.assertEqual((self.radio.airplane,self.radio.wifi,self.radio.mobile),('disabled','0','1'))
        report=json.loads((Path(self.temp.name)/'offline-network.json').read_text())
        self.assertTrue(report['controlsRestored'])
        self.assertEqual(report['afterTests']['defaultNetwork'],'none')

    def test_unknown_initial_control_rejects_before_mutation(self):
        self.radio.wifi = 'unknown'
        with self.assertRaisesRegex(RuntimeError,'Unsupported'):
            self.guard.disable()
        self.guard.restore()
        self.assertEqual(self.radio.mutations,[])

    def test_partial_disable_failure_still_restores_every_control(self):
        self.radio.fail = ('svc','wifi','disable')
        with self.assertRaises(RuntimeError):
            self.guard.disable()
        self.guard.restore()
        self.assertTrue(self.guard.report['controlsRestored'])
        self.assertEqual(self.radio.mutations[-1],('svc','data','enable'))

    def test_restore_error_does_not_skip_other_controls_or_claim_success(self):
        self.guard.disable()
        self.radio.fail = ('svc','wifi','enable')
        with patch('android_offline.time.monotonic', side_effect=[0,21]):
            with self.assertRaisesRegex(RuntimeError,'restore'):
                self.guard.restore()
        self.assertEqual(self.radio.mutations[-1],('svc','data','enable'))
        self.assertFalse(self.guard.report['controlsRestored'])

    def test_radios_off_with_active_network_cannot_pass(self):
        self.radio.active_override = '101'
        with patch('android_offline.time.monotonic', side_effect=[0,21]):
            with self.assertRaisesRegex(RuntimeError,'active network'):
                self.guard.disable()
        self.guard.restore()
        self.assertNotIn('isolated',self.guard.report)


if __name__ == '__main__':
    unittest.main()
