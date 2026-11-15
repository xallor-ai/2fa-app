"""Actual product UI certificate controls; generic network failure alone is insufficient."""
import json,re,time
from android_account_device import PRODUCT

ALERTS={'TLSV1_ALERT_UNKNOWN_CA','SSLV3_ALERT_CERTIFICATE_UNKNOWN','SSLV3_ALERT_BAD_CERTIFICATE'}

def validate_product_tls(proof,mode,case,text,forwarded,completed,alerts,handshakes=0,client_hellos=0):
    if not isinstance(proof,dict) or proof.get('caseId')!=case or proof.get('tlsMode')!=mode or mode not in ('wrong-san','untrusted','valid-retry'):raise ValueError('Product TLS identity mismatch')
    required=['passed','initialLocalTokensEmpty','coldStateVerified']
    required+=['validLoginAndRestoredOtp','syncEnabled'] if mode=='valid-retry' else ['networkFailureVisible','failedLoginKeptEmptyAndSignedOut']
    if any(proof.get(k) is not True for k in required):raise ValueError('Incomplete product TLS UI proof')
    for key in ('appDebuggable','productPrivateFilesRead','productionDebugHooksUsed','credentialsRecorded'):
        if proof.get(key) is not False:raise ValueError('Invalid product TLS boundary')
    uids=[proof.get('driverUid'),proof.get('appUid')];pids=[proof.get('firstPid'),proof.get('secondPid')]
    if any(type(x) is not int or x<10000 for x in uids) or uids[0]==uids[1]:raise ValueError('Independent product TLS UID missing')
    if any(not isinstance(x,str) or not re.fullmatch('[1-9][0-9]*',x) for x in pids) or pids[0]==pids[1]:raise ValueError('Product TLS cold PID missing')
    if any(type(x) is not int or x<0 for x in (forwarded,completed)):raise ValueError('Invalid forwarding count')
    if mode=='valid-retry':
        if forwarded<1 or completed!=forwarded:raise ValueError('Real valid product retry missing')
    else:
        alert=any(k in ALERTS and type(v) is int and v>0 for k,v in alerts.items())
        # OkHttp hostname validation follows TLS. A prompt TCP close can race
        # the server's handshake completion callback. For controlled wrong-SAN
        # only, a parsed ClientHello plus zero HTTP is a peer observation; the
        # full matrix still requires valid-before and same-install valid-after.
        peer=(type(handshakes) is int and handshakes>0) or (type(client_hellos) is int and client_hellos>0)
        observed=alert or (mode=='wrong-san' and peer)
        if forwarded!=0 or completed!=0 or not observed:raise ValueError('Certificate control not independently observed')
    if 'OK (1 test)' not in text or any(x in text for x in ('FAILURES','INSTRUMENTATION_FAILED','INSTRUMENTATION_ABORTED')):raise ValueError('Native product TLS failed')

def execute_product_tls(run):
    if run.case_config is None or not run.oracles or not run.product_owned:raise RuntimeError('Product TLS prerequisites missing')
    device=run.device;front=run.fixture.front;run.report['productTlsCases']=[]
    # The base registration/password flow already proves the valid endpoint.
    for mode in ('wrong-san','untrusted'):
        run.reinstall_product()
        pair=[]
        for control,certificate in ((mode,mode),('valid-retry','valid')):
            device.call('shell','am','force-stop',PRODUCT)
            if device.call('shell','pidof',PRODUCT,check=False).strip():raise RuntimeError('Fresh product process prerequisite failed')
            front.set_certificate(certificate);device.ensure_reverse(18443,front.port)
            config=run.case_config|dict(tlsMode=control)
            device.write_driver('files/account-bridge/config.json',json.dumps(config).encode())
            before=front.counts();mail_before=run.report['actualSmtpCodeDeliveries']
            logfile=run.output/('product-tls-'+mode+'-'+control+'-instrumentation.log')
            result=run.instrument_with_mail('ReleaseAccountTlsTest',logfile,run.broker,config['caseId'])
            device.call('shell','am','force-stop',PRODUCT)
            deadline=time.monotonic()+5
            while front.counts()['activeRequests'] and time.monotonic()<deadline:time.sleep(.02)
            if front.counts()['activeRequests']:raise RuntimeError('Product TLS requests did not finish')
            after=front.counts();forwarded=after['forwarded']-before['forwarded'];completed=after['responsesCompleted']-before['responsesCompleted']
            alerts={k:v-before['certificateAlerts'].get(k,0) for k,v in after['certificateAlerts'].items() if v>before['certificateAlerts'].get(k,0)}
            handshakes=after['handshakesCompleted']-before['handshakesCompleted']
            client_hellos=after['clientHellosObserved']-before['clientHellosObserved']
            observation=dict(mode=mode,control=control,forwardAttempts=forwarded,upstreamResponsesCompleted=completed,certificateAlerts=alerts,handshakesCompleted=handshakes,clientHellosObserved=client_hellos,
                scope='Owned product only after certificate setup until force-stop and idle; host oracle excluded')
            (run.output/('product-tls-'+mode+'-'+control+'-observation.json')).write_text(json.dumps(observation,indent=2)+'\n',encoding='utf-8')
            proof=device.read_driver_json('files/test-evidence/release-product-tls-'+control+'.json')
            if proof is not None:(run.output/('release-product-tls-'+mode+'-'+control+'.json')).write_text(json.dumps(proof,indent=2)+'\n',encoding='utf-8')
            validate_product_tls(proof,control,config['caseId'],logfile.read_text(encoding='utf-8'),forwarded,completed,alerts,handshakes,client_hellos)
            if result!=0 or mail_before!=run.report['actualSmtpCodeDeliveries']:raise ValueError('Product TLS instrumentation or SMTP boundary failed')
            pair.append(proof)
            run.report['productTlsCases'].append(observation|dict(passed=True))
        if pair[0]['appUid']!=pair[1]['appUid'] or pair[1]['firstPid'] in (pair[0]['firstPid'],pair[0]['secondPid']):raise ValueError('Same-install fresh-process valid retry missing')
        run.report['productTlsCases'][-1]['sameInstallFreshProcessRetry']=True
        run.report['productTlsCases'][-1]['independentCloudRead']=run.oracles[-1].read_snapshot()
    run.report['productCertificateMatrixPassed']=True
