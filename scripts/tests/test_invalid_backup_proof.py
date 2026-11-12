import copy
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from invalid_backup_proof import KINDS, verify_invalid_backup_proof


class InvalidBackupProofTests(unittest.TestCase):
    def fixture(self):
        p = dict(proofVersion=1, appLock=False, cases=[])
        for k in ('passed', 'publicFixtureFreshReset', 'validControlRestored',
                  'existingEntryPreserved', 'fixtureDocumentsRemoved'):
            p[k] = True
        for kind in sorted(KINDS):
            row = dict(kind=kind, sha256='a' * 64)
            row['versionOnlyMutationVerified'] = kind == 'unknown-document'
            for k in ('systemPicker', 'errorVisible', 'noRestoreAction', 'ciphertextUnchanged',
                      'canonicalUnchanged', 'passwordCleared', 'returnedHome'):
                row[k] = True
            p['cases'].append(row)
        return p

    def test_complete_bounded_flow(self):
        self.assertTrue(verify_invalid_backup_proof(self.fixture()))

    def test_generic_failure_or_always_reject_cannot_count(self):
        for k in ('validControlRestored', 'existingEntryPreserved', 'fixtureDocumentsRemoved'):
            p = self.fixture(); p[k] = False
            self.assertFalse(verify_invalid_backup_proof(p))
        self.assertFalse(verify_invalid_backup_proof(dict(p, proofVersion=True)))

    def test_missing_or_duplicate_invalid_case_is_rejected(self):
        p = self.fixture(); p['cases'].pop()
        self.assertFalse(verify_invalid_backup_proof(p))
        p['cases'].append(copy.deepcopy(p['cases'][0]))
        self.assertFalse(verify_invalid_backup_proof(p))

    def test_partial_ui_without_unchanged_store_or_return_is_rejected(self):
        for k in ('systemPicker', 'errorVisible', 'noRestoreAction', 'ciphertextUnchanged',
                  'canonicalUnchanged', 'passwordCleared', 'returnedHome'):
            p = self.fixture(); del p['cases'][0][k]
            self.assertFalse(verify_invalid_backup_proof(p))

    def test_structurally_invalid_document_cannot_prove_version_rejection(self):
        p = self.fixture()
        row = next(r for r in p['cases'] if r['kind'] == 'unknown-document')
        del row['versionOnlyMutationVerified']
        self.assertFalse(verify_invalid_backup_proof(p))
