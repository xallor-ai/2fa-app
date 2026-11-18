"""Own a production ServerMain JVM, real SMTP and local TLS acceptance front door."""
from pathlib import Path,PurePosixPath
import hashlib,os,re,subprocess,time,zipfile
from android_release_tls import create_certificates,TlsFixture
from release_mail import SmtpInbox
from android_test_resources import OwnedHostProcess

def production_environment(source):
    blocked={'JAVA_TOOL_OPTIONS','_JAVA_OPTIONS','JDK_JAVA_OPTIONS','JAVA_OPTS','CLASSPATH',
             'LD_PRELOAD','LD_LIBRARY_PATH','DYLD_INSERT_LIBRARIES','DYLD_LIBRARY_PATH'}
    return {k:v for k,v in source.items() if k.upper() not in blocked and not k.upper().startswith('XALLOR_')}

def cleanup_steps(actions):
    errors=[]
    for name,action in actions:
        try:action()
        except Exception as error:errors.append(name+':'+type(error).__name__)
    return errors


def extract_distribution(archive:Path,destination:Path,expected_sha256:str)->Path:
    if not re.fullmatch('[0-9a-f]{64}',expected_sha256):raise ValueError('Invalid distribution digest')
    with Path(archive).open('rb') as stream:
        if hashlib.file_digest(stream,'sha256').hexdigest()!=expected_sha256:raise ValueError('Distribution digest mismatch')
    destination=Path(destination).resolve()
    with zipfile.ZipFile(archive) as source:
        entries=source.infolist();seen=set()
        if len(entries)>256 or sum(e.file_size for e in entries)>128*1024*1024:raise ValueError('Distribution exceeds fixture bounds')
        for entry in entries:
            raw_name=entry.orig_filename
            name=PurePosixPath(raw_name)
            if name.is_absolute() or '..' in name.parts or chr(92) in raw_name or chr(0) in raw_name or ':' in raw_name or raw_name in seen:
                raise ValueError('Unsafe distribution member')
            if (entry.external_attr>>16)&0o170000==0o120000:raise ValueError('Linked distribution member')
            seen.add(raw_name)
        if not any(n.endswith('/lib/server-0.1.0-dev.jar') for n in seen):raise ValueError('Missing production server artifact')
        destination.mkdir(parents=True,exist_ok=False)
        for entry in entries:
            target=destination.joinpath(*PurePosixPath(entry.filename).parts)
            if not target.resolve().is_relative_to(destination):raise ValueError('Distribution escaped target')
            if entry.is_dir():target.mkdir(parents=True,exist_ok=True)
            else:
                target.parent.mkdir(parents=True,exist_ok=True)
                with target.open('xb') as output:output.write(source.read(entry))
    matches=list(destination.glob('*/lib/server-0.1.0-dev.jar'))
    if len(matches)!=1:raise ValueError('Ambiguous production distribution')
    return matches[0].parent


class AccountFixture:
    """No test-server classpath or synthesized authentication responses."""
    def __init__(self,distribution:Path,expected_sha256:str,runtime:Path,output:Path,java:Path):
        self.runtime=Path(runtime).resolve();self.runtime.mkdir(mode=0o700,parents=True,exist_ok=False)
        self.output=Path(output);self.output.mkdir(parents=True,exist_ok=True)
        self.java=Path(java);self.process=None;self.stream=None;self.inbox=None;self.front=None;self.backend_port=None;self.restart_count=0
        self.secret=self.runtime/'server.secret'
        self.certificates=None
        try:
            self.lib=extract_distribution(distribution,self.runtime/'distribution',expected_sha256)
            descriptor=os.open(self.secret,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
            with os.fdopen(descriptor,'wb') as stream:stream.write(os.urandom(32))
            self.certificates=create_certificates(self.runtime/'certs')
        except BaseException as error:
            failures=self._remove_materials()
            if failures:error.add_note('Fixture construction cleanup incomplete')
            raise
    def start(self):
        try:
            if self.inbox is not None:raise RuntimeError('Fixture already started')
            self.inbox=SmtpInbox();self._start_backend();self.front=TlsFixture(self.certificates,self.backend_port)
            return self
        except BaseException as error:
            try:self.close()
            except Exception as cleanup:error.add_note('Fixture cleanup failed: '+type(cleanup).__name__)
            raise
    def _start_backend(self):
        env=production_environment(os.environ)
        env.update(XALLOR_DATABASE=str(self.runtime/'account.db'),XALLOR_SERVER_SECRET_FILE=str(self.secret),
                   XALLOR_BIND='127.0.0.1',XALLOR_PORT='0',XALLOR_SMTP_HOST='127.0.0.1',
                   XALLOR_SMTP_PORT=str(self.inbox.port),XALLOR_SMTP_FROM='support@xallor.test',
                   XALLOR_SMTP_STARTTLS='false',XALLOR_ALLOW_LOCAL_SMTP='true')
        logfile=self.output/('production-server-'+str(self.restart_count)+'.log');self.stream=logfile.open('w',encoding='utf-8')
        self.process=subprocess.Popen([str(self.java),'-Xmx256m','-cp',str(self.lib/'*'),'com.xallor.server.ServerMainKt'],env=env,
            stdout=self.stream,stderr=subprocess.STDOUT,creationflags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0)
        deadline=time.monotonic()+60
        while time.monotonic()<deadline:
            if self.process.poll() is not None:raise RuntimeError('Production fixture exited before ready')
            text=logfile.read_text(encoding='utf-8')
            found=re.search(r'^Xallor server ready on 127\.0\.0\.1:([0-9]+)$',text,re.MULTILINE)
            if found:self.backend_port=int(found[1]);return
            time.sleep(.1)
        raise TimeoutError('Production fixture did not become ready')
    def _stop_backend(self):
        errors=[]
        try:
            if self.process is not None and self.process.poll() is None:
                try:self.process.terminate()
                except Exception as error:errors.append('terminate:'+type(error).__name__)
            OwnedHostProcess(self.process,'production backend').close(errors,timeout=5)
        finally:
            if self.stream:self.stream.close();self.stream=None
        if errors:raise RuntimeError('Production backend cleanup incomplete: '+','.join(errors))
    def restart_backend(self):
        port=self.front.port if self.front is not None else 0
        if self.front is not None:self.front.close();self.front=None
        self._stop_backend();self.restart_count+=1;self._start_backend()
        self.front=TlsFixture(self.certificates,self.backend_port,port=port)
    def close(self):
        errors=cleanup_steps([('tls',lambda:self.front.close() if self.front else None),('backend',self._stop_backend),
                              ('smtp',lambda:self.inbox.close() if self.inbox else None)])
        if self.process is None or self.process.poll() is not None:
            errors.extend(self._remove_materials())
        else:errors.append('backend:still-running')
        if errors:raise RuntimeError('Account fixture cleanup incomplete: '+','.join(errors))
    def _remove_materials(self):
        errors=[]
        paths=[self.secret]+[self.runtime/'certs'/name for name in ('valid.key','wrong-san.key','untrusted.key')]
        for path in paths:
            try:
                if not path.resolve().is_relative_to(self.runtime):raise ValueError('Fixture material escaped runtime')
                path.unlink(missing_ok=True)
            except Exception as error:errors.append('material:'+type(error).__name__)
        return errors
