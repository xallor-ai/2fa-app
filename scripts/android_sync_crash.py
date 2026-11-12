"""Read-only observations and strict witnesses for Android upload process death."""
from contextlib import closing
import json
from pathlib import Path
import sqlite3


def receipt_state(database,scope,operation):
    database=Path(database).resolve()
    with closing(sqlite3.connect(database.as_uri()+'?mode=ro',uri=True,timeout=10)) as db:
        db.execute('PRAGMA query_only=ON');db.execute('BEGIN')
        account=db.execute('SELECT vault_id FROM accounts WHERE id=?',(scope['accountId'],)).fetchone()
        assert account and account[0]==scope['vaultId'],'Receipt observer scope mismatch'
        rows=db.execute('SELECT operation_id,reply FROM sync_receipts WHERE account_id=? AND operation_id=?',
                        (scope['accountId'],operation)).fetchall()
        count=db.execute('SELECT count(*) FROM sync_receipts WHERE account_id=?',(scope['accountId'],)).fetchone()[0]
    assert len(rows)==1,'Committed operation must have exactly one stored receipt'
    reply=json.loads(rows[0][1])
    assert reply['operationId']==operation and reply['head']['scope']==scope
    return dict(operationId=operation,head=reply['head'],receiptCount=count)


def validate_cut(pending,upload,gate,cloud,receipt):
    assert pending['journal']['pending'] and not pending['journal']['caughtUp']
    assert pending['pid']==upload['pid']
    assert gate['target']=='write' and gate['prepared'] and not gate['released'] and not gate['completed']
    assert not gate['timedOut'] and not gate['downstreamWritten'] and gate['upstreamStatus']==200
    assert 0<=gate['preparedAgeMillis']<12000
    assert gate['operationId']==upload['operationId']==receipt['operationId']
    assert gate['requestSha256']==upload['requestSha256']
    expected=dict(upload['expected']);expected['revision']+=1
    assert pending['journal']['baseline']==upload['expected']
    assert cloud['scope']==pending['journal']['scope']==gate['head']['scope']==receipt['head']['scope']
    assert cloud['version']==gate['head']['version']==receipt['head']['version']==expected
    assert cloud['ciphertextPresent'] and cloud['enabled'] and not cloud['requiresConfirmation']


def operation_writes(upload,audit):
    writes=[e for e in audit['events'] if e['method']=='PUT' and e['path']=='/v1/sync/snapshot'
            and e.get('operationId')==upload['operationId']]
    assert all(e['status']==200 and e.get('requestSha256')==upload['requestSha256'] for e in writes)
    return writes


def validate_before_restart(upload,audit):
    writes=operation_writes(upload,audit)
    assert len(writes)==1,'Only the original process upload is allowed before restart'
    assert writes[0]['sequence']<=audit['lastSequence']
    return audit['lastSequence']


def validate_replay(upload,audit,before_restart):
    writes=operation_writes(upload,audit)
    assert len(writes)==2,'Require original request and one real process-restart replay'
    assert writes[0]['sequence']<=before_restart<writes[1]['sequence']<=audit['lastSequence'], 'Replay must follow the actual new-process launch boundary'
    return writes
