"""Real loopback SMTP/MIME receiver for isolated account acceptance only."""
from dataclasses import dataclass
import email,email.policy,email.utils,io,re,socketserver,threading,time
from cancellable_io import CancellationReader

@dataclass(frozen=True,repr=False)
class MailCode:
    email:str
    purpose:str
    code:str
    sequence:int
    def __repr__(self):return 'MailCode([REDACTED])'


class SmtpInbox:
    def __init__(self):
        self._condition=threading.Condition();self._messages=[];self._sequence=0;self._closed=False
        owner=self
        class Server(socketserver.ThreadingTCPServer):
            daemon_threads=True
            def __init__(self):self.workers=set();self.lock=threading.Lock();super().__init__(('127.0.0.1',0),Handler)
            def process_request(self,request,address):
                with self.lock:
                    if owner._closed:request.close();return
                    worker=threading.Thread(target=self.process_request_thread,args=(request,address),daemon=True)
                    self.workers.add(worker);worker.start()
            def process_request_thread(self,request,address):
                try:super().process_request_thread(request,address)
                finally:
                    with self.lock:self.workers.discard(threading.current_thread())
            def handle_error(self,request,address):pass
        class Handler(socketserver.BaseRequestHandler):
            def handle(self):
                self.request.settimeout(5);recipient=None
                reader=io.BufferedReader(CancellationReader(self.request.dup(),lambda:owner._closed))
                def reply(value):self.request.sendall(value.encode('ascii')+b'\r\n')
                try:
                    reply('220 xallor.test ESMTP')
                    while not owner._closed:
                        raw=reader.readline(8193)
                        if not raw:return
                        if len(raw)>8192:reply('500 line too long');return
                        line=raw.decode('ascii').rstrip('\r\n');command=line.split(' ',1)[0].upper()
                        if command in ('EHLO','HELO'):reply('250-xallor.test\r\n250 8BITMIME')
                        elif command=='MAIL' and line.upper().startswith('MAIL FROM:'):recipient=None;reply('250 sender accepted')
                        elif command=='RCPT':
                            match=re.fullmatch(r'RCPT TO:<([^<>\r\n ]+)>',line,re.IGNORECASE)
                            if recipient is not None or match is None:reply('550 one recipient required')
                            else:recipient=match[1].lower();reply('250 recipient accepted')
                        elif command=='DATA' and recipient is not None:
                            reply('354 end with dot');content=bytearray()
                            while True:
                                block=reader.readline(8193)
                                if not block or len(block)>8192:return
                                if block in (b'.\r\n',b'.\n'):break
                                if block.startswith(b'..'):block=block[1:]
                                content.extend(block)
                                if len(content)>16384:reply('552 message too large');return
                            accepted=owner._accept(recipient,bytes(content));content.clear();recipient=None
                            reply('250 message accepted' if accepted else '554 invalid fixture message')
                        elif command=='RSET':recipient=None;reply('250 reset')
                        elif command=='NOOP':reply('250 ok')
                        elif command=='QUIT':reply('221 bye');return
                        else:reply('502 unsupported command')
                except (OSError,ValueError):return
                finally:reader.close()
        self._server=Server();self.port=self._server.server_address[1]
        self._thread=threading.Thread(target=lambda:self._server.serve_forever(poll_interval=.1),daemon=True);self._thread.start()
    @property
    def sequence(self):
        with self._condition:return self._sequence
    def _accept(self,recipient,data):
        try:
            message=email.message_from_bytes(data,policy=email.policy.default)
            if email.utils.parseaddr(message.get('To',''))[1].lower()!=recipient:return False
            body=message.get_body(preferencelist=('plain',))
            if body is None:return False
            text=body.get_content().replace('\r\n','\n')
            found=re.findall(r'^Your Xallor (register|login) code: ([0-9]{6})$',text,re.MULTILINE)
            if len(found)!=1:return False
            purpose,code=found[0]
            with self._condition:
                if self._closed or len(self._messages)>=32:return False
                self._sequence+=1;self._messages.append(MailCode(recipient,purpose.upper(),code,self._sequence));self._condition.notify_all()
            return True
        except (ValueError,TypeError,UnicodeError):return False
    def receive(self,email,purpose,after_sequence=0,timeout=10):
        if purpose not in ('REGISTER','LOGIN') or after_sequence<0:raise ValueError('Invalid code request')
        deadline=time.monotonic()+timeout
        with self._condition:
            while True:
                for index,item in enumerate(self._messages):
                    if item.email==email.lower() and item.purpose==purpose and item.sequence>after_sequence:return self._messages.pop(index)
                if self._closed:raise RuntimeError('SMTP fixture closed')
                remaining=deadline-time.monotonic()
                if remaining<=0:raise TimeoutError('No matching fixture message')
                self._condition.wait(remaining)
    def close(self):
        with self._condition:
            if self._closed:return
            self._closed=True;self._messages.clear();self._condition.notify_all()
        self._server.shutdown()
        with self._server.lock:workers=list(self._server.workers)
        deadline=time.monotonic()+5
        for worker in workers:worker.join(timeout=max(0,deadline-time.monotonic()))
        self._server.server_close();self._thread.join(timeout=5)
        if self._thread.is_alive() or any(w.is_alive() for w in workers):raise RuntimeError('SMTP fixture did not stop')
