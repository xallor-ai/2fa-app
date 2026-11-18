"""Failure-path orchestration checks; device business acceptance is separate."""
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock,patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
spec=importlib.util.spec_from_file_location('two_device_driver',Path(__file__).resolve().parents[1]/'android-two-device-tests.py')
driver=importlib.util.module_from_spec(spec);spec.loader.exec_module(driver)


class TwoDeviceCleanupTest(unittest.TestCase):
    def test_startup_failure_preserves_primary_when_backend_cleanup_also_fails(self):
        with tempfile.TemporaryDirectory() as temp:
            out=Path(temp);args=SimpleNamespace(avd_a='xallor_a',avd_b='xallor_b')
            primary=RuntimeError('controlled startup failure')
            backend=Mock();backend.start.side_effect=primary
            backend.close.side_effect=lambda errors:errors.append('controlled cleanup failure')
            def command(items,**kwargs):
                return subprocess.CompletedProcess(items,0,'xallor_a\nxallor_b\n','')
            with patch.object(driver,'BackendFixture',return_value=backend), \
                 patch.object(driver.subprocess,'run',side_effect=command), \
                 patch.object(Path,'read_bytes',return_value=b'public APK'):
                with self.assertRaises(RuntimeError) as failure:
                    driver.run_suite(args,'adb','emulator',0,out)
            self.assertIs(primary,failure.exception)
            backend.close.assert_called_once()
            self.assertFalse((out/'summary.json').exists())

    def test_tracker_failure_still_closes_owner_and_writes_failed_phase_receipt(self):
        with tempfile.TemporaryDirectory() as temp:
            out=Path(temp);args=SimpleNamespace(avd_a='xallor_a',avd_b='xallor_b',memory=2048,gpu='swiftshader',disable_vulkan=False)
            backend=Mock();backend.start.return_value={'port':8000,'controlPort':8001}
            owner=Mock();primary=RuntimeError('controlled tracker failure');owner.start.side_effect=primary
            owner.close.return_value=dict(stopped=False,descendantObserved=False,remaining=[],errors=['unknown children'])
            def command(items,**kwargs):
                return subprocess.CompletedProcess(items,0,'xallor_a\nxallor_b\n','')
            with patch.object(driver,'BackendFixture',return_value=backend), \
                 patch.object(driver,'OwnedEmulator',return_value=owner), \
                 patch.object(driver.subprocess,'run',side_effect=command), \
                 patch.object(Path,'read_bytes',return_value=b'public APK'):
                with self.assertRaises(RuntimeError) as failure:
                    driver.run_suite(args,'adb','emulator',0,out)
            self.assertIs(primary,failure.exception)
            owner.close.assert_called_once();backend.close.assert_called_once()
            receipt=json.loads((out/'seed/receipt.json').read_text())
            self.assertFalse(receipt['passed']);self.assertFalse(receipt['emulatorStopped'])
