"""ADB protocol boundary for an independent account-acceptance driver only."""
from pathlib import Path
import base64,json,os,re,subprocess

DRIVER='com.xallor.device.tests'
PRODUCT='com.xallor.app'

class AccountDevice:
    def __init__(self,adb:Path,serial:str):
        if not re.fullmatch('emulator-[0-9]+',serial):raise ValueError('Dedicated emulator only')
        self.adb,self.serial=Path(adb),serial;self.reverse_owned={}
        self.flags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0
    def result(self,*items,timeout=30,input=None):
        return subprocess.run([str(self.adb),'-s',self.serial,*map(str,items)],capture_output=True,input=input,timeout=timeout,creationflags=self.flags)
    def call(self,*items,timeout=30,check=True):
        result=self.result(*items,timeout=timeout)
        if check and result.returncode:raise RuntimeError('Owned ADB command failed')
        return result.stdout.decode('utf-8',errors='replace')
    def uid(self):return self.call('shell','id','-u').strip()
    def packages(self):return set(self.call('shell','pm','list','packages','--user','0','com.xallor').splitlines())
    def require_product_absent(self):
        if 'package:'+PRODUCT in self.packages():raise RuntimeError('Refuse an existing product installation')
    @staticmethod
    def driver_path(path):
        if not re.fullmatch(r'files/(account-bridge|test-evidence)/[A-Za-z0-9/_.-]+',path) or '..' in path.split('/'):
            raise ValueError('Invalid independent driver path')
        return path
    def read_driver(self,path,limit=65536):
        path=self.driver_path(path)
        result=self.result('shell','-T','run-as',DRIVER,'cat',path,timeout=15)
        if result.returncode:
            if b'No such file' in result.stderr:return None
            raise RuntimeError('Independent driver file read failed')
        if len(result.stdout)>limit:raise ValueError('Independent driver file exceeds bound')
        return result.stdout
    def read_driver_json(self,path,limit=65536):
        raw=self.read_driver(path,limit)
        if raw is None:return None
        try:return json.loads(raw)
        except (ValueError,UnicodeError):raise ValueError('Invalid independent driver JSON') from None
    def write_driver(self,path,data):
        path=self.driver_path(path)
        if not path.startswith('files/account-bridge/') or len(data)>4096:raise ValueError('Invalid bridge payload')
        parent=path.rsplit('/',1)[0]
        command=f"run-as {DRIVER} sh -c 'mkdir -p {parent} && base64 -d > {path}.tmp && mv {path}.tmp {path}'"
        result=self.result('shell','-T',command,input=base64.b64encode(data),timeout=15)
        if result.returncode:raise RuntimeError('Independent driver input transfer failed')
    def ensure_reverse(self,device_port,host_port):
        if not all(type(p) is int and 1<=p<=65535 for p in (device_port,host_port)):raise ValueError('Invalid reverse ports')
        source,target='tcp:'+str(device_port),'tcp:'+str(host_port)
        existing=[line.split()[-2:] for line in self.call('reverse','--list').splitlines() if source in line.split()]
        if existing:
            if self.reverse_owned.get(source)!=target or existing!=[[source,target]]:raise RuntimeError('Refuse an unowned reverse mapping')
            return
        self.reverse_owned[source]=target
        self.call('reverse',source,target)
    def remove_reverse(self):
        errors=[]
        for source,target in self.reverse_owned.items():
            try:
                rows=[line.split()[-2:] for line in self.call('reverse','--list').splitlines() if source in line.split()]
                if rows:
                    if rows!=[[source,target]]:raise RuntimeError('Reverse mapping ownership changed')
                    self.call('reverse','--remove',source)
            except Exception as error:errors.append(type(error).__name__)
        if errors:raise RuntimeError('Owned reverse cleanup incomplete')
    def prepare_unsecured_screen(self):
        if 'Lock credential verified successfully' not in self.call('shell','locksettings','verify'):
            raise RuntimeError('Acceptance requires an empty original device credential')
        self.call('shell','input','keyevent','KEYCODE_WAKEUP');self.call('shell','wm','dismiss-keyguard')
