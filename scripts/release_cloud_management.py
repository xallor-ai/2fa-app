"""Fixed public-fixture group/cloud assertions. No decrypted payload is exported."""
import json,uuid,hashlib,re
from release_account_oracle import _scope,_expand,_context,_b64,_wire,open_snapshot
from release_account_enrollment import seal_fixture_envelope

STAGES=('grouped','paused','offline','edited','deleted','pre-clear','cleared','reset-login','local-cold')

def canonical(value):
    if not isinstance(value,str) or str(uuid.UUID(value))!=value:raise ValueError('Invalid fixture identity')
    return value

def verify_management_document(raw,stage,reference=None):
    try:
        if stage not in ('grouped','offline','edited','deleted','pre-clear'):raise ValueError()
        value=json.loads(raw)
        if set(value)!=set(('version','vault','deletedGroups')) or type(value['version']) is not int or value['version']!=1 or value['deletedGroups']!=[]:raise ValueError()
        vault=value['vault']
        if set(vault)-set(('version','entries','groups','extensions','deletions','pendingUndo')) or vault.get('pendingUndo') is not None or not isinstance(vault.get('extensions',{}),dict):raise ValueError()
        removed=stage in ('deleted','pre-clear')
        if type(vault.get('version')) is not int or vault['version']!=(2 if removed else 1):raise ValueError()
        groups=vault['groups'];entries=vault['entries']
        if len(groups)!=1 or groups[0].get('name')!='Release' or groups[0].get('order') not in (None,0):raise ValueError()
        group=canonical(groups[0]['id'])
        expected_accounts={'release-extra-user'} if removed else {'release-network-user','release-extra-user'}
        if len(entries)!=len(expected_accounts) or {t.get('account') for t in entries}!=expected_accounts:raise ValueError()
        ids={}
        for token in entries:
            account=token['account'];identifier=canonical(token['id']);ids[account]=identifier
            if token.get('groupId')!=group or (token.get('iconId') is not None and (not isinstance(token.get('iconId'),str) or not token.get('iconId')) ) or type(token.get('digits')) is not int or type(token.get('period')) is not int or (token.get('algorithm'),token.get('digits'),token.get('period'))!=('SHA1',6,30):raise ValueError()
            is_network=account=='release-network-user'
            expected_secret='GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ' if is_network else 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZA'
            issuer='Release Cloud' if is_network and stage=='edited' else ('Release Network' if is_network else 'Release Extra')
            alias='cloud-only-alias' if is_network and stage=='edited' else None
            actual_alias=token.get('alias')
            if actual_alias is not None and not isinstance(actual_alias,str):raise ValueError()
            if token.get('secret')!=expected_secret or token.get('issuer')!=issuer or (stage=='edited' and is_network and actual_alias!=alias):raise ValueError()
        if len(set(ids.values()))!=len(ids):raise ValueError()
        if reference is not None:
            if group!=reference['groupId'] or any(reference['tokenIds'].get(account)!=identifier for account,identifier in ids.items()):raise ValueError()
        deleted=vault.get('deletions',[])
        if removed:
            if reference is None or len(deleted)!=1 or deleted[0]['tokenId']!=reference['tokenIds']['release-network-user'] or type(deleted[0]['deletedAtMillis']) is not int or deleted[0]['deletedAtMillis']<=0:raise ValueError()
            canonical(deleted[0]['operationId'])
        elif deleted:raise ValueError()
    except Exception:raise ValueError('Fixed cloud management document rejected') from None
    return dict(groupId=group,tokenIds=ids,groupAndIdentityPreserved=True,publicCredentialAndParametersVerified=True,
                tokenCount=len(entries),deletionTombstoneVerified=removed,plaintextRecorded=False)

def verify_clear_head(before,after,ciphertext):
    try:
        if _scope(before['scope'])!=_scope(after['scope']) or after.get('enabled') is not False or after.get('requiresConfirmation') is not True or ciphertext is not None:raise ValueError()
        old,new=before['version'],after['version']
        canonical(old['generation']);canonical(new['generation'])
        if old['generation']==new['generation'] or any(type(v) is not int for v in (old['epoch'],old['revision'],new['epoch'],new['revision'])) or old['epoch']<=0 or old['revision']<=0 or new['epoch']!=old['epoch']+1 or new['revision']!=0:raise ValueError()
    except Exception:raise ValueError('Actual cloud clear transition rejected') from None
    return dict(generationChanged=True,epochAdvanced=True,revisionZero=True,nullCiphertext=True,disabledAndConfirmationRequired=True)

