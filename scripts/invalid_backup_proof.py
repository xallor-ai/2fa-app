"""Acceptance of the bounded real SAF invalid-backup UI flow, not general recovery."""
import re

KINDS = {'tampered-tag', 'truncated', 'unknown-envelope', 'unknown-document'}


def verify_invalid_backup_proof(p):
    if not isinstance(p, dict) or type(p.get('proofVersion')) is not int or p['proofVersion'] != 1:
        return False
    if p.get('appLock') is not False or any(p.get(k) is not True for k in (
            'passed', 'publicFixtureFreshReset', 'validControlRestored',
            'existingEntryPreserved', 'fixtureDocumentsRemoved')):
        return False
    rows = p.get('cases')
    if not isinstance(rows, list) or len(rows) != 4 or any(not isinstance(r, dict) for r in rows):
        return False
    if {r.get('kind') for r in rows if isinstance(r.get('kind'), str)} != KINDS:
        return False
    for r in rows:
        if r.get('kind') == 'unknown-document' and r.get('versionOnlyMutationVerified') is not True:
            return False
        if not isinstance(r.get('sha256'), str) or not re.fullmatch('[a-f0-9]{64}', r['sha256']):
            return False
        if any(r.get(k) is not True for k in ('systemPicker', 'errorVisible', 'noRestoreAction',
                'ciphertextUnchanged', 'canonicalUnchanged', 'passwordCleared', 'returnedHome')):
            return False
    return True
