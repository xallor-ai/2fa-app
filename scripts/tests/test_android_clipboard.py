"""Host preference ownership/restore tests only; real clipboard behavior uses Android."""
from pathlib import Path
import sys
import tempfile
import unittest
import json
import subprocess
from unittest.mock import patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_clipboard import ClipboardSharing,no_emulators_running


class Store:
    def __init__(self):self.value=dict(value='true',kind=1);self.writes=[]
    def read(self):return dict(self.value)
    def write(self,value):self.value=dict(value);self.writes.append(dict(value))


class ClipboardSharingTest(unittest.TestCase):
    def test_setup_readback_mismatch_and_partial_write_preserve_external_decision(self):
        with tempfile.TemporaryDirectory() as folder:
            for fail in (False,True):
                store=Store();write=store.write
                def interference(value):
                    write(value)
                    if value['value']=='false':
                        store.value['value']='0'
                        if fail:raise OSError('fixture external update after partial write')
                store.write=interference;path=Path(folder)/str(fail)
                with self.assertRaises((AssertionError,OSError)):
                    with ClipboardSharing(path,True,store,lambda:True):pass
                self.assertEqual('0',store.read()['value'])
                self.assertEqual(1,len(store.writes))
                record=json.loads(path.read_text(encoding='utf-8'))
                self.assertFalse(record['restored']);self.assertTrue(record['externalChangeDetected'])

    def test_discovery_failure_is_not_treated_as_no_running_emulators(self):
        with patch('android_clipboard.subprocess.run',return_value=subprocess.CompletedProcess([],0,'0','WMI error')) as run:
            with self.assertRaises(RuntimeError):no_emulators_running()
            self.assertIn("$ErrorActionPreference='Stop'",run.call_args.args[0][-1])

    def test_partial_setup_failure_retains_recovery_record_and_restores_original(self):
        with tempfile.TemporaryDirectory() as folder:
            store=Store();original=store.read();write=store.write
            def partial(value):
                write(value)
                if value['value']=='false':raise OSError('fixture partial write')
            store.write=partial;path=Path(folder)/'receipt.json'
            with self.assertRaises(OSError):
                with ClipboardSharing(path,True,store,lambda:True):pass
            self.assertEqual(original,store.read());record=json.loads(path.read_text(encoding='utf-8'))
            self.assertTrue(record['restored']);self.assertEqual(original,record['original'])

    def test_exact_type_and_value_restored_after_body_failure(self):
        with tempfile.TemporaryDirectory() as folder:
            store=Store();original=store.read()
            with self.assertRaisesRegex(ValueError,'fixture'):
                with ClipboardSharing(Path(folder)/'receipt.json',True,store,lambda:True):
                    self.assertEqual('false',store.read()['value']);raise ValueError('fixture')
            self.assertEqual(original,store.read())

    def test_other_emulator_or_unknown_format_prevents_any_mutation(self):
        with tempfile.TemporaryDirectory() as folder:
            store=Store()
            with self.assertRaises(RuntimeError):
                with ClipboardSharing(Path(folder)/'a.json',True,store,lambda:False):pass
            self.assertFalse(store.writes)
            store.value['value']='unknown'
            with self.assertRaises(RuntimeError):
                with ClipboardSharing(Path(folder)/'b.json',True,store,lambda:True):pass
            self.assertFalse(store.writes)

    def test_external_change_is_not_overwritten_and_preserve_never_writes(self):
        with tempfile.TemporaryDirectory() as folder:
            store=Store()
            with self.assertRaisesRegex(RuntimeError,'externally'):
                with ClipboardSharing(Path(folder)/'a.json',True,store,lambda:True):store.value['value']='external'
            self.assertEqual('external',store.read()['value'])
            count=len(store.writes)
            with ClipboardSharing(Path(folder)/'b.json',False,store):pass
            self.assertEqual(count,len(store.writes))
