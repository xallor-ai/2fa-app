from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock,patch
import json,os,queue,subprocess,sys,tempfile,threading,unittest
import psutil

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import android_emulator_tests as subject

class EmulatorCleanupTest(unittest.TestCase):
    def test_host_clear_wait_accepts_transient_emulator_exit_without_signalling(self):
        observations=iter([
            {'passed':False,'remaining':[{'pid':7}]},
            {'passed':False,'remaining':[{'pid':7}]},
            {'passed':True,'remaining':[]},
        ])
        now=[0]
        def clock():
            value=now[0];now[0]+=0.1;return value
        result=subject.await_host_clear(timeout=1,interval=0,observe=lambda:next(observations),clock=clock,sleep=lambda _:None)
        self.assertTrue(result['passed']);self.assertEqual([],result['remaining'])

    def test_observed_tree_exit_cannot_hide_unobserved_host_emulator(self):
        args=SimpleNamespace(avd='xallor_host_cleanup',suite='release',gpu='swiftshader',
            memory=2048,cores=4,visible=False)
        parent=Mock();parent.poll.return_value=0
        tree=Mock();tree.close.return_value={'stopped':True,'scope':'Observed descendants only'}
        with tempfile.TemporaryDirectory() as temp:
            output=Path(temp)
            with patch.object(subject.subprocess,'Popen',return_value=parent), \
                 patch.object(subject.subprocess,'run',return_value=SimpleNamespace(returncode=0,stdout='xallor_host_cleanup\n')), \
                 patch.object(subject,'OwnedProcessTree',return_value=tree), \
                 patch.object(subject,'wait_for_boot',side_effect=RuntimeError('controlled boot failure')), \
                 patch.object(subject,'exit_observation',create=True,side_effect=[{'passed':True},{'passed':False,'remaining':[{'pid':99999}]}]):
                with self.assertRaisesRegex(RuntimeError,'controlled boot failure'):
                    subject.run_suite(args,'unused-adb','unused-emulator',output,0)
            receipt=json.loads((output/'receipt.json').read_text())
            self.assertFalse(receipt['emulatorStopped'])
            self.assertFalse(receipt['hostAfter']['passed']);self.assertFalse(receipt['passed'])

    def test_tracker_construction_failure_stops_original_handle_without_claiming_descendants(self):
        parent=subprocess.Popen([sys.executable,'-c','import time; time.sleep(120)'],
            creationflags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0)
        args=SimpleNamespace(avd='xallor_host_cleanup',suite='release',gpu='swiftshader',
            memory=2048,cores=4,visible=False)
        try:
            with tempfile.TemporaryDirectory() as temp:
                output=Path(temp)
                with patch.object(subject.subprocess,'Popen',return_value=parent), \
                     patch.object(subject.subprocess,'run',return_value=SimpleNamespace(returncode=0,stdout='xallor_host_cleanup\n')), \
                     patch.object(subject,'OwnedProcessTree',side_effect=RuntimeError('controlled tracker failure')), \
                     patch.object(subject,'exit_observation',return_value={'passed':True}):
                    with self.assertRaisesRegex(RuntimeError,'controlled tracker failure'):
                        subject.run_suite(args,'unused-adb','unused-emulator',output,0)
                self.assertIsNotNone(parent.poll())
                receipt=json.loads((output/'receipt.json').read_text())
                self.assertFalse(receipt['passed']);self.assertFalse(receipt['emulatorStopped'])
                self.assertNotIn('processCleanup',receipt)
        finally:
            if parent.poll() is None:parent.kill();parent.wait(timeout=5)

    def test_boot_failure_after_launcher_exit_still_stops_observed_real_child(self):
        # A real child outlives its launcher, as with the emulator's Windows
        # wrapper. Never infer descendant exit from the Popen return code.
        code="import subprocess,sys,time; p=subprocess.Popen([sys.executable,'-c','import time; time.sleep(120)']); print(p.pid,flush=True); time.sleep(120)"
        parent=subprocess.Popen([sys.executable,'-u','-c',code],stdout=subprocess.PIPE,stderr=subprocess.PIPE,
            creationflags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0)
        child=None
        try:
            ready=queue.Queue()
            threading.Thread(target=lambda:ready.put(parent.stdout.readline()),daemon=True).start()
            child=psutil.Process(int(ready.get(timeout=10)));born=child.create_time()
            def failed_boot(*args,**kwargs):
                parent.terminate();parent.wait(timeout=5)
                raise RuntimeError('controlled boot failure after launcher exit')
            args=SimpleNamespace(avd='xallor_host_cleanup',suite='release',gpu='swiftshader',
                memory=2048,cores=4,visible=False)
            with tempfile.TemporaryDirectory() as temp:
                output=Path(temp)
                with patch.object(subject.subprocess,'Popen',return_value=parent), \
                     patch.object(subject.subprocess,'run',return_value=SimpleNamespace(returncode=0,stdout='xallor_host_cleanup\n')), \
                     patch.object(subject,'wait_for_boot',side_effect=failed_boot), \
                     patch.object(subject,'exit_observation',return_value={'passed':True}):
                    with self.assertRaisesRegex(RuntimeError,'controlled boot failure'):
                        subject.run_suite(args,'unused-adb','unused-emulator',output,0)
                receipt=json.loads((output/'receipt.json').read_text())
                self.assertFalse(receipt['passed'])
                self.assertTrue(not child.is_running() or child.status()==psutil.STATUS_ZOMBIE,
                    'Launcher exit left the observed child running')
                self.assertTrue(receipt['processCleanup']['descendantObserved'])
                self.assertTrue(receipt['processCleanup']['stopped'])
        finally:
            if parent.poll() is None:parent.kill();parent.wait(timeout=5)
            if child is not None:
                try:
                    if child.create_time()==born and child.is_running():child.kill()
                except psutil.NoSuchProcess:pass
            parent.stdout.close();parent.stderr.close()
