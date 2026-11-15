"""Host integration control on a real production cloud reply, not App cancellation proof."""
import json,threading,time,uuid
from android_account_device import PRODUCT

def execute_response_hold(run):
    if not run.oracles or run.fixture.front.certificate_mode!='valid':raise RuntimeError('Verified production cloud prerequisite missing')
    device=run.device;front=run.fixture.front;oracle=run.oracles[-1]
    device.call('shell','am','force-stop',PRODUCT)
    if device.call('shell','pidof',PRODUCT,check=False).strip():raise RuntimeError('Host hold requires product quiescence')
    deadline=time.monotonic()+5
    while front.counts()['activeRequests'] and time.monotonic()<deadline:time.sleep(.02)
    if front.counts()['activeRequests']:raise RuntimeError('Previous requests still active')
    marker=uuid.uuid4().hex
    hold=front.hold_next_response('GET','/v1/sync/snapshot',request_marker=marker);result={};before=front.counts();event_count=len(oracle.events)
    def read():
        try:result['proof']=oracle.read_snapshot(fixture_marker=marker)
        except Exception as error:result['failureType']=type(error).__name__
    worker=threading.Thread(target=read,daemon=True);worker.start()
    try:
        if not hold.entered.wait(5):raise TimeoutError('Actual upstream reply was not received')
        paused=hold.snapshot();counts=front.counts()
        if not paused['requestMarkerBound'] or paused['upstream']['status']!=200 or paused['upstream']['bodyBytes']<=0 or not worker.is_alive() or result or paused['released'] or paused['proxyWriteCompleted']:raise ValueError('Real response was not paused before client delivery')
        if counts['forwarded']-before['forwarded']!=1 or counts['responsesCompleted']-before['responsesCompleted']!=1:raise ValueError('Actual production response receipt missing')
        hold.release();worker.join(timeout=5)
        if worker.is_alive() or 'failureType' in result or result.get('proof',{}).get('passed') is not True:raise ValueError('Released actual cloud response was not independently decrypted')
        deadline=time.monotonic()+1
        while not hold.snapshot()['proxyWriteCompleted'] and time.monotonic()<deadline:time.sleep(.01)
        final=hold.snapshot()
        if not final['proxyWriteCompleted'] or final['cancelled'] or final['timedOut'] or final['proxyWriteFailed']:raise ValueError('Held response write was not completed')
        if len(oracle.events)!=event_count+1:raise ValueError('Unexpected independent client request count')
        received=oracle.events[-1];upstream=final['upstream']
        if received['status']!=upstream['status'] or received['responseBytes']!=upstream['bodyBytes'] or received['responseSha256']!=upstream['sha256']:raise ValueError('Held upstream bytes were not forwarded faithfully')
        proof=dict(passed=True,scope='Host-only real production response barrier; not Android cancellation/identity proof',
            actualUpstreamReceived=True,clientBlockedUntilRelease=True,rawBodyAndStatusUnchanged=True,independentCloudDecrypted=True,
            responseBodyOrCredentialsRecorded=False,hold=final,independentRead=result['proof'])
        (run.output/'production-response-hold.json').write_text(json.dumps(proof,indent=2)+'\n',encoding='utf-8')
        run.report['realProductionResponseHoldPassed']=True
    finally:
        hold.cancel();worker.join(timeout=5)
        run.report['responseHoldWorkerStopped']=not worker.is_alive()
        if worker.is_alive():raise RuntimeError('Owned held-response client did not stop')
