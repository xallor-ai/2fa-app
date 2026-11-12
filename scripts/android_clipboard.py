"""Scoped Windows Qt-emulator clipboard-sharing isolation; never alters guest clips.

The existing QSettings value is restored after the owned emulator exits. It is a
host-emulator preference, not an application security setting or Android fix.
"""
import json
import os
import subprocess


class RegistryClipboard:
    PATH=r'Software\Android Open Source Project\Emulator\set'
    def __init__(self):
        import winreg
        self.reg=winreg
    def read(self):
        with self.reg.OpenKey(self.reg.HKEY_CURRENT_USER,self.PATH,0,self.reg.KEY_READ) as key:
            value,kind=self.reg.QueryValueEx(key,'clipboardSharing')
        return dict(value=value,kind=kind)
    def write(self,record):
        with self.reg.OpenKey(self.reg.HKEY_CURRENT_USER,self.PATH,0,self.reg.KEY_SET_VALUE) as key:
            self.reg.SetValueEx(key,'clipboardSharing',0,record['kind'],record['value'])


def no_emulators_running():
    query="$ErrorActionPreference='Stop'; @(Get-CimInstance Win32_Process -Filter \"Name='emulator.exe' OR Name='qemu-system-x86_64.exe'\").Count"
    result=subprocess.run(['powershell.exe','-NoProfile','-NonInteractive','-Command',query],
        capture_output=True,text=True,timeout=20,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
    if result.returncode or result.stderr.strip():raise RuntimeError('Cannot establish exclusive emulator clipboard preference ownership')
    return result.stdout.strip()=='0'


class ClipboardSharing:
    def __init__(self,output,isolate=False,store=None,exclusive=None):
        self.output=output;self.isolate=isolate;self.store=store;self.exclusive=exclusive
        self.original=None;self.disabled=None
        self.receipt=dict(policy='isolate' if isolate else 'preserve',changed=False,restored=True)
    def save(self):self.output.write_text(json.dumps(self.receipt,indent=2)+'\n',encoding='utf-8')
    def __enter__(self):
        if not self.isolate:self.save();return self
        if self.store is None:
            if os.name!='nt':raise RuntimeError('This Qt preference isolation is supported only on Windows')
            self.store=RegistryClipboard()
        if not (self.exclusive or no_emulators_running)():raise RuntimeError('Another emulator is running; refusing global preference change')
        self.original=self.store.read()
        value=self.original['value']
        if isinstance(value,str) and value.lower() in ('true','false','1','0'):off='false'
        elif isinstance(value,int) and value in (0,1):off=0
        else:raise RuntimeError('Unknown emulator clipboard preference format')
        self.disabled=dict(self.original,value=off)
        # Persist recovery data before the first write, including partial setup failure.
        self.receipt.update(changed=True,restored=False,original=self.original,temporary=self.disabled)
        self.save()
        try:
            self.store.write(self.disabled);assert self.store.read()==self.disabled
            self.save();return self
        except BaseException:
            # A partial setup must also restore the exact original registry type/value.
            try:
                current=self.store.read()
                if current==self.disabled:
                    self.store.write(self.original);self.receipt.update(restored=self.store.read()==self.original)
                elif current==self.original:self.receipt.update(restored=True)
                else:self.receipt.update(restored=False,externalChangeDetected=True)
            except Exception as error:self.receipt.update(restored=False,restoreErrorType=type(error).__name__)
            self.save();raise
    def __exit__(self,*args):
        if self.isolate and self.original is not None:
            current=self.store.read()
            if current!=self.disabled:
                self.receipt.update(restored=False,externalChangeDetected=True)
                self.save();raise RuntimeError('Clipboard preference changed externally; refusing to overwrite it')
            self.store.write(self.original);self.receipt['restored']=self.store.read()==self.original
        self.save()
        if not self.receipt['restored']:raise RuntimeError('Emulator clipboard preference restoration failed')
