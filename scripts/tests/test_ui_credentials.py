"""Ownership/cleanup logic only; real PIN creation must be observed on Android."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from android_credentials import UiCredentialLease


class Shell:
    def __init__(self):
        self.pin = None
        self.disabled = 'true'
        self.calls = []
        self.refuse_clear = False

    def __call__(self, *args):
        self.calls.append(args)
        command = args[2]
        if command == 'get-disabled': return self.disabled
        if command == 'verify':
            supplied = args[4] if len(args) > 4 else None
            if supplied != self.pin: raise RuntimeError('Credential mismatch')
            return UiCredentialLease.VERIFIED
        if command == 'clear':
            if self.refuse_clear: raise RuntimeError('Clear failed')
            if args[4] != self.pin: raise AssertionError('Tried to clear another credential')
            self.pin = None
            return 'Lock credential cleared'
        if command == 'set-disabled':
            self.disabled = args[3]; return ''
        raise AssertionError('No shell PIN creation is permitted')


class UiCredentialOwnershipTests(unittest.TestCase):
    def test_ui_created_pin_is_owned_even_if_instrumentation_failed(self):
        shell = Shell(); lease = UiCredentialLease(shell, '123456'); lease.prepare_ui()
        shell.pin = '123456'; shell.disabled = 'false'  # Actual UI would do this.
        lease.restore(); calls = len(shell.calls); lease.restore()
        self.assertIsNone(shell.pin); self.assertEqual('true', shell.disabled)
        self.assertTrue(lease.removed and lease.controls_restored)
        self.assertEqual(calls, len(shell.calls))

    def test_failure_before_pin_creation_does_not_clear_anything(self):
        shell = Shell(); lease = UiCredentialLease(shell, '123456'); lease.prepare_ui(); lease.restore()
        self.assertTrue(lease.controls_restored)
        self.assertFalse(any(c[2] == 'clear' for c in shell.calls))

    def test_existing_credential_refuses_before_arming(self):
        shell = Shell(); shell.pin = 'other'; lease = UiCredentialLease(shell, '123456')
        with self.assertRaises(RuntimeError): lease.prepare_ui()
        lease.restore(); self.assertEqual('other', shell.pin)
        self.assertFalse(any(c[2] in ('clear', 'set-disabled') for c in shell.calls))

    def test_unexpected_new_credential_is_not_cleared(self):
        shell = Shell(); lease = UiCredentialLease(shell, '123456'); lease.prepare_ui(); shell.pin = 'other'
        with self.assertRaises(RuntimeError): lease.restore()
        self.assertEqual('other', shell.pin)
        self.assertFalse(any(c[2] in ('clear', 'set-disabled') for c in shell.calls))

    def test_failed_clear_retains_ownership_for_cleanup(self):
        shell = Shell(); lease = UiCredentialLease(shell, '123456'); lease.prepare_ui(); shell.pin = '123456'
        shell.refuse_clear = True
        with self.assertRaises(RuntimeError): lease.restore()
        self.assertTrue(lease.owned); self.assertFalse(lease.removed)
        shell.refuse_clear = False; lease.restore()
        self.assertTrue(lease.removed and lease.controls_restored)
