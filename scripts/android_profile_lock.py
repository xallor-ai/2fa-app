"""Metadata proof checks only; a public response and real Android/storage tests remain required."""


def remove_profile_fixture(run,text):
    # Remove only the plaintext input and upload temporary published by this driver.
    run('shell','-T','run-as','com.xallor.app.debug','rm','-f','files/account-http-input.json','files/account-http-input.json.upload')
    listing=text('shell','-T','run-as','com.xallor.app.debug','ls','-1a','files').splitlines()
    if 'account-http-input.json' in listing or 'account-http-input.json.upload' in listing:raise ValueError('Owned plaintext fixture input still present')


def verify_profile_lock(r):
    if not isinstance(r,dict) or r.get('passed') is not True or r.get('phase')!='complete' or type(r.get('proofVersion')) is not int or r['proofVersion']!=1:raise ValueError('Profile lock proof incomplete')
    for flag in ['headPrepared','clientSecuritySettingsPreserved','oldWriterClosed','oldTaskCancelledAtLock','oldTaskCompleted','cipherUnchangedAfterLateWork','freshBindingVerified','cloudSeparatedBindingsVerified','clientRestored','publicPoolReleasedOffMain']:
        if r.get(flag) is not True:raise ValueError('Profile lock verification flag missing')
    names=['pid','uid','systemPins','publicRequests','responseAt','applyBlockedAt','lockedAt','oldTaskCompletedObservedAt']
    if any(type(r.get(n)) is not int or r[n]<0 for n in names) or r['pid']==0 or r['uid']<10000 or r['systemPins']<2 or r['publicRequests']!=2:raise ValueError('Profile process/request observations invalid')
    if not r['responseAt']<=r['applyBlockedAt']<=r['lockedAt']<=r['oldTaskCompletedObservedAt']:raise ValueError('Profile lock timing invalid')
    frames=r.get('stack',[])
    for frame in ['com.xallor.profile.storage.ProfileStorage.apply','com.xallor.sync.SyncJournalStore.updateLocalIf','com.xallor.vault.EncryptedFileStore.withFileLock']:
        if frame not in frames:raise ValueError('Actual profile storage frame missing')
    replies=r.get('publicResponses')
    if not isinstance(replies,list) or len(replies)!=2:raise ValueError('Actual public responses missing')
    for n,row in enumerate(replies,1):
        if row.get('request')!=n or row.get('status')!=200 or row.get('tls') is not True or row.get('network') is not True or not isinstance(row.get('login'),str) or row['login'].lower()!='octocat' or row.get('kind')!='User' or not str(row.get('remoteId','')).isdigit() or int(row['remoteId'])<=0:raise ValueError('Public response not confirmed')
