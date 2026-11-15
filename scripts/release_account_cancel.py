"""Real native actions before releasing actual account/cloud replies."""
import json,re,time
from android_account_device import PRODUCT
from android_credentials import UiCredentialLease
from release_account_enrollment import enroll_other_fixture
from release_cancel_bridge import CancelBridge,MODES

def validate_cancel_proof(proof,case,mode,text):
    if not isinstance(proof,dict) or proof.get('caseId')!=case or proof.get('mode')!=mode or mode not in MODES:raise ValueError('Cancellation proof identity mismatch')
    required=['passed','freshLocalTokensEmpty','heldUpstreamAcknowledged','actionCompletedBeforeRelease','releaseAcknowledged','coldStateVerified']
    required+=dict(back=['postReleaseStateStable','validRetryAndOtpVerified'],
        switch=['newIdentityCommittedBeforeRelease','newIdentityDataAndOtpBeforeRelease','postReleaseStateStable','newIdentityColdPersisted'],
        **{'logout-off':['syncOffAndLocalEditPrepared','postReleaseStateStable','logoutLocalEditAndSyncOffColdPersisted'],
           'home-locked':['pinCreatedThroughSettings','appLockEnabledThroughUi','homeLauncherVisibleBeforeRelease','wrongAndCancelledPinDenied','protectedReturnStayedSignedOut','coldBlockedBeforePin','validRetryAndOtpVerified']})[mode]
    if any(proof.get(k) is not True for k in required):raise ValueError('Incomplete native cancellation proof')
    if any(proof.get(k) is not False for k in ('appDebuggable','productPrivateFilesRead','productionDebugHooksUsed','credentialsRecorded')):raise ValueError('Invalid cancellation boundary')
    uids=[proof.get('driverUid'),proof.get('appUid')];pids=[proof.get('firstPid'),proof.get('secondPid')]
    if any(type(v) is not int or v<10000 for v in uids) or uids[0]==uids[1]:raise ValueError('Independent cancellation UID missing')
    if any(not isinstance(v,str) or not re.fullmatch('[1-9][0-9]*',v) for v in pids) or pids[0]==pids[1]:raise ValueError('Cancellation cold PID missing')
    if mode=='home-locked':
        if type(proof.get('correctPinInputs')) is not int or proof['correctPinInputs']<3 or proof.get('wrongPinInputs')!=1 or type(proof.get('wrongPinInputs')) is not int or proof.get('cancelledPinPrompts')!=1 or type(proof.get('cancelledPinPrompts')) is not int:raise ValueError('Real PIN negative/cold observations missing')
    if 'OK (1 test)' not in text or any(x in text for x in ('FAILURES','INSTRUMENTATION_FAILED','INSTRUMENTATION_ABORTED')):raise ValueError('Native cancellation test failed')

def execute_cancellation(run):
    if run.case_config is None or not run.oracles or run.fixture.front.certificate_mode!='valid':raise RuntimeError('Verified account prerequisite missing')
    a=run.oracles[-1];other_config,b=enroll_other_fixture(run)
    selection=MODES if run.args.cancellation_mode=='all' else (run.args.cancellation_mode,)
    run.report['cancellationCases']=[];run.report['cancellationSelection']=list(selection)
    for mode in selection:
        run.reinstall_product();device=run.device;front=run.fixture.front
        config=run.case_config|other_config|dict(cancelMode=mode)
        if mode=='home-locked':
            run.credential=UiCredentialLease(device.call,'123456');run.credential.prepare_ui()
        before_cloud=[a.read_snapshot(),b.read_snapshot()]
        device.write_driver('files/account-bridge/config.json',json.dumps(config).encode())
        bridge=CancelBridge(config['caseId'],mode);base='files/account-bridge/'+config['caseId']+'/cancel/'+mode
        gate=None;seen=None;mail_before=run.report['actualSmtpCodeDeliveries'];before_http=front.counts()
        def reply(name,payload):device.write_driver(base+'/'+name+'.json',json.dumps(payload).encode())
        def step():
            nonlocal gate,seen
            event=device.read_driver_json(base+'/event.json',limit=2048)
            if event is not None and event!=seen:
                bridge.accept(event);seen=event
                if bridge.sequence==1:
                    deadline=time.monotonic()+5
                    while front.counts()['activeRequests'] and time.monotonic()<deadline:time.sleep(.02)
                    if front.counts()['activeRequests']:raise RuntimeError('Previous requests prevent cancellation gate isolation')
                    gate=front.hold_next_response('GET',bridge.route)
                    reply('armed',bridge.armed())
                else:
                    if gate is None:raise ValueError('Missing actual cancellation gate')
                    gate.release();reply('released',bridge.released(gate.snapshot()))
            if gate is not None and gate.entered.is_set() and not bridge.is_held:reply('held',bridge.held(gate.snapshot()))
        logfile=run.output/('cancel-'+mode+'-instrumentation.log')
        try:result=run.instrument_with_mail('ReleaseAccountCancelTest',logfile,run.broker,config['caseId'],step=step)
        finally:
            snapshot=gate.snapshot() if gate is not None else None
            if gate is not None:gate.cancel()
            (run.output/('cancel-'+mode+'-host-order.json')).write_text(json.dumps(dict(caseId=config['caseId'],mode=mode,history=bridge.history,complete=bridge.complete,hold=snapshot),indent=2)+'\n',encoding='utf-8')
        proof=device.read_driver_json('files/test-evidence/release-account-cancel-'+mode+'.json')
        if proof is not None:(run.output/('release-account-cancel-'+mode+'.json')).write_text(json.dumps(proof,indent=2)+'\n',encoding='utf-8')
        validate_cancel_proof(proof,config['caseId'],mode,logfile.read_text(encoding='utf-8'))
        if result!=0 or not bridge.complete or run.report['actualSmtpCodeDeliveries']!=mail_before:raise ValueError('Cancellation instrumentation/order/mail mismatch')
        device.call('shell','am','force-stop',PRODUCT)
        deadline=time.monotonic()+5
        while front.counts()['activeRequests'] and time.monotonic()<deadline:time.sleep(.02)
        if front.counts()['activeRequests']:raise RuntimeError('Cancellation requests did not finish')
        after_http=front.counts();after_cloud=[a.read_snapshot(),b.read_snapshot()]
        if any(x['ciphertextSha256']!=y['ciphertextSha256'] or x['version']!=y['version'] for x,y in zip(before_cloud,after_cloud)):raise ValueError('Cancelled/foreign operation changed a cloud snapshot')
        uploads=after_http['routeRequests'].get('/v1/sync/snapshot',{}).get('PUT',0)-before_http['routeRequests'].get('/v1/sync/snapshot',{}).get('PUT',0)
        if uploads!=0:raise ValueError('Cancellation case unexpectedly uploaded cloud data')
        run.report['cancellationCases'].append(dict(mode=mode,passed=True,actualReplyReleasedAfterNativeAction=True,cloudCiphertextsAndVersionsUnchanged=True,cloudUploads=0,independentCloudReads=after_cloud))
    run.report['selectedCancellationCasesPassed']=True
    run.report['fullCancellationMatrixPassed']=list(selection)==list(MODES)
