import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location('dependency_policy', Path(__file__).resolve().parents[1]/'check-dependencies.py')
policy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(policy)


class DependencyPolicyTests(unittest.TestCase):
    def fixture(self, root):
        for mode in ('enabled', 'disabled'):
            d=root/'gradle/locks'/mode;d.mkdir(parents=True)
            for name in policy.MODULES:
                (d/(name+'.lockfile')).write_text('example:library:1.0=runtimeClasspath\nempty=\n',encoding='utf-8')
        self.sha='a'*64
        self.xml='''<verification-metadata xmlns="https://schema.gradle.org/dependency-verification">
<configuration><verify-metadata>true</verify-metadata><verify-signatures>false</verify-signatures></configuration>
<components><component group="example" name="library" version="1.0"><artifact name="library-1.0.jar"><sha256 value="'''+self.sha+'''"/></artifact></component></components></verification-metadata>'''
        self.path=root/'gradle/verification-metadata.xml';self.path.write_text(self.xml,encoding='utf-8')
        (root/'third-party').mkdir();(root/'third-party/catalog.json').write_text(json.dumps({'components':{'example:library:1.0':{'sha256':self.sha}}}),encoding='utf-8')
        inv=root/'inventory.json';inv.write_text(json.dumps({'runtime':[{'coordinate':'example:library:1.0','file':r'C:\cache\library-1.0.jar','sha256':self.sha}]}),encoding='utf-8')
        return inv

    def test_both_variants_and_windows_runtime_name_match_reviewed_hash(self):
        with tempfile.TemporaryDirectory() as t:
            r=Path(t);inv=self.fixture(r);x=policy.inspect(r,inv)
            self.assertTrue(x['passed'],x['issues']);self.assertEqual(len(x['locks']),40);self.assertEqual(x['reviewedRuntimeArtifactsMatched'],1)

    def test_weak_disabled_and_bypass_policies_are_rejected(self):
        with tempfile.TemporaryDirectory() as t:
            r=Path(t);self.fixture(r)
            for text in [self.xml.replace('<verify-metadata>true','<verify-metadata>false'),self.xml.replace('<verify-signatures>false','<verify-signatures>true'),self.xml.replace('<sha256','<sha1'),self.xml.replace('</configuration>','<trusted-artifacts><trust group=".*" regex="true"/></trusted-artifacts></configuration>'),self.xml.replace('</configuration>','</configuration><configuration><verify-metadata>false</verify-metadata></configuration>')]:
                with self.subTest(text=text[:30]):
                    self.path.write_text(text,encoding='utf-8');self.assertFalse(policy.inspect(r)['passed'])

    def test_missing_variant_lock_is_rejected(self):
        with tempfile.TemporaryDirectory() as t:
            r=Path(t);self.fixture(r);(r/'gradle/locks/disabled/app.lockfile').unlink()
            self.assertFalse(policy.inspect(r)['passed'])

    def test_binary_hash_cannot_silently_diverge_from_prior_review(self):
        with tempfile.TemporaryDirectory() as t:
            r=Path(t);inv=self.fixture(r);self.path.write_text(self.xml.replace(self.sha,'b'*64),encoding='utf-8')
            result=policy.inspect(r,inv)
            self.assertFalse(result['passed']);self.assertEqual(result['reviewedRuntimeArtifactsMatched'],0)

    def test_alternative_checksum_trust_and_duplicate_artifacts_are_rejected(self):
        with tempfile.TemporaryDirectory() as t:
            r=Path(t);self.fixture(r)
            for text in [self.xml.replace('/></artifact>','><also-trust value="'+'b'*64+'"/></sha256></artifact>'),self.xml.replace('</component>','<artifact name="library-1.0.jar"><sha256 value="'+self.sha+'"/></artifact></component>')]:
                self.path.write_text(text,encoding='utf-8');self.assertFalse(policy.inspect(r)['passed'])

    def test_changing_or_malformed_lock_is_rejected(self):
        with tempfile.TemporaryDirectory() as t:
            r=Path(t);self.fixture(r);p=r/'gradle/locks/enabled/app.lockfile'
            for value in ['example:library:1.+','example:library:1-SNAPSHOT','not-a-coordinate']:
                p.write_text(value+'=runtimeClasspath\nempty=\n',encoding='utf-8');self.assertFalse(policy.inspect(r)['passed'])

    def test_checksum_entry_cannot_name_a_path(self):
        with tempfile.TemporaryDirectory() as t:
            r=Path(t);self.fixture(r);self.path.write_text(self.xml.replace('name="library-1.0.jar"','name="../library-1.0.jar"'),encoding='utf-8')
            self.assertFalse(policy.inspect(r)['passed'])
