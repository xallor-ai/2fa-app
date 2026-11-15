from pathlib import Path
import sys,tempfile,unittest,ssl,http.client,threading,subprocess,textwrap,queue,time,socket
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_release_tls import create_certificates,system_ca_path,TlsFixture

class TlsFixtureTest(unittest.TestCase):
    def setUp(self):
        self.directory=tempfile.TemporaryDirectory();self.root=Path(self.directory.name)
        self.certificates=create_certificates(self.root/'certs');self.received=[];self.marker_presence=[]
        self.hold_started=threading.Event();self.release=threading.Event()
        received,hold_started,release=self.received,self.hold_started,self.release
        marker_presence=self.marker_presence
        class Backend(BaseHTTPRequestHandler):
            def do_GET(self):
                received.append(self.path)
                marker_presence.append('X-Xallor-Fixture-Request' in self.headers)
                if self.path=='/nonstring-error':
                    data=b'{"error":[]}'
                    self.send_response(400);self.send_header('Content-Length',str(len(data)));self.end_headers();self.wfile.write(data);return
                if self.path=='/hold':hold_started.set();release.wait(5);self.close_connection=True;return
                if self.path=='/abort':self.close_connection=True;return
                data=b'actual-local-backend'
                self.send_response(201);self.send_header('Content-Length',str(len(data)));self.end_headers();self.wfile.write(data)
            def log_message(self,*args):pass
        self.backend=ThreadingHTTPServer(('127.0.0.1',0),Backend)
        self.thread=threading.Thread(target=self.backend.serve_forever,daemon=True);self.thread.start()
        self.front=TlsFixture(self.certificates,self.backend.server_port)
    def tearDown(self):
        self.release.set();self.front.close();self.backend.shutdown();self.backend.server_close();self.thread.join(timeout=5);self.directory.cleanup()
    def get(self,context,path='/health',marker=None):
        connection=http.client.HTTPSConnection('127.0.0.1',self.front.port,context=context,timeout=5)
        try:
            connection.request('GET',path,headers={'X-Xallor-Fixture-Request':marker} if marker is not None else {});response=connection.getresponse();return response.status,response.read()
        finally:connection.close()
    def test_target_cannot_escape_system_ca_directory(self):
        for value in ('../x','abcd.0','ABCDEF12','','123456789'):
            with self.assertRaises(ValueError):system_ca_path(value)
        self.assertEqual('/system/etc/security/cacerts/1234abcd.0',system_ca_path('1234abcd'))
    def test_valid_chain_and_ip_san_forward_real_response(self):
        context=ssl.create_default_context(cafile=str(self.certificates.root_cert))
        self.assertEqual((201,b'actual-local-backend'),self.get(context));self.assertEqual(['/health'],self.received)
    def test_route_counts_remain_exact_after_diagnostic_event_cap(self):
        context=ssl.create_default_context(cafile=str(self.certificates.root_cert))
        for _ in range(260):self.assertEqual(201,self.get(context)[0])
        counts=self.front.counts()
        self.assertEqual(260,counts['routeRequests']['/health']['GET'])
        self.assertLessEqual(len(counts['events']),256)
    def test_received_backend_response_is_held_then_released_byte_for_byte(self):
        hold=self.front.hold_next_response('GET','/health',max_seconds=2);result=[]
        worker=threading.Thread(target=lambda:result.append(self.get(ssl.create_default_context(cafile=str(self.certificates.root_cert)))),daemon=True)
        worker.start()
        try:
            self.assertTrue(hold.entered.wait(3));self.assertEqual(['/health'],self.received)
            self.assertEqual(1,self.front.counts()['responsesCompleted']);self.assertEqual([],result)
            hold.release();worker.join(2)
            self.assertEqual([(201,b'actual-local-backend')],result)
            deadline=time.monotonic()+1
            while not hold.snapshot()['proxyWriteCompleted'] and time.monotonic()<deadline:time.sleep(.01)
            self.assertTrue(hold.snapshot()['proxyWriteCompleted'])
        finally:hold.cancel();worker.join(2)
    def test_hold_marker_binds_the_client_and_never_reaches_the_backend(self):
        hold=self.front.hold_next_response('GET','/health',request_marker='a'*32,max_seconds=2)
        context=ssl.create_default_context(cafile=str(self.certificates.root_cert))
        self.assertEqual(201,self.get(context)[0]);self.assertFalse(hold.entered.is_set())
        self.assertEqual(201,self.get(context,marker='b'*32)[0]);self.assertFalse(hold.entered.is_set())
        result=[];worker=threading.Thread(target=lambda:result.append(self.get(context,marker='a'*32)),daemon=True);worker.start()
        try:
            self.assertTrue(hold.entered.wait(3));self.assertEqual([],result)
            self.assertEqual([False,False,False],self.marker_presence)
            hold.release();worker.join(2);self.assertEqual([(201,b'actual-local-backend')],result)
        finally:hold.cancel();worker.join(2)
    def test_fixture_close_cancels_a_received_held_response_without_fake_success(self):
        hold=self.front.hold_next_response('GET','/health');result=[]
        def read():
            try:result.append(self.get(ssl.create_default_context(cafile=str(self.certificates.root_cert))))
            except Exception as error:result.append(type(error).__name__)
        worker=threading.Thread(target=read,daemon=True);worker.start()
        try:
            self.assertTrue(hold.entered.wait(3));started=time.monotonic();self.front.close()
            self.assertLess(time.monotonic()-started,4);worker.join(2);self.assertFalse(worker.is_alive())
            self.assertTrue(hold.snapshot()['cancelled']);self.assertFalse(hold.snapshot()['proxyWriteCompleted'])
            self.assertIsInstance(result[0],str)
        finally:hold.cancel();worker.join(2)
    def test_certificate_alert_is_distinguished_from_plain_transport_failure(self):
        self.front.set_certificate('untrusted')
        context=ssl.create_default_context(cafile=str(self.certificates.root_cert))
        incoming,outgoing=ssl.MemoryBIO(),ssl.MemoryBIO()
        peer=context.wrap_bio(incoming,outgoing,server_hostname='127.0.0.1');rejected=False
        # Keep ownership of TCP after OpenSSL rejects trust. An automatic socket
        # close on Windows can reset the peer before its fatal alert is read.
        with socket.create_connection(('127.0.0.1',self.front.port),timeout=3) as raw:
            while True:
                try:peer.do_handshake();break
                except ssl.SSLWantReadError:
                    pending=outgoing.read()
                    if pending:raw.sendall(pending)
                    data=raw.recv(32768);self.assertTrue(data);incoming.write(data)
                except ssl.SSLCertVerificationError:
                    rejected=True;pending=outgoing.read()
                    self.assertTrue(pending);raw.sendall(pending);break
            self.assertTrue(rejected)
            deadline=time.monotonic()+2
            while not self.front.counts().get('certificateAlerts') and time.monotonic()<deadline:time.sleep(.02)
            counts=self.front.counts()
            self.assertGreater(sum(counts['certificateAlerts'].values()),0,counts)
            self.assertEqual(0,counts['forwarded']);self.assertEqual([],self.received)
    def test_post_handshake_hostname_rejection_has_handshake_without_http(self):
        self.front.set_certificate('wrong-san')
        context=ssl.create_default_context(cafile=str(self.certificates.root_cert));context.check_hostname=False
        # Simulate a client library that checks hostname after TLS, as OkHttp
        # does. Trust-chain verification stays enabled; no HTTP is sent.
        with context.wrap_socket(__import__('socket').create_connection(('127.0.0.1',self.front.port),timeout=3),server_hostname='127.0.0.1') as peer:
            from cryptography import x509
            from cryptography.x509.oid import ExtensionOID
            cert=x509.load_der_x509_certificate(peer.getpeercert(binary_form=True))
            san=cert.extensions.get_extension_for_oid(ExtensionOID.SUBJECT_ALTERNATIVE_NAME).value
            self.assertEqual(['wrong.xallor.invalid'],san.get_values_for_type(x509.DNSName))
            deadline=time.monotonic()+2
            # TLS1.3 client completion can precede server completion. Keep the
            # peer open while asserting that separate server-side observation.
            while not self.front.counts().get('handshakesCompleted') and time.monotonic()<deadline:time.sleep(.02)
        deadline=time.monotonic()+2
        while not self.front.counts().get('handshakesCompleted') and time.monotonic()<deadline:time.sleep(.02)
        counts=self.front.counts();self.assertGreater(counts['handshakesCompleted'],0)
        self.assertGreater(counts['clientHellosObserved'],0)
        self.assertEqual(0,counts['forwarded']);self.assertEqual([],self.received)
    def test_closing_http10_fixture_explicitly_prevents_stale_connection_reuse(self):
        context=ssl.create_default_context(cafile=str(self.certificates.root_cert))
        connection=http.client.HTTPSConnection('127.0.0.1',self.front.port,context=context,timeout=5)
        try:
            connection.request('GET','/health');response=connection.getresponse()
            self.assertEqual(10,response.version);self.assertEqual('close',response.getheader('Connection'))
            self.assertEqual(b'actual-local-backend',response.read())
        finally:connection.close()
    def test_unknown_root_fails_before_forwarding(self):
        with self.assertRaises(ssl.SSLCertVerificationError):self.get(ssl.create_default_context())
        self.assertEqual([],self.received)
    def test_trusted_wrong_san_fails_before_forwarding(self):
        self.front.set_certificate('wrong-san')
        context=ssl.create_default_context(cafile=str(self.certificates.root_cert))
        with self.assertRaises(ssl.SSLCertVerificationError):self.get(context)
        self.assertEqual([],self.received)
    def test_unrelated_issuer_fails_before_forwarding(self):
        self.front.set_certificate('untrusted')
        context=ssl.create_default_context(cafile=str(self.certificates.root_cert))
        with self.assertRaises(ssl.SSLCertVerificationError):self.get(context)
        self.assertEqual([],self.received)
    def test_certificate_creation_refuses_replacing_runtime_material(self):
        before=self.certificates.root_cert.read_bytes()
        with self.assertRaises(FileExistsError):create_certificates(self.root/'certs')
        self.assertEqual(before,self.certificates.root_cert.read_bytes())
    def test_backend_receipt_is_not_hidden_by_incomplete_reply(self):
        context=ssl.create_default_context(cafile=str(self.certificates.root_cert))
        self.assertEqual(502,self.get(context,'/abort')[0]);self.assertEqual(['/abort'],self.received)
        self.assertEqual(1,self.front.counts()['forwarded'])
    def test_safe_error_observer_does_not_change_malformed_upstream_reply(self):
        context=ssl.create_default_context(cafile=str(self.certificates.root_cert))
        self.assertEqual((400,b'{"error":[]}'),self.get(context,'/nonstring-error'))
        self.assertEqual('other',self.front.counts()['events'][-1]['publicErrorCode'])
    def test_idle_tls_client_cannot_block_fixture_shutdown(self):
        script=textwrap.dedent('''
            import socket,time,tempfile,faulthandler,sys
            from pathlib import Path
            from android_release_tls import create_certificates,TlsFixture
            with tempfile.TemporaryDirectory() as folder:
                cert=create_certificates(Path(folder)/'certs')
                front=TlsFixture(cert,9)
                peer=socket.create_connection(('127.0.0.1',front.port),timeout=1)
                try:
                    # The peer deliberately sends no handshake. Wait for the accept.
                    time.sleep(.2)
                    print('READY',flush=True)
                    assert sys.stdin.readline().strip()=='close'
                    faulthandler.dump_traceback_later(2)
                    front.close()
                finally:peer.close();faulthandler.cancel_dump_traceback_later()
            ''')
        child=subprocess.Popen([sys.executable,'-B','-c',script],cwd=Path(__file__).resolve().parents[1],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.PIPE)
        ready=queue.Queue();reader=threading.Thread(target=lambda:ready.put(child.stdout.readline()),daemon=True);reader.start()
        try:
            self.assertEqual(b'READY',ready.get(timeout=15).rstrip(b'\r\n'));reader.join(timeout=1)
            try:stdout,stderr=child.communicate(input=b'close\n',timeout=4)
            except subprocess.TimeoutExpired as error:
                self.fail('Idle TLS peer prevented bounded fixture shutdown: '+(error.stderr or b'').decode(errors='replace'))
            self.assertEqual(0,child.returncode,stderr.decode(errors='replace'))
        finally:
            if child.poll() is None:child.kill()
            child.communicate(timeout=5)
    def test_waiting_for_real_backend_reply_can_be_cancelled_during_close(self):
        context=ssl.create_default_context(cafile=str(self.certificates.root_cert));result=[]
        def request():
            try:result.append(self.get(context,'/hold'))
            except Exception as error:result.append(type(error).__name__)
        worker=threading.Thread(target=request,daemon=True);worker.start()
        try:
            self.assertTrue(self.hold_started.wait(timeout=5),'Backend never received the actual request')
            started=time.monotonic();self.front.close()
            self.assertLess(time.monotonic()-started,4)
            worker.join(timeout=1);self.assertFalse(worker.is_alive())
            self.assertEqual(['/hold'],self.received);self.assertEqual(1,self.front.counts()['forwarded'])
            self.assertEqual(0,self.front.counts()['responsesCompleted'])
        finally:self.release.set()
