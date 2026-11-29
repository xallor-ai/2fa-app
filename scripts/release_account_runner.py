"""Configured release account acceptance using real production service and SMTP.

Runs an explicit bounded account matrix; other sync/lock cases remain open.
Private material stays in the unique runtime; reports contain no mail/code/key.
"""
from pathlib import Path
import argparse,json,os,re,subprocess,time,uuid
from cryptography import x509
from cryptography.hazmat.primitives import hashes
from android_account_device import AccountDevice,DRIVER,PRODUCT
from android_account_environment import AccountEnvironment,digest
from android_adb import IsolatedAdb
from android_ime import ImeVisibilityLease
from android_account_apk import verify_identity
from release_account_fixture import AccountFixture,cleanup_steps
from release_code_bridge import PendingCodeBroker
from release_account_oracle import AccountOracle
from release_account_tls import execute_product_tls
from release_response_hold import execute_response_hold
from release_account_cancel import execute_cancellation
from android_launch_diagnostics import collect_launch_failure
from android_crash_diagnostics import summarize_crash
from release_cloud_management import execute_management
from android_test_resources import OwnedHostProcess

ROOT=Path(__file__).resolve().parents[1]

def verified_file(path,expected):
    path=Path(path).resolve()
    if not re.fullmatch('[0-9a-f]{64}',expected) or digest(path)!=expected:raise ValueError('Artifact digest mismatch')
    return path

def validate_account_proof(proof,deliveries,text):
    if not isinstance(proof,dict):raise ValueError('Missing native account proof')
    for key in ('passed','registeredWithActualSmtp','defaultSyncEnabled','realCloudRowReadBack','coldAccountAndOtpPersisted','passwordLoginAndSyncVerified'):
        if proof.get(key) is not True:raise ValueError('Incomplete native account proof')
    for key in ('productPrivateFilesRead','appDebuggable','productionDebugHooksUsed','credentialsRecorded'):
        if proof.get(key) is not False:raise ValueError('Invalid release boundary')
    pids=[]
    for key in ('firstPid','secondPid'):
        value=proof.get(key)
        if type(value) not in (str,int) or not re.fullmatch('[1-9][0-9]*',str(value)):raise ValueError('Invalid native PID proof')
        pids.append(int(value))
    if pids[0]==pids[1] or deliveries!=1:raise ValueError('Invalid cold process or SMTP proof')
    if 'OK (1 test)' not in text or any(x in text for x in ('FAILURES','INSTRUMENTATION_FAILED','INSTRUMENTATION_ABORTED')):raise ValueError('Native account test failed')

def finish_report(report,output):
    # Cleanup is part of success, not merely advisory output beside exit zero.
    if report.get('cleanupErrors') or report.get('passed') is not True:report['passed']=False
    temporary=Path(output)/'report.json.tmp'
    temporary.write_text(json.dumps(report,indent=2)+'\n',encoding='utf-8');temporary.replace(Path(output)/'report.json')
    return 0 if report['passed'] else 1

def validate_recovery_proof(proof,mode,case,deliveries,text):
    if not isinstance(proof,dict) or proof.get('caseId')!=case or proof.get('mode')!=mode:raise ValueError('Recovery identity mismatch')
    required=['passed','freshLocalTokensEmpty','syncEnabledAfterRecovery','cloudTokenAndIndependentOtpRestored','coldAccountAndOtpPersisted']
    required+=['wrongPasswordRejected'] if mode=='password' else ['wrongEmailCodeRejected','emailIdentityAloneKeptTokensEmpty','wrongUnlockKeptTokensEmpty']
    if mode not in ('password','email-password','email-recovery') or any(proof.get(k) is not True for k in required):raise ValueError('Incomplete recovery proof')
    for key in ('appDebuggable','productPrivateFilesRead','productionDebugHooksUsed','credentialsRecorded','appLock'):
        if proof.get(key) is not False:raise ValueError('Invalid recovery boundary')
    uids=[proof.get('driverUid'),proof.get('appUid')]
    if any(type(x) is not int or x<10000 for x in uids) or uids[0]==uids[1]:raise ValueError('Independent recovery UID missing')
    pids=[proof.get('firstPid'),proof.get('secondPid')]
    if any(not isinstance(x,str) or not re.fullmatch('[1-9][0-9]*',x) for x in pids) or pids[0]==pids[1]:raise ValueError('Recovery cold PID missing')
    if deliveries!=(0 if mode=='password' else 1):raise ValueError('Recovery SMTP delivery mismatch')
    if 'OK (1 test)' not in text or any(x in text for x in ('FAILURES','INSTRUMENTATION_FAILED','INSTRUMENTATION_ABORTED')):raise ValueError('Native recovery failed')

