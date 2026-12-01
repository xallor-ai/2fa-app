"""Dedicated AOSP30 trust bootstrap; product stays absent until unrooted."""
from pathlib import Path
import hashlib,json,os,re,socket,subprocess,time
from android_boot import wait_for_boot
from android_release_tls import system_ca_path
from android_test_resources import OwnedHostProcess, bind_owned_emulator_tree
from android_account_audit import exit_observation

def digest(path):
    with Path(path).open('rb') as stream:return hashlib.file_digest(stream,'sha256').hexdigest()

def properties(path):
    result={}
    for line in Path(path).read_text(encoding='utf-8').splitlines():
        if '=' in line and not line.lstrip().startswith('#'):
            key,value=line.split('=',1);result[key.strip()]=value.strip()
    return result

class AccountEnvironment:
    def __init__(self,sdk,avd,device,output):
        if not re.fullmatch(r'xallor_tls_[a-z0-9_]+',avd):raise ValueError('Dedicated xallor_tls_ AVD required')
        self.sdk=Path(sdk).resolve();self.avd=avd;self.device=device;self.output=output
        self.emulator=self.sdk/'emulator'/('emulator.exe' if os.name=='nt' else 'emulator')
        user=Path(os.environ.get('ANDROID_USER_HOME',str(Path.home()/'.android')))
        avdhome=Path(os.environ.get('ANDROID_AVD_HOME',str(user/'avd')))
        ini=avdhome/(avd+'.ini');location=properties(ini)
        if location.get('target')!='android-30':raise ValueError('Only proven AOSP API30 bootstrap is supported')
        self.config=Path(location['path'])/'config.ini';config=properties(self.config)
        image=Path(config['image.sysdir.1'])
        if not image.is_absolute():image=self.sdk/image
        self.image=image.resolve()
        if self.image!= (self.sdk/'system-images/android-30/default/x86_64').resolve():raise ValueError('Unproven system image')
        if config.get('tag.id')!='default' or config.get('abi.type')!='x86_64':raise ValueError('Unproven AVD configuration')
        self.files=[p for p in sorted(self.image.iterdir()) if p.is_file() and (p.suffix=='.img' or p.name.startswith('kernel-') or p.name in ('source.properties','package.xml'))]
        if not self.files or not (self.image/'system.img').is_file():raise ValueError('Incomplete SDK image')
        self.before=[dict(path=str(p),bytes=p.stat().st_size,sha256=digest(p)) for p in self.files]
        self.tree=None;self.stream=None;self.process=None
        self.report={'scope':'Environment only; ordinary read-only base images; temporary CA bind view',
                     'avd':avd,'configSha256':digest(self.config),'emulatorSha256':digest(self.emulator),'sdkImages':self.before}
    def start(self):
        self.report['hostBefore']=exit_observation()
        if not self.report['hostBefore']['passed']:raise RuntimeError('Emulator host is not isolated')
        # Do not attach to an existing emulator or claim its console ports.
        for port in (5554,5555):
            with socket.socket() as probe:
                probe.settimeout(.3)
                if probe.connect_ex(('127.0.0.1',port))==0:raise RuntimeError('Dedicated emulator console ports already occupied')
        if self.device.result('get-state').returncode==0:raise RuntimeError('Existing device')
        self.stream=(self.output/'emulator.log').open('w',encoding='utf-8')
        self.process=subprocess.Popen([str(self.emulator),'-avd',self.avd,'-port','5554','-no-window','-no-audio',
            '-no-boot-anim','-no-snapshot','-gpu','swiftshader','-memory','2048','-cores','4'],
            stdout=self.stream,stderr=subprocess.STDOUT,creationflags=self.device.flags)
        self.tree=bind_owned_emulator_tree(self.process)
        wait_for_boot(self.tree,lambda timeout:self.device.call('shell','getprop','sys.boot_completed',timeout=timeout,check=False))
        if self.avd not in self.device.call('emu','avd','name').splitlines():raise RuntimeError('Wrong AVD')
        if self.device.call('shell','getprop','ro.build.version.sdk').strip()!='30':raise RuntimeError('Wrong Android API')
        self.report['fingerprint']=self.device.call('shell','getprop','ro.build.fingerprint').strip()
        self.device.require_product_absent();self.health('startup')
        self.unroot()
    def wait_uid(self,uid):
        deadline=time.monotonic()+20
        while time.monotonic()<deadline:
            try:
                self.device.call('wait-for-device',timeout=10)
                if self.device.uid()==str(uid):return
            except RuntimeError:
                # adbd restarts during root/unroot. Keep observing the same
                # owned emulator instead of treating the reconnect as a new
                # device or failing before the requested UID is visible.
                pass
            time.sleep(.2)
        raise RuntimeError('Expected ADB identity not observed')
    def unroot(self):
        for attempt in range(3):
            try:
                if self.device.uid()=='2000':break
            except RuntimeError:
                pass
            self.device.call('unroot',check=False)
            try:self.wait_uid(2000);break
            except RuntimeError:
                if attempt==2:raise
        if self.device.uid()!='2000':raise RuntimeError('Acceptance requires shell UID')
    def health(self,label):
        data=self.device.call('logcat','-b','events','-d')
        # Events only; no logcat application messages or UI hierarchy with keys.
        (self.output/(label+'-events.log')).write_text(data,encoding='utf-8')
        if re.search(r'\bam_(anr|crash)\s*:',data):raise RuntimeError('Android system health rejected')
    def bootstrap(self,certificates):
        self.device.call('shell','am','force-stop','com.xallor.device.tests');self.device.require_product_absent()
        self.report['productInstalledDuringBootstrap']=False
        self.device.call('root');self.wait_uid(0);self.report['bootstrapRootUsed']=True
        target=system_ca_path(certificates.subject_hash);name=target.rsplit('/',1)[-1]
        backing='/data/local/tmp/xallor-tls-ca-'+str(time.monotonic_ns())
        original=self.device.call('shell','ls','-A','/system/etc/security/cacerts').splitlines()
        if name in original:raise RuntimeError('Refuse existing system CA filename')
        self.device.call('shell','mkdir','-m','0755',backing)
        self.device.call('shell','cp','-a','/system/etc/security/cacerts/.',backing+'/')
        if sorted(self.device.call('shell','ls','-A',backing).splitlines())!=sorted(original):raise RuntimeError('CA baseline copy mismatch')
        self.device.call('push',certificates.root_cert,backing+'/'+name)
        self.device.call('shell','chmod','0644',backing+'/'+name)
        self.device.call('shell','chcon','-R','u:object_r:system_security_cacerts_file:s0',backing)
        self.device.call('shell','mount','-o','bind',backing,'/system/etc/security/cacerts')
        if sorted(self.device.call('shell','ls','-A','/system/etc/security/cacerts').splitlines())!=sorted(original+[name]):raise RuntimeError('CA bind directory mismatch')
        if self.device.call('shell','sha256sum',target).split()[0]!=digest(certificates.root_cert):raise RuntimeError('CA bind bytes mismatch')
        self.report.update(backing=backing,systemCaPath=target,originalCaCount=len(original),installedCaCount=len(original)+1)
        (self.output/'mounts-after-bind.log').write_text(self.device.call('shell','cat','/proc/mounts'),encoding='utf-8')
        self.unroot();self.report['acceptanceAdbUid']=2000;self.device.require_product_absent()
    def close(self):
        try:
            if self.tree is not None:
                self.tree.capture()
                # No ADB call here: process identity cleanup works even after
                # a guest/adbd failure and never targets an unowned console.
                self.report['processCleanup']=self.tree.close()
                self.report['observedTreeStopped']=self.report['processCleanup']['stopped']
            elif self.process is None:self.report['observedTreeStopped']=True
            else:
                # An unexpected tracker-construction failure still owns this
                # Popen handle; stop it, but do not claim descendant cleanup.
                errors=[]
                if self.process.poll() is None:
                    try:self.process.terminate()
                    except Exception as error:errors.append('terminate:'+type(error).__name__)
                self.report['originalHandleCleanup']=OwnedHostProcess(self.process,'emulator handle').close(errors,timeout=3)
                self.report['originalHandleCleanupErrors']=errors
                self.report['observedTreeStopped']=False
        finally:
            if self.stream is not None:self.stream.close()
            self.report['hostAfter']=exit_observation()
            self.report['emulatorStopped']=self.report.get('observedTreeStopped',False) and self.report['hostAfter']['passed']
            self.report['sdkImagesUnchanged']=all(digest(Path(row['path']))==row['sha256'] for row in self.before)
            (self.output/'environment.json').write_text(json.dumps(self.report,indent=2)+'\n',encoding='utf-8')
        if not self.report.get('emulatorStopped') or not self.report.get('sdkImagesUnchanged'):raise RuntimeError('Environment cleanup or SDK audit incomplete')
