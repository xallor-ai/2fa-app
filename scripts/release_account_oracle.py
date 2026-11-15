"""Independent fixture-only account/snapshot reader (OpenSSL, not product BC).

Only generated .test identities/public test passwords enter this tool. Network
credentials, roots, plaintext and response bodies are never proof/log fields.
Python object disposal is not a guarantee of zeroed interpreter memory.
"""
import base64,hashlib,http.client,json,re,ssl,struct,uuid
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.argon2 import Argon2id
from cryptography.hazmat.primitives.kdf.hkdf import HKDF

PROFILE='argon2id-v19-m65536-t3-p1-hkdf-sha256-v1'
HEADER=struct.Struct('>4sBBI16s12sI')
LIMIT=2*1024*1024

def _wire(value,size=None):
    if not isinstance(value,str) or not re.fullmatch('[A-Za-z0-9_-]+',value) or len(value)>3*LIMIT:raise ValueError('Invalid oracle binary field')
    try:data=base64.urlsafe_b64decode(value+'='*(-len(value)%4))
    except Exception:raise ValueError('Invalid oracle binary field') from None
    if (size is not None and len(data)!=size) or _b64(data)!=value:raise ValueError('Invalid oracle binary field')
    return data

def _b64(value):return base64.urlsafe_b64encode(value).decode('ascii').rstrip('=')

def _scope(value):
    if not isinstance(value,dict) or set(value)!=set(('accountId','vaultId')):raise ValueError('Invalid oracle scope')
    for name in ('accountId','vaultId'):
        try:
            if not isinstance(value[name],str) or str(uuid.UUID(value[name]))!=value[name]:raise ValueError()
        except (ValueError,TypeError,AttributeError):raise ValueError('Invalid oracle scope') from None
    return dict(value)

def _context(scope,purpose):
    scope=_scope(scope);return 'xallor:account:v1:'+purpose+':'+scope['accountId']+':'+scope['vaultId']

def _expand(key,context):return HKDF(algorithm=hashes.SHA256(),length=32,salt=None,info=context.encode('utf-8')).derive(key)

def _open(data,key,context):
    try:
        if not 58<=len(data)<=LIMIT:raise ValueError()
        magic,version,mode,cost,salt,nonce,length=HEADER.unpack(data[:HEADER.size])
        if (magic,version,mode,cost,salt)!=(b'XALE',1,0,0,bytes(16)) or length!=len(data)-HEADER.size:raise ValueError()
        return AESGCM(key).decrypt(nonce,data[HEADER.size:],data[:HEADER.size]+context.encode('utf-8'))
    except Exception:raise ValueError('Oracle envelope authentication failed') from None

class PasswordMaterial:
    def __init__(self,scope,parameters,password):
        self.scope=_scope(scope)
        if not isinstance(parameters,dict) or parameters.get('profile')!=PROFILE:raise ValueError('Unsupported oracle password profile')
        self.parameters=dict(parameters);salt=_wire(parameters.get('salt'),32)
        if not isinstance(password,str) or not 12<=len(password)<=1024:raise ValueError('Invalid fixture password')
        derived=Argon2id(salt=salt,length=32,iterations=3,lanes=1,memory_cost=65536).derive(password.encode('utf-8'))
        self.authentication=_expand(derived,_context(scope,'password-auth'))
        self.wrapping=_expand(derived,_context(scope,'password-key'))
    def __repr__(self):return '<PasswordMaterial redacted>'
    def open_root(self,bundle):
        if not isinstance(bundle,dict) or bundle.get('scope')!=self.scope or bundle.get('password')!=self.parameters or type(bundle.get('version')) is not int or bundle['version']!=1:raise ValueError('Oracle key-bundle context mismatch')
        context=_context(self.scope,'password-wrap')+':'+PROFILE+':'+self.parameters['salt']
        root=_open(_wire(bundle.get('passwordWrap'),90),self.wrapping,context)
        if len(root)!=32:raise ValueError('Oracle root size mismatch')
        return root

def open_snapshot(root,scope,epoch,revision,ciphertext):
    if len(root)!=32 or any(type(v) is not int or not 0<v<2**63 for v in (epoch,revision)):raise ValueError('Invalid oracle snapshot identity')
    key=_expand(root,_context(scope,'snapshot-key')+':'+str(epoch))
    return _open(_wire(ciphertext),key,_context(scope,'snapshot')+':'+str(epoch)+':'+str(revision))

def verify_network_document(raw,fixture_kind='network'):
    try:
        value=json.loads(raw)
        if type(value.get('version')) is not int or value['version']!=1 or value.get('deletedGroups',[])!=[]:raise ValueError()
        vault=value['vault']
        if type(vault.get('version')) is not int or vault['version']!=1 or len(vault['entries'])!=1 or vault.get('groups',[])!=[] or vault.get('deletions',[]) or vault.get('pendingUndo') is not None:raise ValueError()
        token=vault['entries'][0]
        identities={'network':('Release Network','release-network-user'),'other':('Release Other','release-other-user')}
        if fixture_kind not in identities:raise ValueError()
        issuer,account=identities[fixture_kind]
        secret='GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ' if fixture_kind=='network' else 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZA'
        expected=dict(issuer=issuer,account=account,secret=secret,algorithm='SHA1',digits=6,period=30)
        if any(token.get(k)!=v for k,v in expected.items()) or type(token.get('digits')) is not int or type(token.get('period')) is not int:raise ValueError()
        if token.get('groupId') is not None:raise ValueError()
        if str(uuid.UUID(token['id']))!=token['id']:raise ValueError()
    except Exception:raise ValueError('Oracle public network document mismatch') from None
    return dict(credentialAndParametersVerified=True,fixtureKind=fixture_kind,tokenCount=1,groupCount=0,groupScope='No group created in this business slice',deletedOrUndoSnapshotsAbsent=True)