class AccountRun:
    def __init__(self,args,output,runtime):
        self.args=args;self.output=output;self.runtime=runtime
        self.fixture=None;self.environment=None;self.server=None;self.ime=None
        self.oracles=[];self.case_config=None;self.broker=None;self.credential=None
        self.phase='init'
        self.product_owned=False;self.driver_owned=False
        self.device=AccountDevice(args.sdk/'platform-tools'/('adb.exe' if os.name=='nt' else 'adb'),'emulator-5554')
        self.report={'passed':False,'wholeGoalComplete':False,'scope':'Configured R8 account baseline and explicitly selected optional cases',
                     'baselineAppLock':'OFF','optionalScope':'Read each optional native case proof for its own lock/sync conditions',
                     'runtimeExcludedFromEvidence':True,'cases':[],'actualSmtpCodeDeliveries':0}
    def probe(self,case,mode,expected,present):
        device=self.device;front=self.fixture.front
        device.call('shell','am','force-stop',DRIVER);front.set_certificate(mode);device.ensure_reverse(18443,front.port)
        before=front.counts()
        text=device.call('shell','am','instrument','-w','-r','-e','class',DRIVER+'.TlsEnvironmentTest','-e','caseId',case,
            '-e','origin','https://127.0.0.1:18443/health','-e','expected',expected,'-e','rootSha256',self.root_sha,
            '-e','rootExpected',str(present).lower(),DRIVER+'/androidx.test.runner.AndroidJUnitRunner',timeout=90)
        (self.output/(case+'-instrumentation.log')).write_text(text,encoding='utf-8')
        proof=device.read_driver_json('files/test-evidence/tls-'+case+'.json');after=front.counts()
        forwarded=after['forwarded']-before['forwarded'];completed=after['responsesCompleted']-before['responsesCompleted']
        if not isinstance(proof,dict) or proof.get('passed') is not True or proof.get('rootPresentInDefaultIssuers') is not present:raise ValueError('TLS environment proof rejected')
        if 'OK (1 test)' not in text or 'FAILURES' in text or 'INSTRUMENTATION_FAILED' in text:raise ValueError('TLS environment native test failed')
        if forwarded!=(1 if expected=='valid' else 0) or completed!=forwarded:raise ValueError('TLS environment independent forwarding rejected')
        (self.output/(case+'.json')).write_text(json.dumps(proof,indent=2)+'\n',encoding='utf-8')
        self.report['cases'].append(dict(case=case,mode=mode,passed=True,scope='Environment only',forwardAttempts=forwarded,upstreamResponsesCompleted=completed))
    def business(self):
        device=self.device;fixture=self.fixture
        fixture.front.set_certificate('valid');device.ensure_reverse(18443,fixture.front.port)
        device.require_product_absent()
        if 'Success' not in device.call('shell','pm','clear',DRIVER):raise RuntimeError('Driver reset failed')
        verified_file(self.args.app_apk,self.args.app_apk_sha256)
        self.product_owned=True
        if 'Success' not in device.call('install',self.args.app_apk,timeout=120):raise RuntimeError('Product install failed')
        case=uuid.uuid4().hex;email=case+'@xallor.test';broker=PendingCodeBroker(case,email,fixture.inbox)
        config=dict(caseId=case,email=email,password='public-release-network-password-123')
        if self.args.verify_recovery:config['captureRecovery']=True
        self.case_config=config;self.broker=broker
        device.write_driver('files/account-bridge/config.json',json.dumps(config).encode())
        device.prepare_unsecured_screen()
        self.ime=ImeVisibilityLease(device.call,self.output/'ui-ime-policy.json');self.ime.enable()
        logfile=self.output/'account-ui-instrumentation.log'
        returncode=self.instrument_with_mail('ReleaseAccountUiTest',logfile,broker,case)
        proof=device.read_driver_json('files/test-evidence/release-account-ui.json')
        # Independent driver's schema contains only redacted proof/known labels.
        for name in ('release-account-ui','account-button-targets','account-public-status'):
            raw=device.read_driver('files/test-evidence/'+name+'.json')
            if raw is not None:(self.output/(name+'.json')).write_bytes(raw)
        validate_account_proof(proof,self.report['actualSmtpCodeDeliveries'],logfile.read_text(encoding='utf-8'))
        if self.args.verify_recovery and proof.get('recoveryCapturedThroughPublicCopy') is not True:raise ValueError('Public recovery-copy prerequisite missing')
        if returncode!=0:raise RuntimeError('Native account client failed')
        self.report['accountUiPassed']=True
    def instrument_with_mail(self,test_class,logfile,broker,case,step=None):
        if test_class not in ('ReleaseAccountUiTest','ReleaseAccountRecoveryTest','ReleaseAccountTlsTest','ReleaseAccountCancelTest','ReleaseCloudManagementTest'):raise ValueError('Invalid native account class')
        device=self.device;native=None;seen=None;primary=None
        with logfile.open('w',encoding='utf-8') as log:
            native=subprocess.Popen([str(device.adb),'-s',device.serial,'shell','am','instrument','-w','-r','-e','class',
                DRIVER+'.'+test_class,DRIVER+'/androidx.test.runner.AndroidJUnitRunner'],stdout=log,stderr=subprocess.STDOUT,creationflags=device.flags)
            try:
                deadline=time.monotonic()+300
                while native.poll() is None:
                    self.environment.tree.capture()
                    if time.monotonic()>=deadline:raise TimeoutError('Native account run deadline')
                    request=device.read_driver_json('files/account-bridge/'+case+'/request.json',limit=2048)
                    if request is not None and request!=seen:
                        reply=broker.deliver(request,timeout=10)
                        device.write_driver('files/account-bridge/'+case+'/response.json',json.dumps(reply).encode());seen=request
                        self.report['actualSmtpCodeDeliveries']+=1
                    if step is not None:
                        try:step()
                        except Exception as error:
                            # The host may intentionally stop instrumentation
                            # after a strict stage assertion. Preserve only
                            # type/bounded stage metadata; the raw exception
                            # may contain request data and is never exported.
                            self.report['hostStepFailureType']=type(error).__name__
                            self.report['hostStepFailureStage']=getattr(step,'stage','unknown')
                            raise
                    time.sleep(.2)
                native.wait(timeout=5)
            except BaseException as error:
                primary=error
                raise
            finally:
                cleanup=[]
                if native.poll() is None:
                    # A failing guest call must not leave the owned host client.
                    try:device.call('shell','am','force-stop',DRIVER,check=False)
                    except Exception as error:cleanup.append('guest force-stop:'+type(error).__name__)
                    try:native.terminate()
                    except Exception as error:cleanup.append('terminate:'+type(error).__name__)
                OwnedHostProcess(native,'native instrumentation').close(cleanup,timeout=10)
                if cleanup:self.report.setdefault('instrumentationCleanupErrors',[]).extend(cleanup)
                # Flush the file before inspecting only the known failure marker.
                # Do not change the result, relaunch, increase timeouts or dump UI.
                log.flush()
                if 'System did not report a successful launch' in logfile.read_text(encoding='utf-8',errors='replace'):
                    try:collect_launch_failure(device,logfile.with_name(logfile.stem+'-launch-diagnostics.json'))
                    except Exception as error:self.report.setdefault('diagnosticErrors',[]).append(type(error).__name__)
                if 'Process crashed.' in logfile.read_text(encoding='utf-8',errors='replace'):
                    try:
                        crash=device.call('logcat','-b','crash','-d',timeout=15)
                        (logfile.with_name(logfile.stem+'-crash-diagnostics.json')).write_text(json.dumps(summarize_crash(crash),indent=2)+'\n',encoding='utf-8')
                    except Exception as error:self.report.setdefault('diagnosticErrors',[]).append(type(error).__name__)
                if cleanup and primary is None:raise RuntimeError('Native instrumentation cleanup incomplete')
        return native.returncode
    def verify_cloud(self):
        config=self.case_config
        if config is None:raise RuntimeError('Native registration prerequisite missing')
        first=AccountOracle(self.fixture.front.port,self.fixture.certificates.root_cert,config['email'],config['password'])
        self.oracles.append(first);first.login();before=first.read_snapshot()
        self.device.call('shell','am','force-stop',PRODUCT)
        self.report['beforeBackendRestartHttpTrace']=self.fixture.front.counts()
        old=self.fixture.process;old_pid=old.pid
        self.fixture.restart_backend()
        if old.poll() is None or self.fixture.process.pid==old_pid:raise RuntimeError('Actual backend process replacement required')
        self.device.ensure_reverse(18443,self.fixture.front.port)
        retained=first.read_snapshot()
        second=AccountOracle(self.fixture.front.port,self.fixture.certificates.root_cert,config['email'],config['password'])
        self.oracles.append(second);second.login();fresh=second.read_snapshot()
        if any(p['ciphertextSha256']!=before['ciphertextSha256'] or p['version']!=before['version'] for p in (retained,fresh)):raise ValueError('Cloud ciphertext or version changed across backend restart')
        proof=dict(passed=True,scope='Independent password-authenticated read/decryption of actual UI-uploaded snapshot; real production JVM restart',
            productStoppedBeforeHostRestart=True,productionJvmRestarted=True,oldBackendPid=old_pid,newBackendPid=self.fixture.process.pid,
            existingSessionReadAfterRestart=True,newPasswordSessionReadAfterRestart=True,exactCiphertextAndVersionPersisted=True,
            plaintextOrCredentialsRecorded=False,productPrivateFilesRead=False,before=before,retainedSession=retained,newSession=fresh)
        (self.output/'independent-cloud-oracle.json').write_text(json.dumps(proof,indent=2)+'\n',encoding='utf-8')
        self.report['independentCloudAndBackendRestartPassed']=True
    def verify_recovery(self):
        if self.case_config is None or self.broker is None or not self.oracles:raise RuntimeError('Verified cloud prerequisite missing')
        self.report['recoveryCases']=[]
        for mode in ('password','email-password','email-recovery'):
            self.reinstall_product()
            config=self.case_config|dict(recoveryMode=mode,mailSequence=self.broker.sequence+1)
            self.device.write_driver('files/account-bridge/config.json',json.dumps(config).encode())
            before=self.report['actualSmtpCodeDeliveries'];logfile=self.output/('recovery-'+mode+'-instrumentation.log')
            result=self.instrument_with_mail('ReleaseAccountRecoveryTest',logfile,self.broker,config['caseId'])
            proof=self.device.read_driver_json('files/test-evidence/release-account-recovery-'+mode+'.json')
            if proof is not None:(self.output/('release-account-recovery-'+mode+'.json')).write_text(json.dumps(proof,indent=2)+'\n',encoding='utf-8')
            validate_recovery_proof(proof,mode,config['caseId'],self.report['actualSmtpCodeDeliveries']-before,logfile.read_text(encoding='utf-8'))
            if result!=0:raise RuntimeError('Native recovery client failed')
            cloud=self.oracles[-1].read_snapshot()
            self.report['recoveryCases'].append(dict(mode=mode,passed=True,freshProductInstalled=True,independentCloudRead=cloud))
        self.report['freshProductRecoveryMatrixPassed']=True
    def reinstall_product(self):
        if not self.product_owned:raise RuntimeError('Refuse unowned product reset')
        self.device.call('shell','am','force-stop',PRODUCT)
        if 'Success' not in self.device.call('uninstall',PRODUCT):raise RuntimeError('Owned fresh-product uninstall failed')
        self.device.require_product_absent();verified_file(self.args.app_apk,self.args.app_apk_sha256)
        if 'Success' not in self.device.call('install',self.args.app_apk,timeout=120):raise RuntimeError('Fresh product install failed')
    def execute(self):
        args=self.args
        self.phase='artifact-inputs'
        inputs=[]
        for key in ('app_apk','driver_apk','server_distribution'):
            path=verified_file(getattr(args,key),getattr(args,key+'_sha256'))
            inputs.append(dict(role=key,path=str(path),bytes=path.stat().st_size,sha256=digest(path)))
        inputs.extend(dict(role='hostScript',path=p.name,sha256=digest(p)) for p in sorted((ROOT/'scripts').glob('*.py')))
        (self.output/'inputs.json').write_text(json.dumps(inputs,indent=2)+'\n',encoding='utf-8')
        aapt2=args.sdk/'build-tools/36.0.0'/('aapt2.exe' if os.name=='nt' else 'aapt2')
        verify_identity(args.app_apk,aapt2,PRODUCT,False,self.output/'product-identity.json')
        verify_identity(args.driver_apk,aapt2,DRIVER,True,self.output/'driver-identity.json')
        self.phase='fixture-construct'
        self.environment=AccountEnvironment(args.sdk,args.avd,self.device,self.output)
        self.fixture=AccountFixture(args.server_distribution,args.server_distribution_sha256,self.runtime/'account',self.output/'service',args.java)
        self.root_sha=x509.load_pem_x509_certificate(self.fixture.certificates.root_cert.read_bytes()).fingerprint(hashes.SHA256()).hex()
        self.report.update(rootDerSha256=self.root_sha,appSha256=args.app_apk_sha256,driverSha256=args.driver_apk_sha256,serverSha256=args.server_distribution_sha256)
        self.phase='fixture-start'
        self.fixture.start()
        self.server=IsolatedAdb(str(self.device.adb),self.output);self.server.__enter__()
        self.phase='adb-environment-start'
        self.environment.start()
        self.phase='driver-preflight'
        if 'package:'+DRIVER in self.device.packages():raise RuntimeError('Refuse an existing independent driver')
        verified_file(args.driver_apk,args.driver_apk_sha256)
        self.driver_owned=True
        self.phase='driver-install'
        if 'Success' not in self.device.call('install',args.driver_apk,timeout=120):raise RuntimeError('Driver install failed')
        self.phase='tls-environment-preflight'
        self.probe('before-system-ca','valid','untrusted',False)
        self.environment.bootstrap(self.fixture.certificates)
        self.probe('valid-system-ca','valid','valid',True)
        self.probe('wrong-san-system-ca','wrong-san','wrong-san',True)
        self.probe('untrusted-issuer-system-ca','untrusted','untrusted',True)
        self.phase='baseline-business';self.business()
        if args.verify_cloud:self.phase='cloud-oracle';self.verify_cloud()
        if args.verify_recovery:self.phase='recovery';self.verify_recovery()
        if args.verify_product_tls:self.phase='product-tls';execute_product_tls(self)
        if args.verify_response_hold:self.phase='response-hold';execute_response_hold(self)
        if args.verify_cancellation:self.phase='cancellation';execute_cancellation(self)
        if args.verify_management:self.phase='cloud-management';execute_management(self)
        self.environment.health('final');self.report['passed']=True
    def close(self):
        def remove(package,owned,field):
            if owned:
                self.device.call('shell','am','force-stop',package,check=False)
                if 'package:'+package in self.device.packages():
                    if 'Success' not in self.device.call('uninstall',package):raise RuntimeError('Owned package uninstall failed')
                self.report[field]=True
        def restore_ime():
            if self.ime is not None:self.ime.restore();self.report['imeRestored']=self.ime.report['restored']
        def restore_credential():
            lease=getattr(self,'credential',None)
            if lease is not None:
                lease.restore();self.report.update(testPinRemoved=lease.removed,lockScreenControlsRestored=lease.controls_restored)
                if not lease.removed or not lease.controls_restored:raise RuntimeError('Owned credential cleanup incomplete')
        def trace():
            if self.fixture is not None and self.fixture.front is not None:self.report['safeHttpTrace']=self.fixture.front.counts()
        def restore_fixture_certificate():
            if self.oracles and self.fixture is not None and self.fixture.front is not None and self.fixture.front.certificate_mode!='valid':
                self.fixture.front.set_certificate('valid')
        def fixture_close():
            if self.fixture is not None:
                self.fixture.close();self.report['productionStopped']=self.fixture.process is None or self.fixture.process.poll() is not None
                self.report['runtimeSecretRemoved']=not self.fixture.secret.exists()
                self.report['runtimeLeafKeysRemoved']=all(not p.exists() for p in (self.fixture.certificates.valid_key,self.fixture.certificates.wrong_san_key,self.fixture.certificates.untrusted_key))
        def adb_close():
            if self.server is not None:self.server.close();self.report['adbServerStopped']=self.server.process is None or self.server.process.poll() is not None
        guest=[]
        if self.environment is not None and self.environment.tree is not None:
            guest=[('unroot',self.environment.unroot),('health',lambda:self.environment.health('after-ui')),
                   ('product',lambda:remove(PRODUCT,self.product_owned,'productRemoved')),('credential',restore_credential),('ime',restore_ime),
                   ('driver',lambda:remove(DRIVER,self.driver_owned,'driverRemoved')),('mapping',self.device.remove_reverse)]
        self.report['cleanupErrors']=cleanup_steps(guest+[
            ('fixtureValidCertificate',restore_fixture_certificate),
            *[('oracle'+str(i),oracle.close) for i,oracle in enumerate(self.oracles)],
            ('environment',lambda:self.environment.close() if self.environment is not None else None),
            ('adb',adb_close),('httpMetadata',trace),('productionFixture',fixture_close)])
        if self.environment is not None:self.report['environment']=self.environment.report
        if self.report.get('passed'):
            required=('productRemoved','driverRemoved','imeRestored','adbServerStopped','productionStopped','runtimeSecretRemoved','runtimeLeafKeysRemoved')
            if not all(self.report.get(k) is True for k in required):self.report['cleanupErrors'].append('incomplete:required-cleanup')

