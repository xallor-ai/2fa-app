"""Export privacy guards; these fixtures do not replace actual UI diagnosis."""
from pathlib import Path
import json
import sys
import unittest
import base64
import tempfile
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from diagnostic_artifacts import permission_artifact,decode_artifact,verify_image


class DiagnosticArtifactsTest(unittest.TestCase):
    def test_bad_base64_or_png_never_persists_payload_even_when_legacy_window_contains_private_content(self):
        with tempfile.TemporaryDirectory() as folder:
            output=Path(folder);private=b'<node text="PRIVATE-CONTENT" content-desc="PRIVATE-URI"/>'
            encoded=b'!'+base64.b64encode(private)
            with self.assertRaises(ValueError):decode_artifact('permission-missing.xml',encoded,output)
            with self.assertRaises(ValueError):verify_image('fixture.png',private,output)
            for path in output.iterdir():
                data=path.read_bytes();self.assertNotIn(private,data);self.assertNotIn(base64.b64encode(private),data)
                self.assertNotIn(b'PRIVATE',data);self.assertFalse(json.loads(data)['rawContentSaved'])
            self.assertEqual(private,decode_artifact('fixture',base64.b64encode(private),output))

    def test_window_contents_removed_before_export_structure_retained(self):
        raw=b'<hierarchy rotation="0"><node package="com.android.permissioncontroller" resource-id="p:id/permission_deny_button" text="PRIVATE" content-desc="PRIVATE-URI" hint="PRIVATE-HINT" clickable="true"><node>PRIVATE-TEXT</node></node></hierarchy>'
        result=permission_artifact('permission-missing.xml',raw)
        self.assertNotIn(b'PRIVATE',result);self.assertIn(b'permission_deny_button',result)
        self.assertIn(b'clickable="true"',result);self.assertIn(b'rotation="0"',result)

    def test_non_fixture_package_and_unknown_json_fields_are_not_exported(self):
        raw=json.dumps(dict(requestedButton='permission_deny_button',api=30,currentPackage='private.application',cameraGranted=False,unexpected='PRIVATE')).encode()
        result=json.loads(permission_artifact('permission-missing.json',raw))
        self.assertEqual('other',result['currentPackage']);self.assertNotIn('unexpected',result)
        self.assertFalse(result['cameraGranted'])

    def test_malformed_xml_fails_closed_and_unrelated_artifact_is_unchanged(self):
        with self.assertRaises(Exception):permission_artifact('permission-missing.xml',b'not xml')
        data=b'fixture';self.assertEqual(data,permission_artifact('unrelated.json',data))
