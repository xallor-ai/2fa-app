"""Owned local TLS acceptance fixture. Never changes product trust configuration."""
from dataclasses import dataclass
from pathlib import Path
import datetime,hashlib,http.client,io,ipaddress,json,os,re,socket,ssl,sys,threading,time
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from cryptography import x509
from cryptography.hazmat.primitives import hashes,serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID,ExtendedKeyUsageOID
from cancellable_io import CancellationReader


def system_ca_path(subject_hash:str)->str:
    if not re.fullmatch(r'[0-9a-f]{8}',subject_hash):raise ValueError('Invalid system CA filename')
    return '/system/etc/security/cacerts/'+subject_hash+'.0'


@dataclass(frozen=True)
class CertificateSet:
    root_cert:Path
    valid_cert:Path
    valid_key:Path
    wrong_san_cert:Path
    wrong_san_key:Path
    untrusted_cert:Path
    untrusted_key:Path
    subject_hash:str


def create_certificates(directory:Path)->CertificateSet:
    directory=Path(directory);directory.mkdir(mode=0o700,parents=True,exist_ok=False)
    now=datetime.datetime.now(datetime.timezone.utc)
    def key():return rsa.generate_private_key(public_exponent=65537,key_size=2048)
    def name(value):return x509.Name([x509.NameAttribute(NameOID.COMMON_NAME,value)])
    def root(label):
        private=key();subject=name(label)
        cert=(x509.CertificateBuilder().subject_name(subject).issuer_name(subject).public_key(private.public_key())
              .serial_number(x509.random_serial_number()).not_valid_before(now-datetime.timedelta(minutes=5))
              .not_valid_after(now+datetime.timedelta(days=2)).add_extension(x509.BasicConstraints(ca=True,path_length=0),critical=True)
              .add_extension(x509.KeyUsage(False,False,False,False,False,True,True,False,False),critical=True)
              .add_extension(x509.SubjectKeyIdentifier.from_public_key(private.public_key()),critical=False).sign(private,hashes.SHA256()))
        return private,cert
    private,ca=root('Xallor isolated acceptance CA');other_private,other_ca=root('Xallor untrusted control CA')
    def write(filename,data,private=False):
        path=directory/filename
        descriptor=os.open(path,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600 if private else 0o644)
        with os.fdopen(descriptor,'wb') as stream:stream.write(data)
        return path
    root_path=write('root.crt',ca.public_bytes(serialization.Encoding.PEM))
    def leaf(label,issuer_key,issuer,wrong_san=False):
        leaf_key=key();san=x509.DNSName('wrong.xallor.invalid') if wrong_san else x509.IPAddress(ipaddress.ip_address('127.0.0.1'))
        cert=(x509.CertificateBuilder().subject_name(name(label)).issuer_name(issuer.subject).public_key(leaf_key.public_key())
              .serial_number(x509.random_serial_number()).not_valid_before(now-datetime.timedelta(minutes=5))
              .not_valid_after(now+datetime.timedelta(days=1)).add_extension(x509.BasicConstraints(ca=False,path_length=None),critical=True)
              .add_extension(x509.SubjectAlternativeName([san]),critical=False)
              .add_extension(x509.ExtendedKeyUsage([ExtendedKeyUsageOID.SERVER_AUTH]),critical=False)
              .add_extension(x509.AuthorityKeyIdentifier.from_issuer_public_key(issuer_key.public_key()),critical=False)
              .sign(issuer_key,hashes.SHA256()))
        return (write(label+'.crt',cert.public_bytes(serialization.Encoding.PEM)),
                write(label+'.key',leaf_key.private_bytes(serialization.Encoding.PEM,serialization.PrivateFormat.PKCS8,serialization.NoEncryption()),private=True))
    valid=leaf('valid',private,ca);wrong=leaf('wrong-san',private,ca,True);untrusted=leaf('untrusted',other_private,other_ca)
    # Legacy Android/OpenSSL subject-name lookup, not a certificate signature hash.
    subject_hash=f"{int.from_bytes(hashlib.md5(ca.subject.public_bytes()).digest()[:4],'little'):08x}"
    return CertificateSet(root_path,*valid,*wrong,*untrusted,subject_hash)


