from pathlib import Path
import sys,os,subprocess,threading,queue,time,unittest
import psutil
from unittest.mock import Mock,patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from owned_process_tree import OwnedProcessTree,ProcessIdentity,checked_process

FLAGS=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0

class OwnedTreeTest(unittest.TestCase):
    def test_root_only_requires_observed_identity_even_after_parent_exit(self):
        launcher=Mock(pid=12345);launcher.poll.return_value=0
        with patch('owned_process_tree.psutil.Process') as inspect:
            tree=OwnedProcessTree(launcher,require_descendant=False)
            report=tree.close(grace_seconds=0,kill_seconds=0)
        inspect.assert_not_called()
        self.assertFalse(report['stopped']);self.assertEqual([],report['tracked'])

    def test_direct_root_without_descendants_is_stopped_and_birth_time_recorded(self):
        parent=subprocess.Popen([sys.executable,'-c','import time; time.sleep(120)'],creationflags=FLAGS)
        try:
            # Some hosts inject a helper child. The root-only observation is
            # controlled here; root identity and stopping use a real process.
            with patch.object(psutil.Process,'children',return_value=[]):
                tree=OwnedProcessTree(parent,require_descendant=False)
                report=tree.close(grace_seconds=.3,kill_seconds=2)
            self.assertTrue(report['stopped'],report)
            self.assertFalse(report['descendantObserved'])
            self.assertEqual([parent.pid],[x['pid'] for x in report['tracked']])
            self.assertIsNotNone(parent.poll())
        finally:
            if parent.poll() is None:parent.kill();parent.wait(timeout=5)

    def test_reaped_root_pid_is_never_claimed_as_a_new_live_process(self):
        launcher=Mock(pid=12345);launcher.poll.return_value=0
        with patch('owned_process_tree.psutil.Process') as inspect:
            tree=OwnedProcessTree(launcher,require_descendant=True)
            report=tree.close(grace_seconds=0,kill_seconds=0)
        inspect.assert_not_called()
        self.assertFalse(report['stopped']);self.assertEqual([],report['tracked'])
    def test_reused_child_snapshot_is_not_registered(self):
        launcher=Mock(pid=12345);launcher.poll.return_value=None
        parent=Mock(pid=12345);parent.create_time.return_value=10
        child=Mock(pid=12346);child.create_time.return_value=11
        child.is_running.return_value=False
        parent.children.return_value=[child]
        with patch('owned_process_tree.psutil.Process',return_value=parent):
            tree=OwnedProcessTree(launcher,require_descendant=True)
        self.assertNotIn(child.pid,tree.identities)
        child.terminate.assert_not_called();child.kill.assert_not_called()
    def test_unrelated_replacement_with_different_parent_is_not_registered(self):
        launcher=Mock(pid=12345);launcher.poll.return_value=None
        parent=Mock(pid=12345);parent.create_time.return_value=10
        child=Mock(pid=12346);child.create_time.return_value=11
        child.is_running.return_value=True;child.ppid.return_value=54321
        parent.children.return_value=[child]
        with patch('owned_process_tree.psutil.Process',return_value=parent):
            tree=OwnedProcessTree(launcher,require_descendant=True)
        self.assertNotIn(child.pid,tree.identities)

    def test_captured_child_is_stopped_even_after_launcher_has_exited(self):
        script="import subprocess,sys,time; p=subprocess.Popen([sys.executable,'-c','import time; time.sleep(120)']); print(p.pid,flush=True); time.sleep(120)"
        parent=subprocess.Popen([sys.executable,'-u','-c',script],stdout=subprocess.PIPE,stderr=subprocess.PIPE,creationflags=FLAGS)
        child=None;tree=None
        try:
            ready=queue.Queue();threading.Thread(target=lambda:ready.put(parent.stdout.readline()),daemon=True).start()
            child=psutil.Process(int(ready.get(timeout=10)));birth=child.create_time()
            tree=OwnedProcessTree(parent,require_descendant=True);tree.capture()
            self.assertIn(child.pid,tree.identities)
            parent.terminate();parent.wait(timeout=5)
            report=tree.close(grace_seconds=.3,kill_seconds=2)
            self.assertTrue(report['stopped'],report)
            self.assertTrue(not child.is_running() or child.status()==psutil.STATUS_ZOMBIE)
        finally:
            if tree:tree.close(grace_seconds=.1,kill_seconds=1)
            if parent.poll() is None:parent.kill();parent.wait(timeout=5)
            if child is not None:
                try:
                    if child.create_time()==birth and child.is_running():child.kill()
                except psutil.NoSuchProcess:pass
            parent.stdout.close();parent.stderr.close()
    def test_birth_time_mismatch_is_refused_without_signalling_live_peer(self):
        peer=subprocess.Popen([sys.executable,'-c','import time; time.sleep(120)'],creationflags=FLAGS)
        try:
            actual=psutil.Process(peer.pid)
            with self.assertRaises(ValueError):checked_process(ProcessIdentity(peer.pid,actual.create_time()-100))
            self.assertIsNone(peer.poll())
        finally:peer.terminate();peer.wait(timeout=5)
    def test_missing_descendant_is_not_reported_as_complete_emulator_cleanup(self):
        parent=subprocess.Popen([sys.executable,'-c','pass'],creationflags=FLAGS)
        parent.wait(timeout=5);tree=OwnedProcessTree(parent,require_descendant=True)
        report=tree.close(grace_seconds=.1,kill_seconds=1)
        self.assertFalse(report['stopped']);self.assertFalse(report['descendantObserved'])