def parser():
    p=argparse.ArgumentParser(description=__doc__)
    for name in ('app-apk','driver-apk','server-distribution'):
        p.add_argument('--'+name,type=Path,required=True)
        p.add_argument('--'+name+'-sha256',required=True)
    p.add_argument('--sdk',type=Path,default=os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT'))
    default_java=Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java') if 'JAVA_HOME' in os.environ else None
    p.add_argument('--java',type=Path,default=default_java)
    p.add_argument('--avd',required=True)
    p.add_argument('--output',type=Path,required=True)
    p.add_argument('--verify-cloud',action='store_true',help='Independently decrypt actual UI upload and verify existing/fresh sessions across real production JVM restart')
    p.add_argument('--verify-recovery',action='store_true',help='Requires --verify-cloud; reinstall owned product and test password/email-password/email-recovery with cold OTP and negative controls')
    p.add_argument('--verify-product-tls',action='store_true',help='Requires --verify-cloud; actual product certificate failures and same-install fresh-process valid retries')
    p.add_argument('--verify-response-hold',action='store_true',help='Requires --verify-cloud; hold/release a real production reply and verify exact received bytes plus independent decryption; host-only control')
    p.add_argument('--verify-cancellation',action='store_true',help='Requires --verify-cloud; actual held replies across Back, identity switch, offline logout and protected Home')
    p.add_argument('--verify-management',action='store_true',help='Requires --verify-cloud; separate baseline run for group/cloud edit/delete/clear and stale-family controls')
    p.add_argument('--cancellation-mode',choices=('all','back','switch','logout-off','home-locked'),default='all',help='Explicit diagnostic selection; default all four cancellation cases')
    p.add_argument('--allow-system-ca-bootstrap',action='store_true',required=True)
    p.add_argument('--reset-test-data',action='store_true',required=True,help='Dedicated AVD only; refuse existing product/driver; uninstall only packages installed by this run')
    return p

def main(argv=None):
    p=parser();args=p.parse_args(argv)
    if args.verify_recovery and not args.verify_cloud:p.error('--verify-recovery requires --verify-cloud')
    if args.verify_product_tls and not args.verify_cloud:p.error('--verify-product-tls requires --verify-cloud')
    if args.verify_response_hold and not args.verify_cloud:p.error('--verify-response-hold requires --verify-cloud')
    if args.verify_cancellation and not args.verify_cloud:p.error('--verify-cancellation requires --verify-cloud')
    if args.verify_management and (not args.verify_cloud or args.verify_recovery or args.verify_product_tls or args.verify_cancellation):p.error('--verify-management requires --verify-cloud and a separate baseline without recovery/product-tls/cancellation resets')
    if args.sdk is None or args.java is None:p.error('Provide SDK and JDK through --sdk/--java or environment')
    args.sdk=args.sdk.resolve();args.java=args.java.resolve()
    if not args.java.is_file():p.error('JDK java executable missing')
    # No overwrite or recursive removal of previous evidence/data.
    output=args.output.resolve()
    if output.is_relative_to((ROOT/'runtime').resolve()):p.error('Evidence must be outside private runtime')
    output.mkdir(parents=True,exist_ok=False)
    runtime=ROOT/'runtime'/('release-account-'+uuid.uuid4().hex);runtime.mkdir(parents=True,mode=0o700,exist_ok=False)
    if runtime.is_relative_to(output) or output.is_relative_to(runtime):raise ValueError('Evidence must be separate from private runtime')
    run=AccountRun(args,output,runtime)
    try:run.execute()
    except BaseException as error:run.report.update(passed=False,failureType=type(error).__name__,failurePhase=run.phase)
    finally:run.close()
    code=finish_report(run.report,output)
    summary=dict(passed=run.report['passed'],report=str(output/'report.json'),wholeGoalComplete=False,
                 failurePhase=run.report.get('failurePhase'),failureType=run.report.get('failureType'))
    # Surface a short, non-secret failure hint in the step log without dumping credentials.
    for key in ('hostStepFailureType','hostStepFailureStage','cleanupErrors'):
        if run.report.get(key) not in (None,[],''): summary[key]=run.report.get(key)
    print(json.dumps(summary))
    return code
