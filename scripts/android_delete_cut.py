"""Validate observed deletion cut metadata; no device execution or crypto attestation here."""
import re
import uuid
import base64
import hashlib


def integer(value):return type(value) is int and value>=0


def publish_challenge(run,text,remote,challenge):
    if not re.fullmatch(r'files/test-evidence/delete-cut-(before|after)-challenge[.]txt',remote) or str(uuid.UUID(challenge))!=challenge:raise ValueError('Challenge publication input invalid')
    temporary=remote+'.upload';data=challenge.encode('ascii')
    run('shell','-T',f"run-as com.xallor.app.debug sh -c 'base64 -d > {temporary}'",payload=base64.b64encode(data))
    if text('shell','-T','run-as','com.xallor.app.debug','sha256sum',temporary).split()[0]!=hashlib.sha256(data).hexdigest():raise ValueError('Challenge upload checksum mismatch')
    run('shell','-T','run-as','com.xallor.app.debug','mv',temporary,remote)
def file_map(value):
    if not isinstance(value,dict) or not 5<=len(value)<=64:raise ValueError('Journal inventory missing')
    for name,row in value.items():
        if not re.fullmatch(r'(?:state[.]bin(?:[.]lock)?|ready[.]bin(?:[.]lock)?|[.]state[.]bin-[A-Za-z0-9_.-]+[.]tmp|objects/[a-f0-9-]{36}[.]bin)',name):raise ValueError('Unexpected journal path')
        if not isinstance(row,dict) or not integer(row.get('bytes')) or not isinstance(row.get('sha256'),str) or not re.fullmatch('[a-f0-9]{64}',row['sha256']):raise ValueError('Invalid journal fingerprint')
        if not name.endswith('.lock') and not 58<=row['bytes']<=8*1024*1024+1024:raise ValueError('Encrypted file size invalid')
    if not {'state.bin','ready.bin','state.bin.lock','ready.bin.lock'}<=value.keys():raise ValueError('Journal roots missing')
    return value


def verify_witness(ready,w,cut,challenge):
    if cut not in ('before','after') or ready.get('cut')!=cut or w.get('cut')!=cut or w.get('passed') is not True or type(w.get('proofVersion')) is not int or w['proofVersion']!=1:raise ValueError('Wrong cut proof')
    if w.get('challenge')!=challenge or str(uuid.UUID(challenge))!=challenge:raise ValueError('Wrong fresh challenge')
    for name in ['pid','uid','baselineRevision']:
        if not integer(ready.get(name)) or w.get(name)!=ready[name]:raise ValueError('Producer identity changed')
    if ready['pid']<=0 or ready['uid']<10000 or ready['baselineRevision']<2:raise ValueError('Invalid producer identity')
    for name in ['id','survivorId']:
        value=ready.get(name)
        if not isinstance(value,str) or str(uuid.UUID(value))!=value:raise ValueError('Stable fixture identity missing')
    if ready['id']==ready['survivorId']:raise ValueError('Fixture identities collide')
    if w.get('id')!=ready.get('id') or w.get('survivorId')!=ready.get('survivorId') or w.get('heldActive') is not True or w.get('uiStillOld') is not True:raise ValueError('Wrong active operation')
    for name in ['heldSince','holdDeadline','observedAt']:
        if not integer(w.get(name)):raise ValueError('Cut clock missing')
    expected=30000 if cut=='before' else 12000
    if w['holdDeadline']-w['heldSince']!=expected or not w['heldSince']<=w['observedAt']<w['holdDeadline']-250:raise ValueError('Inactive cut lifetime')
    baseline=file_map(ready.get('files'));current=file_map(w.get('files'))
    if w.get('keyEnvelopeSha')!=ready.get('keyEnvelopeSha') or not isinstance(w.get('keyEnvelopeSha'),str) or not re.fullmatch('[a-f0-9]{64}',w['keyEnvelopeSha']):raise ValueError('Key wrapper changed')
    frames=w.get('frames',[])
    if not isinstance(frames,list):raise ValueError('Observed stack missing')
    removed=baseline.keys()-current.keys()
    if any(not name.startswith('objects/') for name in removed):raise ValueError('Non-object journal data removed')
    for name in baseline.keys()&current.keys():
        if name!='state.bin' and baseline[name]!=current[name]:raise ValueError('Immutable old object changed')
    added=current.keys()-baseline.keys();objects=sorted(name for name in added if name.startswith('objects/'))
    if not objects or sorted(w.get('newObjects',[]))!=objects:raise ValueError('No newly written encrypted object')
    if cut=='before':
        if baseline['state.bin']!=current['state.bin'] or w.get('monitorOnActualManifest') is not True:raise ValueError('Old index was already replaced')
        temps=[name for name in added if name.startswith('.state.bin-')]
        if len(temps)!=1 or w.get('temporary')!=temps[0] or set(added)!=set(objects+temps):raise ValueError('Staged encrypted manifest not observed')
        for frame in ['com.xallor.vault.EncryptedFileStore.replaceAtomically','com.xallor.sync.SyncJournalStore.updateLocal']:
            if frame not in frames:raise ValueError('Actual blocked pre-replace stack missing')
    else:
        if baseline['state.bin']==current['state.bin'] or set(added)!=set(objects) or any(name.startswith('.state.bin-') for name in current):raise ValueError('Committed index not observed')
        if 'com.xallor.app.DeleteCommitCutTest.holdUiForDeletionCut' not in frames or w.get('revisionAtCommit')!=ready['baselineRevision']+1:raise ValueError('Actual committed read/Main hold missing')
        for name in ['mainStarted','undoStarted','committedAt']:
            if not integer(w.get(name)):raise ValueError('Committed operation clock missing')
        if not w['mainStarted']<=w['undoStarted']<=w['committedAt']<=w['heldSince']:raise ValueError('Committed ordering invalid')


