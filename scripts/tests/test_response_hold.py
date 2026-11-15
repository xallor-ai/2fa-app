from pathlib import Path
import sys,threading,unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from response_hold import ResponseHold

META=dict(status=200,bodyBytes=123,sha256='a'*64)

class ResponseHoldTest(unittest.TestCase):
    def test_correlation_marker_rejects_a_previous_same_route_response(self):
        hold=ResponseHold('GET','/v1/sync/snapshot',request_marker='a'*32)
        self.assertFalse(hold.claim('GET','/v1/sync/snapshot'))
        self.assertFalse(hold.claim('GET','/v1/sync/snapshot',marker='b'*32))
        self.assertTrue(hold.claim('GET','/v1/sync/snapshot',marker='a'*32))
        self.assertTrue(hold.snapshot()['requestMarkerBound'])
    def test_one_matching_received_response_waits_for_explicit_release(self):
        hold=ResponseHold('GET','/v1/sync/snapshot',max_seconds=1)
        self.assertFalse(hold.claim('GET','/other'));self.assertTrue(hold.claim('GET','/v1/sync/snapshot'))
        self.assertFalse(hold.claim('GET','/v1/sync/snapshot'))
        result=[];worker=threading.Thread(target=lambda:result.append(hold.wait(META)),daemon=True);worker.start()
        try:
            self.assertTrue(hold.entered.wait(1));self.assertTrue(worker.is_alive())
            self.assertEqual(META,hold.snapshot()['upstream']);hold.release();worker.join(1)
            self.assertEqual([True],result)
            with self.assertRaises(RuntimeError):hold.release()
        finally:hold.cancel();worker.join(1)
    def test_cancel_and_timeout_never_release_an_auth_response(self):
        for cancel in (False,True):
            hold=ResponseHold('GET','/v1/account/keys',max_seconds=.05)
            self.assertTrue(hold.claim('GET','/v1/account/keys'))
            result=[];worker=threading.Thread(target=lambda:result.append(hold.wait(META)),daemon=True);worker.start()
            self.assertTrue(hold.entered.wait(1))
            if cancel:hold.cancel()
            worker.join(1);self.assertEqual([False],result)
            with self.assertRaises(RuntimeError):hold.release()
    def test_unreceived_or_unsafe_response_cannot_be_claimed_as_released(self):
        hold=ResponseHold('GET','/health')
        with self.assertRaises(RuntimeError):hold.release()
        for method,route,bound in [('GET','/health?secret=x',1),('HEAD','/health',1),('GET','/health',11),('GET','/health',True)]:
            with self.assertRaises(ValueError):ResponseHold(method,route,max_seconds=bound)
