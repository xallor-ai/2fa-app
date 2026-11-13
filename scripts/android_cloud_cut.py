"""Strict observations for app-only automatic sync and persisted cloud recovery."""

def validate_auth(record,method):
    assert method in ('password','email-recovery-key') and record['method']==method
    if method=='email-recovery-key':
        assert record['identityOnlyRejected'] is True and record['wrongRecoveryKeyRejected'] is True


def validate_selector_recovery(record,state):
    assert state in ('legacy','damaged','missing') and record['selectorState']==state
    assert record['readableLegacyVerified'] is (state!='legacy')
    assert record['readablePriorVerified'] is (state=='missing')


def validate_quiet(audit,after_sequence,disabled_or_unselected):
    events=audit['requests']
    assert audit['lastRequestSequence']>=after_sequence
    assert not events or events[0]['sequence']<=after_sequence+1,'Audit was truncated'
    following=[event for event in events if event['sequence']>after_sequence]
    if disabled_or_unselected:assert not following and audit['lastRequestSequence']==after_sequence,'Unexpected app sync while disabled or unselected'
    else:assert all((event['method'],event['path']) in {('GET','/v1/sync/head'),('GET','/v1/sync/snapshot'),('POST','/v1/sync/authorize')}
                    for event in following),'Unexpected cloud mutation before UI command'
    return following


def validate_final(before,after,cut):
    for key in ['scope','enabled','requiresConfirmation']:
        assert before[key]==after[key]
    expected=dict(before['version'])
    if cut=='after':expected['revision']+=1
    assert after['version']==expected
    if cut=='before':assert before['ciphertextSha256']==after['ciphertextSha256']
    else:assert after['ciphertextSha256']!=before['ciphertextSha256']
