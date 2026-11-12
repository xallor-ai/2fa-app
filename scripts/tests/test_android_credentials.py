"""Cleanup ownership/error tests; not a substitute for real system authentication."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from android_credentials import TestCredentialLease


class LockSettings:
    def __init__(self, existing=False):
        self.existing = existing
        self.disabled = 'false'
        self.calls = []
        self.refuse_clear = False
        self.ignore_restore = False

    def __call__(self, *args):
        self.calls.append(args)
        command = args[2]
        if command == 'get-disabled':
            return self.disabled
        if command == 'set-pin':
            if self.existing:
                raise RuntimeError('Existing credential')
            self.existing = True
            self.disabled = 'false'
            return 'Pin set to public fixture'
        if command == 'clear':
            if self.refuse_clear:
                return 'Error'
            self.existing = False
            return 'Lock credential cleared'
        if command == 'set-disabled':
            if not self.ignore_restore:
                self.disabled = args[3]
            return ''
        raise AssertionError(args)


class CredentialOwnershipTest(unittest.TestCase):
    def test_existing_credential_is_neither_replaced_nor_cleared(self):
        shell = LockSettings(existing=True)
        lease = TestCredentialLease(shell, '123456')
        with self.assertRaises(RuntimeError):
            lease.acquire()
        lease.restore()
        self.assertTrue(shell.existing)
        self.assertFalse(any('clear' in c or '--old' in c for c in shell.calls))

    def test_restore_after_flow_failure_and_idempotent_cleanup(self):
        shell = LockSettings(); shell.disabled = 'true'
        lease = TestCredentialLease(shell, '123456')
        try:
            lease.acquire()
            raise ValueError('Device flow failed')
        except ValueError:
            lease.restore()
        calls = len(shell.calls)
        lease.restore()
        self.assertEqual(calls, len(shell.calls))
        self.assertFalse(shell.existing)
        self.assertEqual('true', shell.disabled)
        self.assertTrue(lease.removed and lease.controls_restored)

    def test_clear_failure_does_not_claim_restore_or_discard_ownership(self):
        shell = LockSettings(); lease = TestCredentialLease(shell, '123456')
        lease.acquire(); shell.refuse_clear = True
        with self.assertRaises(RuntimeError):
            lease.restore()
        self.assertTrue(lease.owned)
        self.assertFalse(lease.removed or lease.controls_restored)
        self.assertFalse(any('set-disabled' in c for c in shell.calls))

    def test_control_restore_requires_readback_and_can_finish_after_clear(self):
        shell = LockSettings(); shell.disabled = 'true'
        lease = TestCredentialLease(shell, '123456'); lease.acquire()
        shell.ignore_restore = True
        with self.assertRaises(RuntimeError):
            lease.restore()
        self.assertTrue(lease.removed)
        self.assertFalse(lease.controls_restored)
        shell.ignore_restore = False; lease.restore()
        self.assertTrue(lease.controls_restored)
        self.assertEqual(1, sum('clear' in c for c in shell.calls))

    def test_unknown_initial_state_fails_before_mutation(self):
        shell = LockSettings(); shell.disabled = 'unknown'
        lease = TestCredentialLease(shell, '123456')
        with self.assertRaises(RuntimeError):
            lease.acquire()
        lease.restore()
        self.assertEqual([('shell', 'locksettings', 'get-disabled')], shell.calls)


if __name__ == '__main__':
    unittest.main()