def validate_management_proof(proof,case,text,result,sequence):
    required=('passed','groupAndTwoCredentialsUploaded','syncOffLocalEditVerified','cloudOnlyEditVerified','cloudOnlyDeleteVerified','realPasswordReauthenticationVerified','cloudClearWithLocalPreservation','reloginDidNotRecreateCloud','coldLocalGroupAndOtpPreserved','coldBothGroupsChecked')
    if not isinstance(proof,dict) or proof.get('caseId')!=case or any(proof.get(k) is not True for k in required) or any(proof.get(k) is not False for k in ('appDebuggable','productPrivateFilesRead','productionDebugHooksUsed','credentialsRecorded','appLock')):raise ValueError('Native cloud management proof rejected')
    if result!=0 or sequence!=len(STAGES) or proof.get('checkedStages')!=list(STAGES) or 'OK (1 test)' not in text or any(x in text for x in ('FAILURES','INSTRUMENTATION_FAILED','INSTRUMENTATION_ABORTED')):raise ValueError('Management native/stage checks incomplete')
    pids=[proof.get('firstPid'),proof.get('secondPid')];uids=[proof.get('driverUid'),proof.get('appUid')]
    if any(not isinstance(x,str) or not x.isascii() or not x.isdigit() or int(x)<=0 for x in pids) or pids[0]==pids[1] or any(type(x) is not int or x<10000 for x in uids) or uids[0]==uids[1]:raise ValueError('Management independent/cold proof missing')

def verify_offline_cloud(before,after,start,end):
    if before.get('passed') is not True or after.get('passed') is not True or not isinstance(before.get('ciphertextSha256'),str) or not re.fullmatch('[0-9a-f]{64}',before['ciphertextSha256']) or before['ciphertextSha256']!=after.get('ciphertextSha256') or before.get('version')!=after.get('version'):raise ValueError('SyncOFF cloud contents changed')
    if type(start) is not int or type(end) is not int or start<0 or end!=start:raise ValueError('SyncOFF emitted a snapshot upload attempt')

class ManagementBridge:
    def __init__(self,case):
        if not isinstance(case,str) or len(case)!=32 or any(c not in '0123456789abcdef' for c in case):raise ValueError('Invalid management case')
        self.case=case;self.sequence=0
    def accept(self,event):
        if not isinstance(event,dict) or set(event)!=set(('version','caseId','sequence','stage')):raise ValueError('Invalid management event')
        if type(event['version']) is not int or event['version']!=1 or event['caseId']!=self.case or type(event['sequence']) is not int or event['sequence']!=self.sequence+1 or self.sequence>=len(STAGES) or event['stage']!=STAGES[self.sequence]:raise ValueError('Management stage identity/order mismatch')
        self.sequence+=1
        return dict(version=1,caseId=self.case,sequence=self.sequence,stage=event['stage'],event='checked')

def read_fixed_snapshot(oracle,stage,reference=None,debug_path=None):
    response=oracle.request('GET','/v1/sync/snapshot',authenticated=True)
    head=response['head'];version=head['version']
    if debug_path is not None:
        debug_path.write_text(json.dumps(dict(stage=stage,head=dict(scope=head.get('scope'),enabled=head.get('enabled'),requiresConfirmation=head.get('requiresConfirmation',False),
            generationPresent=isinstance(version.get('generation'),str),epoch=version.get('epoch'),revision=version.get('revision')),plaintextRecorded=False),indent=2)+'\n',encoding='utf-8')
    if head['scope']!=oracle.scope or head.get('enabled') is not True or head.get('requiresConfirmation',False) is not False:raise ValueError('Management snapshot identity/state mismatch')
    canonical(version['generation'])
    raw=open_snapshot(oracle._root,oracle.scope,version['epoch'],version['revision'],response['ciphertext'])
    shape={}
    try:
        parsed=json.loads(raw);vault=parsed.get('vault',{})
        shape=dict(documentVersion=parsed.get('version'),vaultVersion=vault.get('version'),
            entryCount=len(vault.get('entries',[])) if isinstance(vault.get('entries'),list) else None,
            groupCount=len(vault.get('groups',[])) if isinstance(vault.get('groups'),list) else None,
            deletionCount=len(vault.get('deletions',[])) if isinstance(vault.get('deletions'),list) else None,
            pendingUndoPresent=vault.get('pendingUndo') is not None,
            deletedGroupCount=len(parsed.get('deletedGroups',[])) if isinstance(parsed.get('deletedGroups'),list) else None,
            groups=[dict(id=g.get('id'),name=g.get('name'),order=g.get('order')) for g in vault.get('groups',[]) if isinstance(g,dict)],
            entries=[dict(id=e.get('id'),issuer=e.get('issuer'),account=e.get('account'),groupId=e.get('groupId'),alias=e.get('alias') if isinstance(e.get('alias'),str) else None,aliasPresent=e.get('alias') is not None,iconId=e.get('iconId') if isinstance(e.get('iconId'),str) else None,algorithm=e.get('algorithm'),digits=e.get('digits'),period=e.get('period'),secretLength=len(e.get('secret','')) if isinstance(e.get('secret'),str) else None) for e in vault.get('entries',[]) if isinstance(e,dict)])
    except Exception:shape=dict(parseFailed=True)
    if debug_path is not None:
        debug_path.write_text(json.dumps(dict(stage=stage,version=dict(version),shape=shape,plaintextRecorded=False),indent=2)+'\n',encoding='utf-8')
    verified=verify_management_document(raw,stage,reference)
    return dict(head=head,ciphertext=response['ciphertext'],verified=verified,
        proof=dict(passed=True,stage=stage,ciphertextSha256=hashlib.sha256(_wire(response['ciphertext'])).hexdigest(),version=dict(version),
            tokenCount=verified['tokenCount'],shape=shape,groupAndIdentityPreserved=True,publicCredentialAndParametersVerified=True,
            deletionTombstoneVerified=verified['deletionTombstoneVerified'],plaintextRecorded=False))

