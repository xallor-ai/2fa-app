from pathlib import Path
import sys,unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from release_cancel_bridge import CancelBridge

CASE='a'*32
def event(seq,name,**changes):return dict(version=1,caseId=CASE,mode='back',sequence=seq,event=name)|changes
def held(**changes):return dict(method='GET',route='/v1/account/keys',receivedUpstream=True,released=False,cancelled=False,timedOut=False,proxyWriteCompleted=False,
    upstream=dict(status=200,bodyBytes=500,sha256='b'*64))|changes

class CancelBridgeTest(unittest.TestCase):
    def test_release_requires_real_upstream_and_completed_native_action(self):
        bridge=CancelBridge(CASE,'back');bridge.accept(event(1,'ready'));bridge.armed()
        with self.assertRaises(ValueError):bridge.released(held(released=True))
        bridge.held(held());bridge.accept(event(2,'acted'));reply=bridge.released(held(released=True))
        self.assertEqual('released',reply['event']);self.assertTrue(bridge.complete)
    def test_another_received_reply_cannot_be_substituted_at_release(self):
        bridge=CancelBridge(CASE,'back');bridge.accept(event(1,'ready'));bridge.armed();bridge.held(held());bridge.accept(event(2,'acted'))
        with self.assertRaises(ValueError):bridge.released(held(released=True,route='/v1/sync/snapshot'))
        with self.assertRaises(ValueError):bridge.released(held(released=True,upstream=dict(status=200,bodyBytes=500,sha256='c'*64)))
    def test_wrong_identity_sequence_and_truthy_fields_cannot_advance(self):
        for change in ({'caseId':'b'*32},{'mode':'switch'},{'sequence':True},{'event':'acted'},{'extra':'value'}):
            bridge=CancelBridge(CASE,'back')
            with self.assertRaises(ValueError):bridge.accept(event(1,'ready',**change))
        bridge=CancelBridge(CASE,'back');bridge.accept(event(1,'ready'));bridge.armed()
        with self.assertRaises(ValueError):bridge.accept(event(1,'ready'))
        with self.assertRaises(ValueError):bridge.accept(event(2,'acted'))
    def test_gate_error_or_wrong_route_never_proves_hold(self):
        for change in ({'receivedUpstream':'true'},{'timedOut':True},{'route':'/v1/sync/snapshot'},{'upstream':dict(status=401,bodyBytes=31,sha256='b'*64)}):
            bridge=CancelBridge(CASE,'back');bridge.accept(event(1,'ready'));bridge.armed()
            with self.assertRaises(ValueError):bridge.held(held(**change))