class _ResponseSocket:
    def __init__(self,connection,cancelled):self.connection,self.cancelled=connection,cancelled
    def makefile(self,mode):
        if mode!='rb':raise ValueError('Only backend response reads are supported')
        # HTTPConnection may close its original handle as soon as HTTP/1.0
        # headers arrive. The response reader owns a duplicate until body EOF.
        return io.BufferedReader(CancellationReader(self.connection.dup(),self.cancelled))


class _TlsServer(ThreadingHTTPServer):
    """Handshake in workers, so an idle TLS peer cannot block the accept loop."""
    daemon_threads=True
    def __init__(self,address,handler,context):
        self.context=context;self.gate=threading.Lock();self.clients=set();self.workers=set();self.stopping=False;self.failure_types={}
        super().__init__(address,handler)
    def get_request(self):
        # On Windows, closing a socket in another thread need not wake a pending
        # SSL read immediately. Bound first-handshake/header idleness separately;
        # ordinary request processing resets its existing five-second timeout.
        raw,address=super().get_request();raw.settimeout(2)
        try:client=self.context.wrap_socket(raw,server_side=True,do_handshake_on_connect=False)
        except BaseException:raw.close();raise
        with self.gate:self.clients.add(client)
        return client,address
    def process_request(self,request,address):
        with self.gate:
            if self.stopping:
                request.close();self.clients.discard(request);return
            worker=threading.Thread(target=self.process_request_thread,args=(request,address),daemon=True)
            self.workers.add(worker);worker.start()
    def process_request_thread(self,request,address):
        try:super().process_request_thread(request,address)
        finally:
            with self.gate:self.workers.discard(threading.current_thread())
    def shutdown_request(self,request):
        try:super().shutdown_request(request)
        finally:
            with self.gate:self.clients.discard(request)
    def handle_error(self,request,address):
        # Never print request headers, exception messages, bodies or trace locals.
        kind=sys.exc_info()[0].__name__
        with self.gate:self.failure_types[kind]=self.failure_types.get(kind,0)+1
    def stop_clients(self):
        with self.gate:self.stopping=True;workers=list(self.workers)
        # SSLSocket.close from a different thread can itself block on Windows.
        # Workers own their SSL handles; bounded I/O lets them release those handles.
        deadline=time.monotonic()+5
        for worker in workers:worker.join(timeout=max(0,deadline-time.monotonic()))
        if any(worker.is_alive() for worker in workers):raise RuntimeError('TLS request workers did not stop')


