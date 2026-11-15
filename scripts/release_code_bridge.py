"""Single-case code delivery from real SMTP to the independent UI driver."""
import re

class PendingCodeBroker:
    def __init__(self,case_id,email,inbox):
        if not re.fullmatch('[0-9a-f]{32}',case_id) or not email.endswith('.test'):raise ValueError('Invalid fixture identity')
        self.case_id,self.email,self.inbox=case_id,email.lower(),inbox
        self.sequence=0;self.mail_sequence=inbox.sequence;self.closed=False
    def deliver(self,request,timeout=10):
        if self.closed:raise RuntimeError('Code case already closed')
        if not isinstance(request,dict) or set(request)!=set(('caseId','sequence','email','purpose')):raise ValueError('Invalid bridge message')
        sequence=request['sequence']
        if request['caseId']!=self.case_id or request['email']!=self.email or request['purpose'] not in ('REGISTER','LOGIN') or type(sequence) is not int or sequence!=self.sequence+1:
            raise ValueError('Bridge identity or sequence mismatch')
        self.sequence=sequence
        try:item=self.inbox.receive(self.email,request['purpose'],after_sequence=self.mail_sequence,timeout=timeout)
        except BaseException:
            # SMTP does not carry the HTTP challenge ID. An uncertain timeout
            # must end this case rather than guessing which later code belongs to it.
            self.closed=True;raise
        self.mail_sequence=item.sequence
        return dict(version=1,caseId=self.case_id,sequence=sequence,email=self.email,purpose=request['purpose'],code=item.code)
