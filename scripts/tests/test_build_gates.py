"""Negative packaging/bootstrap boundaries; real APK/device results are separate."""
import copy
import hashlib
import importlib.util
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile


def load(name):
    path = Path(__file__).resolve().parents[1]/(name+'.py')
    spec = importlib.util.spec_from_file_location(name.replace('-', '_'), path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


bootstrap = load('bootstrap-tools')
audit = load('audit-release-apk')


class BuildGatesTest(unittest.TestCase):
    def test_archive_cannot_escape_tool_directory_or_write_verified_marker(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            with zipfile.ZipFile(root/'fixture.zip', 'w') as archive:
                archive.writestr('../outside.txt', 'must not be extracted')
            digest = hashlib.sha256((root/'fixture.zip').read_bytes()).hexdigest()
            with patch.object(bootstrap, 'TOOLS', root):
                with self.assertRaisesRegex(RuntimeError, 'escaped'):
                    bootstrap.install('fixture', 'https://example.invalid/fixture', digest, 'sha256', 'installed')
            self.assertFalse((root/'outside.txt').exists())
            self.assertFalse((root/'installed/.verified').exists())

    def test_old_install_marker_cannot_claim_new_archive_is_installed(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            with zipfile.ZipFile(root/'fixture.zip', 'w') as archive:
                archive.writestr('tool.txt', 'new version')
            target = root/'installed'; target.mkdir()
            (target/'.verified').write_text('old archive')
            (target/'tool.txt').write_text('old version')
            digest = hashlib.sha256((root/'fixture.zip').read_bytes()).hexdigest()
            with patch.object(bootstrap, 'TOOLS', root):
                with self.assertRaisesRegex(RuntimeError, 'marker differs'):
                    bootstrap.install('fixture', 'https://example.invalid/fixture', digest, 'sha256', 'installed')
            self.assertEqual('old version', (target/'tool.txt').read_text())

    def valid(self):
        return ET.fromstring('''<manifest package="com.xallor.app">
          <uses-sdk minSdkVersion="30" targetSdkVersion="36"/>
          <application allowBackup="false" usesCleartextTraffic="false">
            <provider name="qr" authorities="com.xallor.app.files" exported="false" grantUriPermissions="true"/>
            <provider name="startup" authorities="com.xallor.app.androidx-startup" exported="false"/>
            <activity name="main" exported="true"><intent-filter>
              <action name="android.intent.action.MAIN"/><category name="android.intent.category.LAUNCHER"/>
            </intent-filter></activity>
          </application></manifest>''')

    def test_release_gate_rejects_debug_backup_and_policy_override(self):
        root = self.valid()
        audit.inspect_manifest(root)
        for name, value in [('debuggable','true'), ('allowBackup','true'),
                            ('usesCleartextTraffic','true'), ('networkSecurityConfig','@0x1')]:
            with self.subTest(name=name):
                invalid = copy.deepcopy(root)
                invalid.find('application').set(name, value)
                with self.assertRaises(AssertionError): audit.inspect_manifest(invalid)

    def test_release_gate_rejects_fixture_or_unprotected_export(self):
        for provider in [dict(name='test', authorities='com.xallor.app.test-fixtures', exported='false'),
                         dict(name='unknown', authorities='other', exported='true'),
                         dict(name='weak', authorities='other', exported='true', permission='android.permission.INTERNET')]:
            with self.subTest(provider=provider):
                root = self.valid()
                ET.SubElement(root.find('application'), 'provider', provider)
                with self.assertRaises(AssertionError): audit.inspect_manifest(root)

    def test_binary_manifest_parser_rejects_duplicate_attributes(self):
        with self.assertRaisesRegex(AssertionError, 'Duplicate'):
            audit.manifest_tree('E: manifest\n  A: package="one"\n  A: package="two"')


if __name__ == '__main__':
    unittest.main()