class TlsFixture:
    """Real HTTPS-to-loopback HTTP forwarding; no auth/sync response synthesis."""
    LIMIT=2*1024*1024
    HOP={'connection','proxy-connection','keep-alive','transfer-encoding','te','trailer','upgrade'}
    ROUTES={'/health','/v1/auth/email/start','/v1/auth/email/verify','/v1/auth/register','/v1/auth/parameters','/v1/auth/password','/v1/auth/logout','/v1/account','/v1/sync/head','/v1/sync/snapshot','/v1/sync/authorize'}
    ERROR_CODES={'invalid_request','invalid_credentials','account_exists','account_not_found','rate_limited','mail_unavailable','reauthentication_required','json_required','body_too_large','unavailable'}
    def __init__(self,certificates:CertificateSet,backend_port:int,port:int=0):
        if not 1<=backend_port<=65535 or not 0<=port<=65535:raise ValueError('Invalid fixture port')
        self.certificates,self.backend_port=certificates,backend_port
        self._lock=threading.Lock();self._forwarded=0;self._responses=0;self._events=[];self._upstreams=set();self._closing=False;self._server=None;self._thread=None
        self._start('valid',port)
    def _start(self,mode,port):
        self._closing=False
        pairs={'valid':(self.certificates.valid_cert,self.certificates.valid_key),
               'wrong-san':(self.certificates.wrong_san_cert,self.certificates.wrong_san_key),
               'untrusted':(self.certificates.untrusted_cert,self.certificates.untrusted_key)}
        if mode not in pairs:raise ValueError('Invalid certificate control')
        owner=self
        class Handler(BaseHTTPRequestHandler):
            def log_message(self,*args):pass
            def do_GET(self):self.forward()
            def do_POST(self):self.forward()
            def do_PUT(self):self.forward()
            def do_PATCH(self):self.forward()
            def do_DELETE(self):self.forward()
            def forward(self):
                if not self.path.startswith('/') or self.path.startswith('//') or self.headers.get('Transfer-Encoding') is not None:
                    self.send_error(400);return
                lengths=self.headers.get_all('Content-Length',[])
                if len(lengths)>1 or (lengths and not re.fullmatch(r'[0-9]{1,8}',lengths[0])):
                    self.send_error(400);return
                length=int(lengths[0]) if lengths else 0
                if length>owner.LIMIT:self.send_error(413);return
                self.connection.settimeout(5)
                connection=http.client.HTTPConnection('127.0.0.1',owner.backend_port,timeout=5)
                connection.response_class=lambda sock,**kw:http.client.HTTPResponse(_ResponseSocket(sock,lambda:owner._closing),**kw)
                try:
                    body=self.rfile.read(length)
                    if len(body)!=length:raise ValueError('Incomplete request')
                    headers={k:v for k,v in self.headers.items() if k.lower() not in owner.HOP|{'host','content-length'}}
                    headers['Content-Length']=str(length)
                    with owner._lock:
                        if owner._closing:raise OSError('Fixture closing')
                        owner._upstreams.add(connection)
                        # Count attempts before network I/O, even if the reply fails.
                        owner._forwarded+=1
                    connection.request(self.command,self.path,body,headers)
                    reply=connection.getresponse();data=reply.read(owner.LIMIT+1)
                    if len(data)>owner.LIMIT:raise ValueError('Oversized backend response')
                    event={'route':self.path if self.path in owner.ROUTES else 'other','method':self.command,'status':reply.status,'responseBytes':len(data)}
                    if reply.status>=400:
                        try:
                            error=json.loads(data).get('error')
                            event['publicErrorCode']=error if isinstance(error,str) and error in owner.ERROR_CODES else 'other'
                        except (ValueError,AttributeError):event['publicErrorCode']='other'
                    with owner._lock:
                        owner._responses+=1
                        if len(owner._events)<256:owner._events.append(event)
                    self.send_response(reply.status)
                    for k,v in reply.getheaders():
                        if k.lower() not in owner.HOP|{'content-length','server','date'}:self.send_header(k,v)
                    self.send_header('Content-Length',str(len(data)))
                    self.send_header('Connection','close');self.close_connection=True
                    self.end_headers();self.wfile.write(data)
                except (OSError,ValueError,http.client.HTTPException):
                    try:self.send_error(502)
                    except OSError:pass
                finally:
                    connection.close()
                    with owner._lock:owner._upstreams.discard(connection)
        context=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER);context.minimum_version=ssl.TLSVersion.TLSv1_2
        context.load_cert_chain(*map(str,pairs[mode]))
        server=_TlsServer(('127.0.0.1',port),Handler,context)
        self._server=server;self.port=server.server_port
        self._thread=threading.Thread(target=lambda:server.serve_forever(poll_interval=.1),daemon=True);self._thread.start()
    def set_certificate(self,mode:str):
        if mode not in ('valid','wrong-san','untrusted'):raise ValueError('Invalid certificate control')
        port=self.port;self.close();self._start(mode,port)
    def counts(self):
        with self._lock:return {'forwarded':self._forwarded,'responsesCompleted':self._responses,'forwardedScope':'Request attempts, including failed upstream replies','events':[dict(e) for e in self._events]}
    def close(self):
        if self._server is not None:
            server=self._server;self._server=None
            with self._lock:self._closing=True
            server.shutdown()
            errors=[]
            try:
                try:server.stop_clients()
                except Exception as error:errors.append(type(error).__name__)
            finally:server.server_close();self._thread.join(timeout=5)
            if self._thread.is_alive():raise RuntimeError('TLS fixture did not stop')
            if errors:raise RuntimeError('TLS fixture cleanup incomplete')
