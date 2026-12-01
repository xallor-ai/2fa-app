"""Shared owned emulator, byte-preserving ADB and reverse mapping primitives.

Only explicit dedicated debug/independent-driver files are accessible via run-as.
Process receipts cover observed birth-time-verified descendants, never all host PIDs.
"""
import base64
import hashlib
import os
import re
import subprocess
import time
import uuid
from owned_process_tree import OwnedProcessTree
from android_reverse import ReverseLease

FLAGS = subprocess.CREATE_NO_WINDOW if os.name == 'nt' else 0


class Device:
    PACKAGES = frozenset(('com.xallor.app.debug', 'com.xallor.device.tests'))
    LIMIT = 16 * 1024 * 1024

    def __init__(self, adb, serial):
        if not re.fullmatch(r'emulator-\d+', serial):raise ValueError('Dedicated emulator required')
        self.adb,self.serial=adb,serial
        self.reverse_lease=ReverseLease(lambda *args,**kwargs:self.text(*args,**kwargs))
        self.reverse_owned=self.reverse_lease.owned

    def run(self,*args,timeout=30,check=True,input=None):
        result=subprocess.run([str(self.adb),'-s',self.serial,*map(str,args)],capture_output=True,
                              input=input,timeout=timeout,creationflags=FLAGS)
        if check and result.returncode:raise RuntimeError('Owned ADB command failed')
        return result

    def text(self,*args,**kwargs):
        return self.run(*args,**kwargs).stdout.decode('utf-8',errors='replace')

    @classmethod
    def private_path(cls,package,path):
        if package not in cls.PACKAGES or '..' in path.split('/') or not (
            re.fullmatch(r'files/[A-Za-z0-9/_.-]+',path) or path == 'no_backup/active-vault'):
            raise ValueError('Invalid scoped test path')
        return path

    def write_private(self,package,path,data,timeout=30):
        self.private_path(package,path)
        if not path.startswith('files/'):
            raise ValueError('Read-only scoped path')
        if len(data)>self.LIMIT:raise ValueError('Test input exceeds bound')
        parent=path.rsplit('/',1)[0]
        temporary=path+'.tmp-'+uuid.uuid4().hex
        command=f"run-as {package} sh -c 'mkdir -p {parent} && base64 -d > {temporary} && mv {temporary} {path}'"
        primary=None
        cleanup=[]
        try:
            self.run('shell','-T',command,input=base64.b64encode(data),timeout=timeout)
            self.verify_digest(package,path,data,timeout=timeout)
        except Exception as error:
            primary=error
        try:
            # Only this operation's unique temporary file, never another run's path.
            self.run('shell','-T','run-as',package,'rm','-f',temporary,timeout=timeout)
        except Exception as error:
            cleanup.append(error)
        if primary is not None:
            if cleanup: raise RuntimeError('Private transfer failed and cleanup failed') from primary
            raise primary
        if cleanup: raise RuntimeError('Private transfer cleanup failed') from cleanup[0]

    def verify_digest(self,package,path,data,timeout=30):
        expected=self.text('shell','-T','run-as',package,'sha256sum',path,timeout=timeout).split()
        if not expected or not re.fullmatch(r'[a-f0-9]{64}',expected[0]) or expected[0]!=hashlib.sha256(data).hexdigest():
            raise ValueError('Device test bytes differ')

    def read_private(self,package,path,timeout=30):
        self.private_path(package,path)
        encoded=self.run('shell','-T','run-as',package,'base64',path,timeout=timeout).stdout
        if len(encoded)>(self.LIMIT*2):raise ValueError('Test output exceeds bound')
        try:data=base64.b64decode(b''.join(encoded.split()),validate=True)
        except ValueError:raise ValueError('Invalid test transfer encoding') from None
        if len(data)>self.LIMIT:raise ValueError('Test output exceeds bound')
        self.verify_digest(package,path,data,timeout=timeout)
        return data

    def ensure_reverse(self,device_port,host_port):
        return self.reverse_lease.ensure(device_port,host_port)

    def remove_reverse(self,device_port=None):
        return self.reverse_lease.close(device_port)


def bind_owned_emulator_tree(process, wait=1.5):
    """Own a spawned emulator under the current process model.

    Current Google emulator packages often keep one long-lived process instead
    of a launcher+qemu tree. Require a descendant when one appears; otherwise
    own the surviving root. Later capture() still tracks children that spawn.
    """
    tree=OwnedProcessTree(process,require_descendant=True)
    deadline=time.monotonic()+wait
    while time.monotonic()<deadline:
        if process.poll() is not None:break
        tree.capture()
        if any(pid!=process.pid for pid in tree.identities):
            break
        time.sleep(.05)
    else:
        if process.poll() is None and tree.root is not None and not any(pid!=process.pid for pid in tree.identities):
            tree.require_descendant=False
    return tree


