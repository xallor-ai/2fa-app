"""Protocol regression for write-behind settings; real cold-boot evidence is separate."""
from pathlib import Path
import json,sys,tempfile,unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_ime import ImeVisibilityLease

class DeferredSettings:
    def __init__(self,late_change=False,sync_failure=False,change_during_sync=False):
        self.memory=self.disk='0'
        self.restore_reads=0;self.restoring=False
        self.late_change,self.sync_failure,self.change_during_sync=late_change,sync_failure,change_during_sync
    def __call__(self,*args):
        key=('shell','settings')
        if args==(*key,'get','secure','show_ime_with_hard_keyboard'):
            if self.restoring:
                self.restore_reads+=1
                if self.late_change and self.restore_reads==2:self.memory='1'
            return self.memory
        if args[:4]==(*key,'put','secure'):
            self.memory=args[-1]
            if self.memory=='1':self.disk='1'
            else:self.restoring=True
            return ''
        if args==('shell','sync'):
            if self.sync_failure:raise RuntimeError('Controlled guest sync failure')
            if self.change_during_sync:self.memory='1'
            self.disk=self.memory
            return ''
        raise AssertionError(args)

class ImePersistenceTest(unittest.TestCase):
    def test_restore_flushes_the_value_that_will_be_read_on_next_boot(self):
        with tempfile.TemporaryDirectory() as folder:
            device=DeferredSettings();lease=ImeVisibilityLease(device,Path(folder)/'policy.json')
            lease.enable();self.assertEqual('1',device.disk)
            lease.restore();self.assertEqual('0',device.disk)
            self.assertTrue(lease.report['restored'])
    def test_late_setting_change_cannot_be_reported_as_restored(self):
        with tempfile.TemporaryDirectory() as folder:
            device=DeferredSettings(late_change=True);lease=ImeVisibilityLease(device,Path(folder)/'policy.json');lease.enable()
            with self.assertRaises(RuntimeError):lease.restore()
            self.assertFalse(lease.report['restored']);self.assertEqual('1',device.memory)
    def test_sync_failure_is_reported_and_stays_armed(self):
        with tempfile.TemporaryDirectory() as folder:
            device=DeferredSettings(sync_failure=True);path=Path(folder)/'policy.json';lease=ImeVisibilityLease(device,path);lease.enable()
            with self.assertRaises(RuntimeError):lease.restore()
            report=json.loads(path.read_text(encoding='utf-8'));self.assertFalse(report['restored']);self.assertTrue(report['armed'])
    def test_value_changed_during_sync_is_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            device=DeferredSettings(change_during_sync=True);lease=ImeVisibilityLease(device,Path(folder)/'policy.json');lease.enable()
            with self.assertRaises(RuntimeError):lease.restore()
            self.assertFalse(lease.report['restored'])
