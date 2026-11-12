"""Read-only SQLite/proxy observations for two real Android clear/rebuild actors.

No HTTP business mutation is exposed here. Minimal SQLite fixtures in unit tests
exercise this observer only, never substitute for the installed-device flow.
"""
from contextlib import closing
import hashlib
import json
from pathlib import Path
import sqlite3
import urllib.request


def cloud_state(database,scope):
    database=Path(database).resolve()
    with closing(sqlite3.connect(database.as_uri()+'?mode=ro',uri=True,timeout=10)) as db:
        db.execute('PRAGMA query_only=ON');db.execute('BEGIN')
        account=db.execute('SELECT vault_id FROM accounts WHERE id=?',(scope['accountId'],)).fetchone()
        assert account and account[0]==scope['vaultId'],'Cloud observer scope mismatch'
        row=db.execute('SELECT generation,epoch,revision,enabled,confirmation,ciphertext FROM sync_vaults WHERE account_id=?',(scope['accountId'],)).fetchone()
        assert row is not None
        families=db.execute('SELECT count(*) FROM families WHERE account_id=?',(scope['accountId'],)).fetchone()[0]
        bound=dict(db.execute('SELECT s.generation,count(*) FROM sync_families s JOIN families f ON s.family_id=f.id WHERE f.account_id=? GROUP BY s.generation',(scope['accountId'],)).fetchall())
        authorized=dict(db.execute('SELECT s.generation,count(*) FROM sync_authorizations s JOIN families f ON s.family_id=f.id WHERE f.account_id=? GROUP BY s.generation',(scope['accountId'],)).fetchall())
    return dict(scope=scope,version=dict(generation=row[0],epoch=row[1],revision=row[2]),enabled=bool(row[3]),
        requiresConfirmation=bool(row[4]),ciphertextPresent=row[5] is not None,
        ciphertextSha256=hashlib.sha256(row[5].encode()).hexdigest() if row[5] is not None else None,
        familyCount=families,boundFamiliesByGeneration=bound,authorizedFamiliesByGeneration=authorized)


def assert_same_vault(before,after):
    for key in ['scope','version','enabled','requiresConfirmation','ciphertextPresent','ciphertextSha256']:
        assert before[key]==after[key],f'Cloud changed before explicit confirmation: {key}'


def assert_old_session_denied(audit,after):
    events=audit['events']
    assert not events or events[0]['sequence']<=after+1,'Audit window was truncated'
    assert any(e['sequence']>after and e['method']=='POST' and e['path']=='/v1/sync/authorize'
               and e['status']==403 and e['error']=='sync_reauthentication_required' for e in events), 'Missing actual generation-bound rejection'


def run_cloud_reset(a,b,fixture,runtime,out,seed):
    scope=seed['journal']['scope'];database=runtime/'device-test.db'
    def observe(name):
        state=cloud_state(database,scope)
        (out/f'cloud-{name}.json').write_text(json.dumps(state,indent=2)+'\n',encoding='utf-8')
        return state
    def audit(name):
        req=urllib.request.Request(f'http://127.0.0.1:{fixture["controlPort"]}/sync-audit',
            headers={'Authorization':'Bearer '+fixture['controlToken']})
        with urllib.request.urlopen(req,timeout=10) as response:data=json.load(response)
        (out/f'audit-{name}.json').write_text(json.dumps(data,indent=2)+'\n',encoding='utf-8')
        return data
    initial=observe('initial');assert initial['enabled'] and initial['ciphertextPresent']
    assert initial['version']==seed['journal']['baseline']
    b.text('reverse','--remove',f'tcp:{fixture["heldHeadPort"]}')
    b.signal('offline-edit');offline=b.wait('offline');assert offline['syncStatus']=='error'
    a.signal('clear');cleared_ui=a.wait('cleared');cleared=observe('cleared')
    assert cleared['version']['generation']!=initial['version']['generation']
    assert cleared['version']['epoch']==initial['version']['epoch']+1 and cleared['version']['revision']==0
    assert not cleared['enabled'] and cleared['requiresConfirmation'] and not cleared['ciphertextPresent']
    assert not cleared['authorizedFamiliesByGeneration']
    assert cleared_ui['fields']==seed['fields']
    mark=audit('before-b-reconnect')['lastSequence']
    b.text('reverse',f'tcp:{fixture["heldHeadPort"]}',f'tcp:{fixture["heldHeadPort"]}')
    b.signal('reconnect');denied_b=b.wait('old-denied');assert denied_b['journal']['resetTarget']==cleared['version']
    assert_old_session_denied(audit('b-old-denied'),mark)
    assert_same_vault(cleared,observe('b-old-denied'))
    b.signal('reauth');reauth_b=b.wait('reauth-only');after_auth=observe('b-reauth-only')
    assert reauth_b['fields']==offline['fields'] and reauth_b['journal']['resetTarget']==cleared['version']
    assert after_auth['familyCount']>cleared['familyCount'] and not after_auth['authorizedFamiliesByGeneration']
    assert_same_vault(cleared,after_auth)
    b.signal('rebuild');rebuilt=b.wait('rebuilt');active=observe('rebuilt')
    assert active['version']['generation']==cleared['version']['generation'] and active['version']['epoch']==cleared['version']['epoch']
    assert active['version']['revision']>0 and active['enabled'] and not active['requiresConfirmation'] and active['ciphertextPresent']
    assert rebuilt['journal']['baseline']==active['version'] and rebuilt['journal']['caughtUp']
    mark=audit('before-a-stale')['lastSequence']
    a.signal('verify-stale');denied_a=a.wait('old-denied')
    assert denied_a['fields']==seed['fields'] and denied_a['journal']['resetTarget']==active['version']
    assert_old_session_denied(audit('a-old-denied'),mark)
    assert_same_vault(active,observe('a-old-denied'))
    a.signal('reauth');reauth_a=a.wait('reauth-only');a_auth=observe('a-reauth-only')
    assert reauth_a['fields']==seed['fields'] and reauth_a['journal']['resetTarget']==active['version']
    assert a_auth['familyCount']>after_auth['familyCount']
    assert a_auth['authorizedFamiliesByGeneration']==active['authorizedFamiliesByGeneration']
    assert_same_vault(active,a_auth)
    a.signal('rebuild');final_a=a.wait('final');merged=observe('final')
    assert final_a['journal']['baseline']==merged['version'] and merged['enabled'] and merged['ciphertextPresent']
    assert merged['version']['generation']==cleared['version']['generation'] and merged['version']['epoch']==cleared['version']['epoch']
    b.push('files/cloud-reset-target.json',json.dumps(merged['version']).encode())
    b.signal('finish');final_b=b.wait('final')
    assert final_a['rows']==final_b['rows'] and set(final_a['rows'])==set(seed['rows'])
    assert final_a['fields']==final_b['fields'] and final_a['journal']['baseline']==final_b['journal']['baseline']==merged['version']
    return final_a,final_b,dict(clearKeepsLocal=True,oldSessionsRejectedOnBoth=True,reauthenticationAloneDoesNotRecreate=True,
        explicitRecreationRequired=True,staleReplicaMergesAfterConfirmation=True,readOnlySqliteObserved=True,
        peerHttpMutation=False,clearEpoch=cleared['version']['epoch'],finalRevision=merged['version']['revision'])
