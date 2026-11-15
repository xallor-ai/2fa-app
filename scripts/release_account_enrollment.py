"""Real host fixture enrollment through production SMTP/auth/sync, never a test API."""
from dataclasses import dataclass
import os,uuid,json,argparse,hashlib
from pathlib import Path
from types import SimpleNamespace
from release_account_oracle import AccountOracle,PasswordMaterial,HEADER,PROFILE,_b64,_wire,_expand,_context,_scope
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

@dataclass(repr=False)
class EnrollmentMaterial:
    bundle:dict
    authentication:bytes
    management:bytes

def seal_fixture_envelope(plain,key,context,nonce=None):
    if len(key)!=32 or len(plain)>2*1024*1024:raise ValueError('Invalid fixture envelope input')
    nonce=os.urandom(12) if nonce is None else nonce
    if len(nonce)!=12:raise ValueError('Invalid fixture nonce')
    header=HEADER.pack(b'XALE',1,0,0,bytes(16),nonce,len(plain)+16)
    return header+AESGCM(key).encrypt(nonce,plain,header+context.encode('utf-8'))

def build_enrollment(scope,password,root,recovery,salt):
    scope=_scope(scope)
    if any(len(value)!=32 for value in (root,recovery,salt)):raise ValueError('Invalid fixture enrollment material')
    parameters=dict(salt=_b64(salt),profile=PROFILE);material=PasswordMaterial(scope,parameters,password)
    recovery_id=str(uuid.uuid4());recovery_context=_context(scope,'recovery-wrap')+':'+recovery_id
    bundle=dict(scope=scope,password=parameters,recoveryId=recovery_id,version=1,
        passwordWrap=_b64(seal_fixture_envelope(root,material.wrapping,_context(scope,'password-wrap')+':'+PROFILE+':'+parameters['salt'])),
        recoveryWrap=_b64(seal_fixture_envelope(root,_expand(recovery,recovery_context),recovery_context)))
    return EnrollmentMaterial(bundle,material.authentication,_expand(root,_context(scope,'key-management')))

def enroll_public_fixture(run,fixture_kind='other'):
    identities={'network':('Release account','Release Network','release-network-user','public-release-network-password-123'),
                'other':('Release other','Release Other','release-other-user','public-release-other-password-123')}
    if fixture_kind not in identities:raise ValueError('Invalid enrollment fixture kind')
    nickname,issuer,account,password=identities[fixture_kind]
    prior_scopes=[x.scope for x in run.oracles if x.scope is not None]
    fixture=run.fixture;case=uuid.uuid4().hex;email=case+'@xallor.test'
    builder=AccountOracle(fixture.front.port,fixture.certificates.root_cert,email,password,fixture_kind=fixture_kind)
    run.oracles.append(builder);after=fixture.inbox.sequence
    sent=builder.request('POST','/v1/auth/email/start',dict(email=email,purpose='REGISTER'))
    mail=fixture.inbox.receive(email,'REGISTER',after_sequence=after,timeout=10)
    run.report['actualHostEnrollmentSmtpDeliveries']=run.report.get('actualHostEnrollmentSmtpDeliveries',0)+1
    access=builder.request('POST','/v1/auth/email/verify',dict(challengeId=sent['challengeId'],code=mail.code))['registration']
    scope=_scope(access['scope']);root=os.urandom(32)
    material=build_enrollment(scope,password,root,os.urandom(32),os.urandom(32))
    session=builder.request('POST','/v1/auth/register',dict(grant=access['grant'],nickname=nickname,bundle=material.bundle,
        authentication=_b64(material.authentication),managementProof=_b64(material.management)))
    if session['account']['scope']!=scope or session['account']['email']!=email or session['account']['nickname']!=nickname:raise ValueError('Host fixture enrollment identity mismatch')
    _wire(session['accessToken'],32);builder._token=session['accessToken'];builder.scope=scope;builder._root=root
    head=builder.request('GET','/v1/sync/head',authenticated=True)
    if head['scope']!=scope or head['version']['revision']!=0:raise ValueError('Host fixture initial sync state mismatch')
    version=head['version']
    builder.request('POST','/v1/sync/authorize',dict(generation=version['generation'],epoch=version['epoch'],managementProof=_b64(material.management)),authenticated=True)
    secret='GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ' if fixture_kind=='network' else 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZA'
    token=dict(id=str(uuid.uuid4()),issuer=issuer,account=account,secret=secret,algorithm='SHA1',digits=6,period=30)
    plain=json.dumps(dict(version=1,vault=dict(version=1,entries=[token],groups=[]),deletedGroups=[]),separators=(',',':')).encode('utf-8')
    key=_expand(root,_context(scope,'snapshot-key')+':'+str(version['epoch']))
    data=seal_fixture_envelope(plain,key,_context(scope,'snapshot')+':'+str(version['epoch'])+':1')
    receipt=builder.request('PUT','/v1/sync/snapshot',dict(expected=version,operationId=str(uuid.uuid4()),ciphertext=_b64(data)),authenticated=True)
    if receipt['head']['version']['revision']!=1:raise ValueError('Host fixture upload did not commit')
    builder.close()
    oracle=AccountOracle(fixture.front.port,fixture.certificates.root_cert,email,password,fixture_kind=fixture_kind)
    run.oracles.append(oracle);oracle.login();proof=oracle.read_snapshot()
    if oracle.scope in prior_scopes:raise ValueError('Fixture scopes must differ')
    enrollment_proof=dict(passed=True,fixtureKind=fixture_kind,realSmtp=True,productionRegistration=True,encryptedSnapshotCommitted=True,
        distinctAccountScope=True,independentPasswordRead=proof,credentialsOrPlaintextRecorded=False)
    run.report.setdefault('hostEnrollments',[]).append(enrollment_proof)
    return dict(email=email,password=password),oracle

