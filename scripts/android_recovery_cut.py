"""Strict metadata witnesses for real Android recovery-selector interruption."""
import re
import uuid
import base64
import hashlib

PACKAGE='com.xallor.app.debug'
HEADER='XALLOR-VAULT-ROOT-1\n'
DAMAGED_SELECTOR=b'corrupt-selector/../../outside\xff'


def resolve_apk_classpath(run,save):
    """Resolve installed code before starting UI/barrier timers; never retry errors."""
    paths=[]
    for suffix,pkg in [('app',PACKAGE),('test',PACKAGE+'.test')]:
        result=run('shell','pm','path',pkg,check=False)
        save('apk-path-'+suffix,dict(package=pkg,exitCode=result.returncode,
            stdout=result.stdout[:4096].decode('utf-8',errors='replace'),stderr=result.stderr[:4096].decode('utf-8',errors='replace'),
            stdoutBytes=len(result.stdout),stderrBytes=len(result.stderr),
            stdoutSha256=hashlib.sha256(result.stdout).hexdigest(),stderrSha256=hashlib.sha256(result.stderr).hexdigest()))
        assert result.returncode==0,'Installed APK path query failed; see apk-path-'+suffix+'.json'
        assert len(result.stdout)<=4096 and len(result.stderr)<=4096,'Unexpected oversized APK path query'
        paths.append(apk_path(result.stdout.decode('utf-8',errors='strict')))
    return ':'.join(paths)


def selector_bytes(record,key='selector'):
    value=record[key+'Base64']
    assert isinstance(value,str) and len(value)<=512
    data=base64.b64decode(value,validate=True)
    assert base64.b64encode(data).decode('ascii')==value
    exists=record[key+'Exists'];assert isinstance(exists,bool)
    if not exists:assert not data
    return data if exists else None


def selector_id(text):
    assert text.startswith(HEADER) and text.endswith('\n') and len(text)<=80
    value=text[len(HEADER):-1]
    assert value=='legacy' or str(uuid.UUID(value))==value
    return value


def fingerprint_map(rows):
    assert rows and all(re.fullmatch(r'[a-zA-Z0-9_./-]+',name) and not name.startswith('/')
        and '..' not in name.split('/') and re.fullmatch('[a-f0-9]{64}',digest) for name,digest in rows.items())
    assert 'key-envelope.json' in rows and 'vault-state/state.bin' in rows


def validate_ready(ready,cut,state='legacy',source='backup'):
    assert cut in ('before','after') and ready['phase']=='recovery-'+cut and ready['stage']=='ready'
    assert ready['pid']>0 and ready['uid']>=10000
    assert ready['recoverySource']==source and source in ('backup','cloud')
    if source=='cloud':
        assert isinstance(ready['cloud']['syncEnabled'],bool)
        head=ready['cloud']['head'];assert head['enabled'] and not head.get('requiresConfirmation',False)
        assert head['version']['revision']>0 and head['version']['epoch']>0
        for value in [head['scope']['accountId'],head['scope']['vaultId'],head['version']['generation']]:assert str(uuid.UUID(value))==value
    assert ready['home']==f'/data/user/0/{PACKAGE}/no_backup'
    assert ready['evidence']==f'/data/user/0/{PACKAGE}/files/test-evidence'
    assert ready['selectorState']==state and state in ('legacy','damaged','missing')
    original=selector_bytes(ready,'selectorBefore')
    if state=='missing':
        assert original is None and not ready['oldWrapperRequiresAuthentication'] and ready['generationsEstablished']
        prior=ready['priorGeneration'];assert str(uuid.UUID(prior['directory']))==prior['directory'] and prior['directory']!=ready['candidateName']
        fingerprint_map(prior['files'])
    elif state=='damaged':assert original==DAMAGED_SELECTOR and not ready['oldWrapperRequiresAuthentication']
    else:assert original is not None and selector_id(original.decode('ascii'))=='legacy' and ready['oldWrapperRequiresAuthentication']
    assert str(uuid.UUID(ready['candidateName']))==ready['candidateName']
    assert str(uuid.UUID(ready['tokenId']))==ready['tokenId'] and str(uuid.UUID(ready['groupId']))==ready['groupId']
    fingerprint_map(ready['oldFiles'])


def validate_before(ready,held,before):
    assert held['phase']==ready['phase'] and held['stage']=='held'
    assert held['pid']>0 and held['pid']!=ready['pid'] and held['uid']==ready['uid']
    assert before['phase']==ready['phase'] and before['stage']=='before-activation'
    assert before['pid']==ready['pid'] and before['uid']==ready['uid']
    assert before['selectorState']==ready['selectorState']
    assert selector_bytes(before)==selector_bytes(ready,'selectorBefore') and before['commitBlockedOnActualFileLock']
    frames=before['stack']
    assert any(s.startswith('com.xallor.sync.VaultReplacement.commit') for s in frames)
    method='activateRepair' if ready['selectorState']!='legacy' else 'activate'
    assert any(frame in ('com.xallor.sync.VaultLocations.'+method,'com.xallor.sync.VaultLocations.'+method+'$sync') for frame in frames)
    assert any(s.endswith('FileChannelImpl.lock') for s in frames)
    assert before['systemPins']>=(2 if ready['selectorState']!='legacy' else 3)
    fingerprint_map(before['candidateFiles'])
    if ready['selectorState']!='legacy':assert 'retained-selection.bin' in before['candidateFiles']


def validate_after(ready,frozen,after):
    for marker,stage in [(frozen,'main-frozen'),(after,'after-activation')]:
        assert marker['phase']==ready['phase'] and marker['stage']==stage and marker['pid']==ready['pid'] and marker['uid']==ready['uid']
        assert marker['mainBlocked']
    assert frozen['maximumBlockMillis']==12000 and after['committed'] and after['recoveryStillBusy']
    assert frozen['mainBlockDeadlineMillis']-frozen['mainBlockStartedMillis']==12000
    assert frozen['mainBlockStartedMillis']<=frozen['atUptimeMillis']<after['atUptimeMillis']<frozen['mainBlockDeadlineMillis']
    assert after['selectorState']==ready['selectorState']
    activated=selector_bytes(after);assert activated is not None
    assert selector_id(activated.decode('ascii'))==ready['candidateName']
    assert 0<=after['atUptimeMillis']-frozen['atUptimeMillis']<10000


def validate_deadline(cut,before,frozen,after,uptime_millis):
    if cut=='before':assert 0<=uptime_millis-before['atUptimeMillis']<20000
    else:
        # Kernel /proc/uptime is printed in centiseconds. Keep a conservative
        # margin; never start the clock at a later test-thread marker write.
        assert frozen['mainBlockStartedMillis']<=uptime_millis<frozen['mainBlockDeadlineMillis']-250
        assert 0<=uptime_millis-after['atUptimeMillis']<8000


def apk_path(output):
    lines=output.strip().splitlines()
    assert len(lines)==1 and lines[0].startswith('package:/data/app/')
    path=lines[0].removeprefix('package:')
    assert re.fullmatch(r'/data/app/[A-Za-z0-9_/~+=.-]+\.apk',path)
    return path
