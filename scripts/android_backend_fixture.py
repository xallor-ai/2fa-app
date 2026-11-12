"""Own a real local CIO/SQLite/SMTP fixture process; credentials stay in runtime-test."""
import json
import os
from pathlib import Path
import subprocess
import time
import urllib.request


class BackendFixture:
    def __init__(self,root,output,stop_owned,flags):
        self.root,self.output,self.stop_owned,self.flags=root,output,stop_owned,flags
        self.process=None;self.stream=None;self.fixture=None
        self.runtime=output/'runtime-test'
    def start(self):
        self.runtime.mkdir()
        java=Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java')
        assert java.is_file()
        classpath=(self.root/'server/build/device-harness-classpath.txt').read_text(encoding='utf-8')
        self.stream=(self.output/'server.log').open('w',encoding='utf-8')
        self.process=subprocess.Popen([str(java),'-Xmx256m','-cp',classpath,'com.xallor.server.AndroidAccountHarnessKt',str(self.runtime)],
            stdout=self.stream,stderr=subprocess.STDOUT,creationflags=self.flags)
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
        try:
            if self.process is not None and self.process.poll() is None:
                try:self.process.terminate()
                except Exception as error:errors.append('backend terminate '+type(error).__name__)
                self.stop_owned(self.process,'backend',errors,[])
        except Exception as error:errors.append('backend '+type(error).__name__)
        finally:
            try:
                if self.stream:self.stream.close()
            except Exception as error:errors.append('backend log '+type(error).__name__)
            try:(self.runtime/'input.json').unlink(missing_ok=True)
            except Exception as error:errors.append('backend input '+type(error).__name__)
