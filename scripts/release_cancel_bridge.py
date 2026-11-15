"""Bounded native event ordering; replies carry no credentials or arbitrary commands."""
import re

MODES=('back','switch','logout-off','home-locked')

class CancelBridge:
    def __init__(self,case,mode):
        if not isinstance(case,str) or not re.fullmatch('[0-9a-f]{32}',case) or mode not in MODES:raise ValueError('Invalid cancellation case')
        self.case,self.mode=case,mode;self.sequence=0;self.is_armed=False;self.is_held=False;self.complete=False
        self.route='/v1/sync/snapshot' if mode=='logout-off' else '/v1/account/keys'
        self.history=[];self._held_metadata=None
    def _reply(self,event,sequence):return dict(version=1,caseId=self.case,mode=self.mode,sequence=sequence,event=event)
    def accept(self,event):
        if not isinstance(event,dict) or set(event)!=set(('version','caseId','mode','sequence','event')):raise ValueError('Invalid cancellation event schema')
        sequence=event['sequence']
        if event['version']!=1 or type(event['version']) is not int or event['caseId']!=self.case or event['mode']!=self.mode or type(sequence) is not int or sequence!=self.sequence+1 or sequence not in (1,2):raise ValueError('Cancellation event identity/order mismatch')
        if event['event']!=('ready' if sequence==1 else 'acted') or (sequence==2 and not self.is_held):raise ValueError('Cancellation action precedes actual upstream hold')
        self.sequence=sequence;self.history.append(event['event'])
    def armed(self):
        if self.sequence!=1 or self.is_armed:raise ValueError('Cancellation gate cannot be armed')
        self.is_armed=True;self.history.append('armed');return self._reply('armed',1)
    def held(self,snapshot):
        if not self.is_armed or self.is_held or self.sequence!=1:raise ValueError('Cancellation gate not pending')
        if not isinstance(snapshot,dict) or snapshot.get('method')!='GET' or snapshot.get('route')!=self.route or snapshot.get('receivedUpstream') is not True or any(snapshot.get(k) is not False for k in ('released','cancelled','timedOut','proxyWriteCompleted')):raise ValueError('Actual held response not observed')
        upstream=snapshot.get('upstream',{})
        if type(upstream.get('status')) is not int or upstream['status']!=200 or type(upstream.get('bodyBytes')) is not int or not 0<upstream['bodyBytes']<=2*1024*1024 or not isinstance(upstream.get('sha256'),str) or not re.fullmatch('[0-9a-f]{64}',upstream['sha256']):raise ValueError('Held upstream metadata rejected')
        self._held_metadata=dict(upstream);self.is_held=True;self.history.append('held');return self._reply('held',1)
    def released(self,snapshot):
        if self.sequence!=2 or not self.is_held or self.complete or snapshot.get('method')!='GET' or snapshot.get('route')!=self.route or snapshot.get('receivedUpstream') is not True or snapshot.get('upstream')!=self._held_metadata or snapshot.get('released') is not True or snapshot.get('cancelled') is not False or snapshot.get('timedOut') is not False:raise ValueError('No native action followed by actual release')
        self.complete=True;self.history.append('released');return self._reply('released',2)
