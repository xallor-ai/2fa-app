"""One host-owned pause after a real upstream reply; contains metadata, not body."""
import re,threading,time

ROUTES={('GET','/health'),('GET','/v1/account/keys'),('GET','/v1/sync/head'),('GET','/v1/sync/snapshot'),
        ('POST','/v1/auth/password'),('POST','/v1/auth/register'),('POST','/v1/auth/email/verify'),
        ('POST','/v1/sync/authorize'),('POST','/v1/sync/clear'),('PUT','/v1/sync/snapshot')}

class ResponseHold:
    def __init__(self,method,route,max_seconds=10,request_marker=None):
        if (method,route) not in ROUTES or type(max_seconds) not in (int,float) or not 0<max_seconds<=10:raise ValueError('Invalid response hold')
        if request_marker is not None and (not isinstance(request_marker,str) or not re.fullmatch('[0-9a-f]{32}',request_marker)):raise ValueError('Invalid fixture request marker')
        self._marker=request_marker
        self.method,self.route,self.max_seconds=method,route,max_seconds
        self.entered=threading.Event();self._wake=threading.Event();self._lock=threading.Lock()
        self._claimed=False;self._upstream=None;self._released=False;self._cancelled=False;self._timedout=False;self._written=False;self._failed=False;self._deadline=None
    def claim(self,method,route,marker=None):
        with self._lock:
            if self._claimed or self._cancelled or (method,route)!=(self.method,self.route) or marker!=self._marker:return False
            self._claimed=True;return True
    def wait(self,metadata):
        if not isinstance(metadata,dict) or set(metadata)!=set(('status','bodyBytes','sha256')) or type(metadata['status']) is not int or not 100<=metadata['status']<=599 or type(metadata['bodyBytes']) is not int or not 0<=metadata['bodyBytes']<=2*1024*1024 or not isinstance(metadata['sha256'],str) or not re.fullmatch('[0-9a-f]{64}',metadata['sha256']):raise ValueError('Invalid upstream response metadata')
        with self._lock:
            if not self._claimed or self._upstream is not None:raise RuntimeError('Response hold is not pending')
            self._upstream=dict(metadata);self._deadline=time.monotonic()+self.max_seconds;self.entered.set()
        while True:
            with self._lock:
                if self._cancelled or self._timedout:return False
                if self._released:return True
                remaining=self._deadline-time.monotonic()
                if remaining<=0:self._timedout=True;return False
            self._wake.wait(remaining)
    def release(self):
        with self._lock:
            if self._upstream is None or self._released or self._cancelled or self._timedout:raise RuntimeError('No received response to release')
            if time.monotonic()>=self._deadline:
                self._timedout=True;self._wake.set();raise RuntimeError('Response hold expired')
            self._released=True;self._wake.set()
    def cancel(self):
        with self._lock:
            if not (self._written or self._failed or self._timedout):self._cancelled=True;self._wake.set()
    def mark_written(self):
        with self._lock:self._written=True
    def mark_failed(self):
        with self._lock:self._failed=True
    @property
    def finished(self):
        with self._lock:return self._cancelled or self._timedout or self._written or self._failed
    def snapshot(self):
        with self._lock:return dict(method=self.method,route=self.route,maxSeconds=self.max_seconds,claimed=self._claimed,requestMarkerBound=self._marker is not None,
            upstream=dict(self._upstream) if self._upstream is not None else None,receivedUpstream=self._upstream is not None,
            released=self._released,cancelled=self._cancelled,timedOut=self._timedout,proxyWriteCompleted=self._written,proxyWriteFailed=self._failed,
            scope='Actual upstream reply metadata; proxy write completion is not client acceptance')
