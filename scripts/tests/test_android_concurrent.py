"""Host orchestration checks only; never substitutes for two installed Android apps."""
import importlib.util
import copy
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock,patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
spec=importlib.util.spec_from_file_location('concurrent_driver',Path(__file__).resolve().parents[1]/'android-concurrent-tests.py')
driver=importlib.util.module_from_spec(spec);spec.loader.exec_module(driver)


class ConcurrentDriverTest(unittest.TestCase):
    def test_backend_cleanup_runs_after_failure_before_first_device(self):
        with tempfile.TemporaryDirectory() as folder:
            out=Path(folder)/'attempt'
            backend=Mock();backend.process.pid=123;backend.receipt=None
            backend.start.return_value={'port':8000,'controlPort':8001,'controlToken':'public'}
            isolated=Mock();isolated.process=None
            primary=RuntimeError('controlled AVD discovery failure')
            argv=['concurrent','--avd-a','xallor_a','--avd-b','xallor_b',
                  '--reset-test-data','--output',str(out)]
            with patch.object(sys,'argv',argv),patch.dict(driver.os.environ,{'JAVA_HOME':folder,'ANDROID_HOME':folder}), \
                 patch.object(driver.shutil,'which',return_value='adb'), \
                 patch.object(Path,'is_file',return_value=True),patch.object(Path,'read_bytes',return_value=b'public APK'), \
                 patch.object(driver,'BackendFixture',return_value=backend), \
                 patch.object(driver,'IsolatedAdb',return_value=Mock(__enter__=Mock(return_value=isolated),__exit__=Mock(return_value=False),process=None)), \
                 patch.object(driver.urllib.request,'urlopen',side_effect=RuntimeError('controlled gate cleanup error')), \
                 patch.object(driver,'command',side_effect=primary):
                with self.assertRaises(RuntimeError) as failure:driver.main()
            self.assertIs(primary,failure.exception)
            backend.close.assert_called_once()
            self.assertFalse(json.loads((out/'receipt.json').read_text())['passed'])

    def device(self,root):
        d=driver.Device('adb','emulator','xallor_fixture',5554,1024,root/'a')
        d.phase='online-a';d.process=Mock();d.process.poll.return_value=None
        d.worker=Mock();d.worker.poll.return_value=0
        return d

    def test_completed_final_barrier_is_read_even_after_instrumentation_exit(self):
        with tempfile.TemporaryDirectory() as folder:
            d=self.device(Path(folder))
            d.run=Mock(return_value=subprocess.CompletedProcess([],0,b'',b''))
            d.pull=Mock(return_value=json.dumps(dict(phase='online-a',stage='final')).encode())
            self.assertEqual('final',d.wait('final')['stage'])

    def test_exit_without_expected_barrier_and_wrong_identity_fail(self):
        with tempfile.TemporaryDirectory() as folder:
            d=self.device(Path(folder))
            d.run=Mock(return_value=subprocess.CompletedProcess([],1,b'',b''))
            with self.assertRaisesRegex(AssertionError,'Instrumentation ended'):d.wait('final')
            d.run.return_value.returncode=0
            d.pull=Mock(return_value=json.dumps(dict(phase='online-b',stage='final')).encode())
            with self.assertRaises(AssertionError):d.wait('final')

    def test_read_observation_timeout_reuses_same_handles_then_collects_barrier(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);d=self.device(root)
            process,worker=d.process,d.worker
            d.run=Mock(side_effect=[subprocess.TimeoutExpired('read-only probe',10),subprocess.CompletedProcess([],0,b'',b'')])
            d.pull=Mock(return_value=json.dumps(dict(phase='online-a',stage='final')).encode())
            self.assertEqual('final',d.wait('final')['stage'])
            self.assertIs(process,d.process);self.assertIs(worker,d.worker)
            self.assertEqual(2,d.run.call_count)
            self.assertFalse(process.terminate.called);self.assertFalse(worker.terminate.called)
            self.assertIn('same handles retained',(root/'a/barrier-observations.log').read_text(encoding='utf-8'))

    def test_system_crash_or_anr_is_never_accepted_as_healthy(self):
        with tempfile.TemporaryDirectory() as folder:
            d=self.device(Path(folder))
            for event in ['am_anr: [0,123,app]','am_crash: [0,123,app]']:
                d.text=Mock(return_value=event)
                with self.assertRaisesRegex(AssertionError,'crash/ANR'):d.health('fixture')
            d.text.return_value='normal events';d.health('fixture')

    def test_transfer_rejects_parent_paths_and_cleanup_cannot_certify_unstarted_device(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);d=driver.Device('adb','emulator','xallor_fixture',5554,1024,root/'a')
            for remote in ['private.json','files/../account.json','files/../../outside']:
                with self.assertRaises(AssertionError):d.push(remote,b'public fixture')
            d.close()
            report=json.loads((root/'a/receipt.json').read_text(encoding='utf-8'))
            self.assertFalse(report['passed']);self.assertTrue(report['emulatorStopped'])

    def test_second_stop_timeout_still_cleans_worker_closes_logs_and_writes_failed_receipt(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);d=self.device(root)
            d.process.pid=101;d.worker.pid=202
            d.process.wait.side_effect=[subprocess.TimeoutExpired('owned',1)]*3
            d.worker.poll.return_value=None
            def stopped(**kwargs):d.worker.poll.return_value=0;return 0
            d.worker.wait.side_effect=stopped
            log=io.StringIO();d.logs.append(log)
            d.close()
            self.assertTrue(d.process.terminate.called);self.assertTrue(d.process.kill.called)
            self.assertTrue(d.worker.wait.called);self.assertTrue(log.closed)
            record=json.loads((root/'a/receipt.json').read_text(encoding='utf-8'))
            self.assertFalse(record['passed']);self.assertTrue(record['instrumentationStopped'])
            self.assertFalse(record['emulatorStopped']);self.assertTrue(record['cleanupErrors'])

    def test_gate_rejects_error_status_stale_or_foreign_head_and_unwritten_release(self):
        scope=dict(accountId='account',vaultId='vault');version=dict(generation='generation',epoch=1,revision=2)
        good=dict(prepared=True,timedOut=False,upstreamStatus=200,requestId='gate',preparedAgeMillis=1,
                  head=dict(scope=scope,version=version),completed=True,released=True,downstreamWritten=True,heldMillis=10)
        driver.validate_prepared_gate(good,scope,version);driver.validate_released_gate(good,good)
        for change in [dict(upstreamStatus=401),dict(upstreamStatus=503),dict(preparedAgeMillis=12000),dict(prepared=False),
                       dict(head=dict(scope=dict(accountId='other'),version=version)),
                       dict(head=dict(scope=scope,version=dict(version,revision=3)))]:
            candidate=copy.deepcopy(good);candidate.update(change)
            with self.assertRaises(AssertionError):driver.validate_prepared_gate(candidate,scope,version)
        for change in [dict(downstreamWritten=False),dict(completed=False),dict(timedOut=True),dict(requestId='other'),dict(heldMillis=-1)]:
            candidate=copy.deepcopy(good);candidate.update(change)
            with self.assertRaises(AssertionError):driver.validate_released_gate(candidate,good)
