"""Explicit, reversible on-screen IME precondition on an owned emulator."""
import json
import time


class ImeVisibilityLease:
    def __init__(self,device,output):
        self.device,self.output=device,output
        self.original=None
        self.report={'restored':False,'contentsRecorded':False}

    def save(self):
        temporary=self.output.with_name(self.output.name+'.tmp')
        temporary.write_text(json.dumps(self.report,indent=2)+'\n',encoding='utf-8')
        temporary.replace(self.output)

    def read(self):
        value=self.device('shell','settings','get','secure','show_ime_with_hard_keyboard').strip()
        if value not in ('0','1','null'):raise RuntimeError('Unsupported IME preference')
        return value

    def enable(self):
        if self.original is not None:raise RuntimeError('IME lease already acquired')
        self.original=self.read()
        self.report.update(original=self.original,requested='1',armed=True)
        self.save()
        if self.original!='1':self.device('shell','settings','put','secure','show_ime_with_hard_keyboard','1')
        if self.read()!='1':raise RuntimeError('IME preference not applied')
        self.report['applied']=True
        self.save()

    def restore(self):
        if self.original is None:return
        try:
            if self.original=='null':self.device('shell','settings','delete','secure','show_ime_with_hard_keyboard')
            else:self.device('shell','settings','put','secure','show_ime_with_hard_keyboard',self.original)
            if self.read()!=self.original:raise RuntimeError('IME preference not restored')
            # A settings read can precede write-behind persistence. Keep a bounded
            # quiet interval before flushing guest writes; any overwrite fails.
            # This is a tested emulator precondition, not an Android durability API.
            started=time.monotonic();deadline=started+3;samples=0
            while True:
                if self.read()!=self.original:raise RuntimeError('IME preference changed during restoration')
                samples+=1
                remaining=deadline-time.monotonic()
                if remaining<=0:break
                time.sleep(min(.1,remaining))
            self.report.update(stableReadbackWindowSeconds=3,stableReadbackSamples=samples,
                               stableReadbackElapsedSeconds=round(time.monotonic()-started,3))
            self.device('shell','sync')
            self.report['guestSyncCompleted']=True
            if self.read()!=self.original:raise RuntimeError('IME preference changed while syncing')
            self.report['verificationScope']='Discrete guest readback samples plus sync; cold reboot requires separate evidence'
            self.report.update(restored=True,armed=False)
        except Exception as error:
            self.report.update(restored=False,restoreFailure=type(error).__name__)
            raise
        finally:self.save()