def clear_debug_application(adb, serial, package, timeout=15):
    """Force-stop then pm clear, and wait until no_backup is actually empty.

    Current emulator userdata persists across -no-snapshot boots of the same AVD,
    and API 35 can leave credential-encrypted files after pm clear while the old
    process is still dying. UI tests that require a dedicated empty vault must
    observe that emptiness, not only the pm clear Success token.
    """
    if package not in Device.PACKAGES:raise ValueError('Invalid scoped package')
    if not re.fullmatch(r'emulator-\d+', serial):raise ValueError('Dedicated emulator required')
    def shell(*args, command_timeout=30):
        return subprocess.run([str(adb),'-s',serial,'shell',*args],capture_output=True,
                              text=True,encoding='utf-8',errors='replace',timeout=command_timeout,
                              creationflags=FLAGS)
    shell('am','force-stop',package)
    cleared=shell('pm','clear',package)
    if cleared.returncode != 0 or (cleared.stdout or '').strip() != 'Success':
        raise RuntimeError(f'pm clear failed for {package}: {((cleared.stdout or "")+(cleared.stderr or ""))[:400]}')
    deadline=time.monotonic()+timeout
    leftover=''
    while time.monotonic()<deadline:
        listing=shell('run-as',package,'ls','-A','no_backup')
        leftover=((listing.stdout or '')+(listing.stderr or '')).strip()
        # Only the precise missing-directory response is an empty-state result.
        # Offline devices, run-as denial and permission failures are not evidence.
        missing = listing.returncode != 0 and re.fullmatch(
            r"ls: no_backup: No such file or directory", leftover) is not None
        if listing.returncode != 0 and not missing:
            raise RuntimeError(f'Cannot inspect private storage for {package}: {leftover[:400]}')
        if missing or not leftover:
            return
        time.sleep(.2)
    raise RuntimeError(f'Dedicated reset left app files for {package}: {leftover[:400]}')


class OwnedEmulator:
    def __init__(self):
        self.process=None
        self.tree=None
        self.receipt=None

    def start(self,command,stream,flags=FLAGS):
        if self.process is not None:raise RuntimeError('Emulator owner cannot be reused')
        self.process=subprocess.Popen(list(map(str,command)),stdout=stream,stderr=subprocess.STDOUT,creationflags=flags)
        # Keep the original handle even if tracker initialization throws.
        self.tree=bind_owned_emulator_tree(self.process)
        return self.tree

    def close(self):
        if self.receipt is not None:return self.receipt
        if self.tree is not None:
            self.receipt=self.tree.close()
        elif self.process is None:
            self.receipt=dict(stopped=True,descendantObserved=False,remaining=[],errors=[],scope='Not started')
        else:
            errors=[]
            for method in ('terminate','kill'):
                if self.process.poll() is not None:break
                try:
                    getattr(self.process,method)()
                    self.process.wait(timeout=3)
                except Exception as error:errors.append(type(error).__name__)
            self.receipt=dict(stopped=False,descendantObserved=False,remaining=[],errors=errors,
                              originalHandleStopped=self.process.poll() is not None,scope='Tracker failed; descendants unknown')
        return self.receipt


class OwnedHostProcess:
    """Bounded owner for an instrumentation/helper Popen handle.

    It never infers descendant cleanup from a launcher poll. The receipt records
    the explicit host handle and is false when the handle cannot be stopped.
    """
    def __init__(self, process=None, label='host'):
        self.process=process;self.label=label;self.receipt=None
    def close(self,errors=None,timeout=15):
        if errors is None: errors=[]
        if self.receipt is not None:return self.receipt
        primary=[]
        for action in (None,'terminate','kill'):
            if self.process is None or self.process.poll() is not None:break
            try:
                if action:getattr(self.process,action)()
                self.process.wait(timeout=timeout)
            except subprocess.TimeoutExpired:continue
            except Exception as error:primary.append(type(error).__name__)
        stopped=self.process is None or self.process.poll() is not None
        if not stopped: primary.append('still running')
        errors.extend(f'{self.label}: {value}' for value in primary)
        self.receipt=dict(label=self.label,stopped=stopped,descendantObserved=False,remaining=[],
                          errors=primary,scope='Owned host process handle only; descendants are not inferred')
        return self.receipt