def verify_cut(w,cut):
    if cut.get('passed') is not True or cut.get('pid')!=w['pid'] or cut.get('gone') is not True:raise ValueError('Producer kill not confirmed')
    before=cut.get('before');after=cut.get('after')
    if not integer(before) or not integer(after) or not w['observedAt']-10<=before<=after or after+10>=w['holdDeadline'] or before>=w['holdDeadline']-250 or before+10-w['observedAt']>2500:raise ValueError('Kill missed the witnessed live boundary')


def cut_command(pid,deadline,observed):
    if not all(integer(v) for v in [pid,deadline,observed]) or pid==0:raise ValueError('Cut parameters invalid')
    # One shell-UID transaction avoids independent ADB round trips extending the cut.
    # /proc/uptime is centisecond resolution; native witnesses use elapsedRealtime.
    script='''set -eu
cut_uptime_ms() {
 read cut_value cut_unused < /proc/uptime
 cut_whole=${cut_value%.*}
 cut_fraction=${cut_value#*.}
 case "$cut_fraction" in [0-9][0-9]) ;; *) exit 31 ;; esac
 printf '%s' "$((cut_whole * 1000 + (1${cut_fraction} - 100) * 10))"
}
cut_before=$(cut_uptime_ms)
cut_pid=$(pidof com.xallor.app.debug)
[ "$cut_pid" = "__PID__" ]
[ "$cut_before" -ge $((__OBSERVED__ - 10)) ]
[ $((cut_before + 10 - __OBSERVED__)) -le 2500 ]
[ "$cut_before" -lt $((__DEADLINE__ - 250)) ]
am force-stop com.xallor.app.debug
cut_after=$(cut_uptime_ms)
cut_left=$(pidof com.xallor.app.debug || true)
[ -z "$cut_left" ]
[ $((cut_after + 10)) -lt __DEADLINE__ ]
printf '{"passed":true,"pid":__PID__,"gone":true,"before":%s,"after":%s}' "$cut_before" "$cut_after"
'''
    return script.replace('__PID__',str(pid)).replace('__DEADLINE__',str(deadline)).replace('__OBSERVED__',str(observed))
