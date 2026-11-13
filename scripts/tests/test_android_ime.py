from pathlib import Path
import sys,tempfile,unittest,json
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_ime import ImeVisibilityLease

class ImeLeaseTest(unittest.TestCase):
 def exercise(self,initial,fail_set=False,fail_restore=False):
  with tempfile.TemporaryDirectory() as folder:
   state=[initial];calls=[]
   def device(*args):
    calls.append(args)
    if args==('shell','sync'):return ''
    if args==('shell','settings','get','secure','show_ime_with_hard_keyboard'):return state[0]
    if args[:4]==('shell','settings','put','secure'):
     state[0]=args[-1]
     if (fail_set and args[-1]=='1') or (fail_restore and args[-1]!='1'):raise RuntimeError('controlled failure')
     return ''
    if args[:4]==('shell','settings','delete','secure'):state[0]='null';return ''
    raise AssertionError(args)
   lease=ImeVisibilityLease(device,Path(folder)/'policy.json')
   if fail_set:
    with self.assertRaises(RuntimeError):lease.enable()
   else:lease.enable();self.assertEqual('1',state[0])
   if fail_restore:
    with self.assertRaises(RuntimeError):lease.restore()
    self.assertIsNot(True,lease.report.get('restored'))
   else:
    lease.restore();self.assertEqual(initial,state[0]);self.assertTrue(lease.report['restored'])
   self.assertEqual(initial,json.loads((Path(folder)/'policy.json').read_text())['original'])
 def test_restore_off(self):self.exercise('0')
 def test_preserve_already_on(self):self.exercise('1')
 def test_restore_unset(self):self.exercise('null')
 def test_partial_set_failure_remains_recoverable(self):self.exercise('0',fail_set=True)
 def test_restore_failure_cannot_claim_success(self):self.exercise('0',fail_restore=True)
