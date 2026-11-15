from pathlib import Path
import sys,tempfile,unittest,ssl,http.client,threading,subprocess,textwrap,queue,time
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_release_tls import create_certificates,system_ca_path,TlsFixture

class TlsFixtureTest(unittest.TestCase):
    def setUp(self):
        self.directory=tempfile.TemporaryDirectory();self.root=Path(self.directory.name)
        self.certificates=create_certificates(self.root/'certs');self.received=[]
        self.hold_started=threading.Event();self.release=threading.Event()
        received,hold_started,release=self.received,self.hold_started,self.release
        class Backend(BaseHTTPRequestHandler):
            def do_GET(self):
                received.append(self.path)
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
    def get(self,context,path='/health'):
        connection=http.client.HTTPSConnection('127.0.0.1',self.front.port,context=context,timeout=5)
        try:
            connection.request('GET',path);response=connection.getresponse();return response.status,response.read()
        finally:connection.close()
    def test_target_cannot_escape_system_ca_directory(self):
        for value in ('../x','abcd.0','ABCDEF12','','123456789'):
            with self.assertRaises(ValueError):system_ca_path(value)
        self.assertEqual('/system/etc/security/cacerts/1234abcd.0',system_ca_path('1234abcd'))
    def test_valid_chain_and_ip_san_forward_real_response(self):
        context=ssl.create_default_context(cafile=str(self.certificates.root_cert))
        self.assertEqual((201,b'actual-local-backend'),self.get(context));self.assertEqual(['/health'],self.received)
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