class AccountOracle:
    ROUTES={('POST','/v1/auth/parameters'),('POST','/v1/auth/password'),('POST','/v1/auth/logout'),('GET','/v1/account/keys'),('GET','/v1/sync/snapshot'),
            ('POST','/v1/auth/email/start'),('POST','/v1/auth/email/verify'),('POST','/v1/auth/register'),('GET','/v1/sync/head'),('POST','/v1/sync/authorize'),('PUT','/v1/sync/snapshot')}
    def __init__(self,port,root_cert,email,password,fixture_kind='network'):
        if not re.fullmatch('[0-9a-f]{32}@xallor.test',email) or type(port) is not int or not 1<=port<=65535:raise ValueError('Generated fixture identity required')
        if fixture_kind not in ('network','other'):raise ValueError('Invalid public fixture kind')
        self.fixture_kind=fixture_kind
        self.port,self.email=port,email
        self.context=ssl.create_default_context(cafile=str(root_cert));self.password=password
        self._token=None;self._root=None;self.scope=None;self.events=[]
    def __repr__(self):return '<AccountOracle redacted>'
    def request(self,method,path,body=None,authenticated=False,expected=200,fixture_marker=None):
        if (method,path) not in self.ROUTES:raise ValueError('Invalid oracle route')
        connection=http.client.HTTPSConnection('127.0.0.1',self.port,context=self.context,timeout=5)
        headers={'Content-Type':'application/json','Connection':'close'}
        if fixture_marker is not None:
            if (method,path)!=('GET','/v1/sync/snapshot') or not isinstance(fixture_marker,str) or not re.fullmatch('[0-9a-f]{32}',fixture_marker):raise ValueError('Invalid oracle fixture marker')
            headers['X-Xallor-Fixture-Request']=fixture_marker
        if authenticated:
            _wire(self._token,32);headers['Authorization']='Bearer '+self._token
        try:
            connection.request(method,path,json.dumps(body).encode('utf-8') if body is not None else None,headers)
            reply=connection.getresponse();raw=reply.read(LIMIT+1)
            self.events.append(dict(route=path,method=method,status=reply.status,responseBytes=len(raw),responseSha256=hashlib.sha256(raw).hexdigest()))
            if len(raw)>LIMIT or reply.status!=expected:raise ValueError('Oracle HTTP status or bound rejected')
            try:return json.loads(raw)
            except Exception:raise ValueError('Oracle response JSON rejected') from None
        except (OSError,http.client.HTTPException):raise RuntimeError('Oracle fixture transport failed') from None
        finally:connection.close()
    def login(self):
        parameters=self.request('POST','/v1/auth/parameters',dict(email=self.email))
        material=PasswordMaterial(parameters['scope'],parameters['password'],self.password)
        session=self.request('POST','/v1/auth/password',dict(email=self.email,authentication=_b64(material.authentication)))
        if session['account']['scope']!=material.scope or session['account']['email']!=self.email:raise ValueError('Oracle authenticated identity mismatch')
        _wire(session['accessToken'],32);_wire(session['refreshToken'],32)
        self._token=session['accessToken'];self.scope=material.scope
        bundle=self.request('GET','/v1/account/keys',authenticated=True)['bundle']
        self._root=material.open_root(bundle)
        # A different real password-derived authenticator must fail at the server.
        wrong=PasswordMaterial(parameters['scope'],parameters['password'],'wrong-public-oracle-password')
        self.request('POST','/v1/auth/password',dict(email=self.email,authentication=_b64(wrong.authentication)),expected=401)
    def read_snapshot(self,fixture_marker=None):
        if self._root is None:raise RuntimeError('Oracle is not unlocked')
        response=self.request('GET','/v1/sync/snapshot',authenticated=True,fixture_marker=fixture_marker)
        head=response['head'];version=head['version']
        if head['scope']!=self.scope or head['enabled'] is not True or head.get('requiresConfirmation',False) is not False:raise ValueError('Oracle cloud identity/state rejected')
        try:
            if str(uuid.UUID(version['generation']))!=version['generation']:raise ValueError()
        except Exception:raise ValueError('Oracle generation rejected') from None
        ciphertext=response['ciphertext'];raw=open_snapshot(self._root,self.scope,version['epoch'],version['revision'],ciphertext)
        verified=verify_network_document(raw,self.fixture_kind)
        # Changing authenticated revision must reject the same actual ciphertext.
        try:open_snapshot(self._root,self.scope,version['epoch'],version['revision']+1,ciphertext)
        except ValueError:pass
        else:raise ValueError('Oracle accepted mismatched snapshot context')
        return dict(passed=True,oracle='cryptography49/OpenSSL Argon2id/HKDF/AES-GCM; independent Python',
            ciphertextSha256=hashlib.sha256(_wire(ciphertext)).hexdigest(),version=dict(version),wrongRevisionRejected=True,
            passwordAuthenticationVerified=True,wrongPasswordRejected=True,**verified)
    def close(self):
        try:
            if self._token is not None:self.request('POST','/v1/auth/logout',{},authenticated=True)
        finally:self._token=None;self._root=None;self.password=None