def execute_management(run):
    from release_account_oracle import AccountOracle
    if run.case_config is None or not run.oracles:raise RuntimeError('Verified initial cloud prerequisite missing')
    if run.args.verify_recovery or run.args.verify_product_tls or run.args.verify_cancellation:raise ValueError('Management requires its own baseline run; no previous optional product reset')
    oracle=run.oracles[-1];device=run.device;front=run.fixture.front;config=run.case_config
    base='files/account-bridge/'+config['caseId']+'/management';bridge=ManagementBridge(config['caseId'])
    device.write_driver('files/account-bridge/config.json',json.dumps(config).encode())
    reference=None;grouped=None;last=None;stale=None;preclear=None;clear_state=None;reset_oracle=None;stage_proofs=[];paused_uploads=None
    def step():
        nonlocal reference,grouped,last,stale,preclear,clear_state,reset_oracle,paused_uploads
        event=device.read_driver_json(base+'/event.json',limit=2048)
        if event is None or event==last:return
        reply=bridge.accept(event);last=event;stage=event['stage']
        step.stage=stage
        (run.output/'cloud-management-progress.json').write_text(json.dumps(dict(stage=stage,sequence=bridge.sequence,status='checking',plaintextRecorded=False),indent=2)+'\n',encoding='utf-8')
        if stage in ('grouped','paused','offline','edited','deleted','pre-clear'):
            current=read_fixed_snapshot(oracle,'offline' if stage=='paused' else stage,reference,run.output/('cloud-management-shape-'+stage+'.json'))
            current['proof']['stage']=stage
            if stage=='grouped':reference=current['verified'];grouped=current['proof']
            elif stage in ('paused','offline'):
                count=front.counts()['routeRequests'].get('/v1/sync/snapshot',{}).get('PUT',0)
                if stage=='paused':paused_uploads=count
                verify_offline_cloud(grouped,current['proof'],paused_uploads,count)
                if stage=='offline':current['proof']['snapshotUploadAttempts']=0
            if stage=='pre-clear':
                preclear=current
                # Reuse the independently authenticated pre-existing family.
                # Do not spend extra password guesses merely to prepare this grant.
                session=oracle
                # Authorize a real family and prepare valid next-revision ciphertext
                # before the App's clear, without dispatching this write yet.
                head=session.request('GET','/v1/sync/head',authenticated=True)
                management=_b64(_expand(session._root,_context(session.scope,'key-management')))
                session.request('POST','/v1/sync/authorize',dict(generation=head['version']['generation'],epoch=head['version']['epoch'],managementProof=management),authenticated=True)
                plain=open_snapshot(session._root,session.scope,head['version']['epoch'],head['version']['revision'],current['ciphertext'])
                key=_expand(session._root,_context(session.scope,'snapshot-key')+':'+str(head['version']['epoch']))
                cipher=_b64(seal_fixture_envelope(plain,key,_context(session.scope,'snapshot')+':'+str(head['version']['epoch'])+':'+str(head['version']['revision']+1)))
                stale=dict(session=session,write=dict(expected=head['version'],operationId=str(uuid.uuid4()),ciphertext=cipher),management=management)
            stage_proofs.append(current['proof'])
        elif stage=='cleared':
            head=oracle.request('GET','/v1/sync/head',authenticated=True)
            # The old family's snapshot read is forbidden after the new generation.
            denied=stale['session'].request('GET','/v1/sync/snapshot',authenticated=True,expected=403)
            if denied.get('error')!='sync_reauthentication_required':raise ValueError('Old family read not rejected for generation')
            for request,expected in ((stale['write'],409),):
                result=stale['session'].request('PUT','/v1/sync/snapshot',request,authenticated=True,expected=expected)
                if result.get('error')!='sync_epoch_conflict':raise ValueError('Prepared stale write was not rejected by epoch')
            rewritten=stale['write']|dict(expected=head['version'],operationId=str(uuid.uuid4()))
            result=stale['session'].request('PUT','/v1/sync/snapshot',rewritten,authenticated=True,expected=403)
            if result.get('error')!='sync_reauthentication_required':raise ValueError('Old family wrote using the new CAS version')
            old=preclear['head']['version'];session=stale['session']
            for generation,epoch,expected in ((old['generation'],old['epoch'],409),(head['version']['generation'],head['version']['epoch'],403)):
                result=session.request('POST','/v1/sync/authorize',dict(generation=generation,epoch=epoch,managementProof=stale['management']),authenticated=True,expected=expected)
                if result.get('error') not in ('sync_epoch_conflict','sync_reauthentication_required'):raise ValueError('Old family grant was not rejected')
            reset_oracle=AccountOracle(front.port,run.fixture.certificates.root_cert,config['email'],config['password']);run.oracles.append(reset_oracle);reset_oracle.login()
            reset=reset_oracle.request('GET','/v1/sync/snapshot',authenticated=True)
            verified=verify_clear_head(preclear['head'],reset['head'],reset.get('ciphertext'));clear_state=reset['head']
            result=reset_oracle.request('POST','/v1/sync/authorize',dict(generation=clear_state['version']['generation'],epoch=clear_state['version']['epoch'],managementProof=stale['management']),authenticated=True,expected=409)
            if result.get('error')!='sync_confirmation_required':raise ValueError('Fresh login implicitly recreated cleared cloud')
            root=reset_oracle._root;version=clear_state['version']
            original=open_snapshot(root,reset_oracle.scope,preclear['head']['version']['epoch'],preclear['head']['version']['revision'],preclear['ciphertext'])
            new_key=_expand(root,_context(reset_oracle.scope,'snapshot-key')+':'+str(version['epoch']))
            new_cipher=_b64(seal_fixture_envelope(original,new_key,_context(reset_oracle.scope,'snapshot')+':'+str(version['epoch'])+':1'))
            result=reset_oracle.request('PUT','/v1/sync/snapshot',dict(expected=version,operationId=str(uuid.uuid4()),ciphertext=new_cipher),authenticated=True,expected=403)
            if result.get('error')!='sync_not_authorized':raise ValueError('Fresh family wrote without explicit recreate')
            stage_proofs.append(dict(stage=stage,passed=True,oldFamilyReadRejected=True,preparedWriteRejected=True,newCasOldFamilyWriteRejected=True,oldAuthorizationRejected=True,implicitRecreateRejected=True,unauthorizedFreshWriteRejected=True,**verified))
        else:
            current=reset_oracle.request('GET','/v1/sync/snapshot',authenticated=True)
            if current['head']!=clear_state or current.get('ciphertext') is not None:raise ValueError('Cleared cloud reappeared after App login/cold process')
            stage_proofs.append(dict(stage=stage,passed=True,cloudStillNullAndDisabled=True))
        (run.output/'cloud-management-stages.json').write_text(json.dumps(stage_proofs,indent=2)+'\n',encoding='utf-8')
        device.write_driver(base+'/checked-'+str(bridge.sequence)+'.json',json.dumps(reply).encode())
    logfile=run.output/'cloud-management-instrumentation.log'
    result=run.instrument_with_mail('ReleaseCloudManagementTest',logfile,run.broker,config['caseId'],step=step)
    proof=device.read_driver_json('files/test-evidence/release-cloud-management.json')
    if proof is not None:(run.output/'release-cloud-management.json').write_text(json.dumps(proof,indent=2)+'\n',encoding='utf-8')
    actions=device.read_driver('files/test-evidence/account-button-targets.json')
    if actions is not None:(run.output/'management-button-targets.json').write_bytes(actions)
    validate_management_proof(proof,config['caseId'],logfile.read_text(encoding='utf-8'),result,bridge.sequence)
    run.report['groupAndCloudManagementPassed']=True
