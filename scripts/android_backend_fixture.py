"""Own a real local CIO/SQLite/SMTP fixture process; credentials stay in runtime-test."""
import json
import os
from pathlib import Path
import subprocess
import time
import urllib.request
from owned_process_tree import OwnedProcessTree


class BackendFixture:
    def __init__(self,root,output,stop_owned,flags,runtime=None):
        self.root,self.output,self.stop_owned,self.flags=root,output,stop_owned,flags
        self.process=None;self.tree=None;self.stream=None;self.fixture=None;self.receipt=None
        self.runtime=runtime or output/'runtime-test'
        self.runtime_owned=False
    def ensure_runtime(self):
        if self.runtime.exists():
            if not self.runtime.is_dir() or any(self.runtime.iterdir()):
                raise FileExistsError(f'Backend runtime is not an owned empty directory: {self.runtime}')
        else:
            self.runtime.mkdir(parents=True)
        self.runtime_owned=True
    def start(self):
        self.ensure_runtime()
        java=Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java')
        assert java.is_file()
        classpath=(self.root/'server/build/device-harness-classpath.txt').read_text(encoding='utf-8')
        self.stream=(self.output/'server.log').open('w',encoding='utf-8')
        self.process=subprocess.Popen([str(java),'-Xmx256m','-cp',classpath,'com.xallor.server.AndroidAccountHarnessKt',str(self.runtime)],
            stdout=self.stream,stderr=subprocess.STDOUT,creationflags=self.flags)
        # The harness owns the JVM root directly; unlike an emulator launcher,
        # a clean run is valid even when Java has no separately observed child.
        # Any descendants that do appear remain birth-time tracked by the tree.
        self.tree=OwnedProcessTree(self.process,require_descendant=False)
        deadline=time.monotonic()+90
        while time.monotonic()<deadline:
            assert self.process.poll() is None,'Backend exited before ready'
            if (self.runtime/'input.json').exists() and 'harness ready' in (self.output/'server.log').read_text(encoding='utf-8'):
                self.fixture=json.loads((self.runtime/'input.json').read_text(encoding='utf-8'));return self.fixture
            time.sleep(.25)
        raise TimeoutError('Backend initialization')
    def audit(self):
        request=urllib.request.Request(f'http://127.0.0.1:{self.fixture["controlPort"]}/sync-audit',
            headers={'Authorization':'Bearer '+self.fixture['controlToken']})
        with urllib.request.urlopen(request,timeout=10) as response:return json.load(response)
    def close(self,errors):
        primary=None;cleanup=[]
        try:
            if self.tree is not None:
                try:
                    if self.process is not None and self.process.poll() is None:
                        try:self.process.terminate()
                        except Exception as error:primary=error
                    self.receipt=self.tree.close()
                except Exception as error:
                    if primary is None:primary=error
            elif self.process is not None:
                try:
                    if self.process.poll() is None:
                        try:self.process.terminate()
                        except Exception as error:primary=error
                    self.stop_owned(self.process,'backend',errors,[])
                except Exception as error:cleanup.append('backend fallback '+type(error).__name__)
        except Exception as error:
            if primary is None:primary=error
        finally:
            try:
                if self.stream:self.stream.close()
            except Exception as error:cleanup.append('backend log '+type(error).__name__)
            for path in ((self.runtime/'input.json',) if self.runtime_owned else ()):
                try:path.unlink(missing_ok=True)
                except Exception as error:cleanup.append('backend input '+type(error).__name__)
            if self.receipt is None:
                self.receipt=dict(stopped=self.process is None,
                    descendantObserved=False,remaining=[],errors=['Tracker unavailable'] if self.process is not None else [])
            if (self.receipt.get('stopped') is not True or self.receipt.get('remaining') or self.receipt.get('errors')):
                cleanup.append('backend tree cleanup incomplete')
            (self.output/'backend-receipt.json').write_text(json.dumps({
                'passed':bool(self.receipt.get('stopped')) and not cleanup and primary is None,
                'scope':'Owned backend JVM and observed descendants; only acquired runtime input removed; runtime database remains local evidence',
                'runtimeOwned':self.runtime_owned,'inputRemovalApplicable':self.runtime_owned,
                'receipt':self.receipt,'cleanupErrors':cleanup,
                'primaryFailure':type(primary).__name__ if primary else None},indent=2)+'\n',encoding='utf-8')
        if primary is not None: errors.append('backend primary '+type(primary).__name__)
        errors.extend(cleanup)