def enroll_other_fixture(run):
    config,oracle=enroll_public_fixture(run,'other')
    return dict(otherEmail=config['email'],otherPassword=config['password']),oracle

def main(argv=None):
    from release_account_fixture import AccountFixture,cleanup_steps
    parser=argparse.ArgumentParser(description='Real standalone production enrollment, SMTP, encrypted sync and persisted sessions; no Android claim')
    parser.add_argument('--server-distribution',type=Path,required=True);parser.add_argument('--sha256',required=True)
    parser.add_argument('--java',type=Path,required=True);parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args(argv);output=args.output.resolve();root=Path(__file__).resolve().parents[1]
    if output.is_relative_to((root/'runtime').resolve()):parser.error('Evidence must be outside private runtime')
    output.mkdir(parents=True,exist_ok=False);fixture=None
    inputs=[dict(path=str(args.server_distribution.resolve()),sha256=args.sha256,role='verified production distribution')]
    for source in sorted((root/'scripts').glob('*.py')):
        inputs.append(dict(path='scripts/'+source.name,sha256=hashlib.sha256(source.read_bytes()).hexdigest(),role='host source'))
    (output/'inputs.json').write_text(json.dumps(inputs,indent=2)+'\n',encoding='utf-8')
    run=SimpleNamespace(oracles=[],report={'passed':False,'scope':'Standalone production SMTP/enrollment/encrypted snapshots/session restart; host only','credentialsOrPlaintextRecorded':False})
    try:
        fixture=AccountFixture(args.server_distribution,args.sha256,root/'runtime'/('host-enrollment-'+uuid.uuid4().hex),output/'service',args.java)
        run.fixture=fixture;fixture.start()
        _,a=enroll_public_fixture(run,'network');_,b=enroll_public_fixture(run,'other')
        if a.scope==b.scope:raise ValueError('Two real fixture scopes must differ')
        before=[a.read_snapshot(),b.read_snapshot()];old=fixture.process;old_pid=old.pid
        fixture.restart_backend()
        if old.poll() is None or fixture.process.pid==old_pid:raise RuntimeError('Actual production JVM replacement required')
        after=[a.read_snapshot(),b.read_snapshot()]
        if any(x['ciphertextSha256']!=y['ciphertextSha256'] or x['version']!=y['version'] for x,y in zip(before,after)):raise ValueError('Host enrolled cloud data changed across backend restart')
        run.report.update(passed=True,twoAccountsAndCloudsIsolated=True,existingSessionsPersisted=True,oldBackendPid=old_pid,newBackendPid=fixture.process.pid,before=before,after=after)
    except BaseException as error:run.report.update(passed=False,failureType=type(error).__name__)
    finally:
        errors=cleanup_steps([(str(i),oracle.close) for i,oracle in enumerate(run.oracles)]+[('fixture',lambda:fixture.close() if fixture is not None else None)])
        run.report['cleanupErrors']=errors
        if errors:run.report['passed']=False
        if fixture is not None:
            run.report['productionStopped']=fixture.process is None or fixture.process.poll() is not None
            run.report['runtimeSecretRemoved']=not fixture.secret.exists()
            if run.report.get('passed') and not all(run.report.get(k) for k in ('productionStopped','runtimeSecretRemoved')):run.report['passed']=False
        (output/'report.json').write_text(json.dumps(run.report,indent=2)+'\n',encoding='utf-8')
    print(json.dumps(dict(passed=run.report['passed'],scope='host-only',report=str(output/'report.json'))))
    return 0 if run.report['passed'] else 1

if __name__=='__main__':raise SystemExit(main())
