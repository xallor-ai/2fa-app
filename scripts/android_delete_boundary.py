"""Metadata-only proof checks. They do not execute or attest an Android operation themselves."""
import re


def verify_held(ready, held):
    if held.get('uid')!=ready.get('uid') or type(held.get('pid')) is not int or held['pid']<=0 or held['pid']==ready.get('pid') or held.get('lockRelative')!='vault-state/state.bin.lock':
        raise ValueError('File gate identity/path mismatch')


def verify_result(r, case):
    if not isinstance(r,dict) or r.get('passed') is not True or r.get('phase')!='complete' or r.get('case')!=case or type(r.get('proofVersion')) is not int or r['proofVersion']!=1:
        raise ValueError('Deletion boundary proof incomplete')
    names=['pid','uid','systemPins','capturedJobs','generationBefore','generationAfter','baselineRevision','lockedAt','mutationJobsCompletedAt']
    if any(type(r.get(n)) is not int or r[n]<0 for n in names) or r['pid']<=0 or r['uid']<10000 or r['systemPins']<2 or r['capturedJobs']<1 or r['generationAfter']<=r['generationBefore']:
        raise ValueError('Deletion lifecycle proof invalid')
    for name in ['beforeCipher','finalCipher']:
        if not isinstance(r.get(name),str) or not re.fullmatch('[a-f0-9]{64}',r[name]):raise ValueError('Cipher identity missing')
    if case=='before-lock':
        fields=['blockedAt','gateExitedObservedAt']
        if any(type(r.get(n)) is not int for n in fields) or not (r['blockedAt']<=r['lockedAt']<=r['gateExitedObservedAt']<=r['mutationJobsCompletedAt']):raise ValueError('Precommit order invalid')
        frames=r.get('stack',[])
        if not isinstance(frames,list) or not all(any(isinstance(f,str) and f.endswith(required) for f in frames) for required in ['SyncJournalStore.updateLocal','EncryptedFileStore.withFileLock','FileChannelImpl.lock']):raise ValueError('Actual file-lock stack missing')
        if r['beforeCipher']!=r['finalCipher'] or r.get('postUnlockOutcome')!='original':raise ValueError('Rejected deletion changed original state')
    elif case=='after-lock':
        fields=['mainStarted','undoStarted','committedObservedAt','readCommittedAt','mainFinishedAt','localRevisionAtCommit']
        if any(type(r.get(n)) is not int or r[n]<0 for n in fields):raise ValueError('Commit observations missing')
        if not (r['mainStarted']<=r['undoStarted']<=r['committedObservedAt']<=r['readCommittedAt']<=r['lockedAt']<=r['mainFinishedAt']<=r['mutationJobsCompletedAt']) or r['mainFinishedAt']-r['mainStarted']>4000:raise ValueError('Postcommit order or complete Main observation budget invalid')
        if r.get('uiStillOldAtCommit') is not True or r['localRevisionAtCommit']!=r['baselineRevision']+1 or r.get('committedCipher')==r['beforeCipher'] or r.get('postUnlockOutcome')!='deleted':raise ValueError('Actual committed deletion not established')
        if not isinstance(r.get('committedCipher'),str) or not re.fullmatch('[a-f0-9]{64}',r['committedCipher']):raise ValueError('Committed cipher identity missing')
    else:raise ValueError('Unknown deletion case')
