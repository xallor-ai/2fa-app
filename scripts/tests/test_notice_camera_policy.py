"""Exercise the curator's license policy without running its filesystem workflow."""
import ast
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[2]


def reviewed_policy(coordinate, declared, embedded=()):
    tree = ast.parse((ROOT / 'scripts/prepare-third-party.py').read_text(encoding='utf-8'))
    loop = next(node for node in tree.body if isinstance(node, ast.For)
                and isinstance(node.target, ast.Tuple)
                and [item.id for item in node.target.elts] == ['coordinate', 'artifact'])
    # Only the existing license-selection branches execute. The maintainer
    # command's inventory reads, downloads, subprocess and output writes do not.
    selection = next(node for node in loop.body if isinstance(node, ast.If)
                     and "org.bouncycastle" in ast.unparse(node.test))
    camera = next(node for node in loop.body if isinstance(node, ast.If)
                  and 'androidx.camera:camera-core:' in ast.unparse(node.test))
    group, name, _ = coordinate.split(':')
    values = dict(coordinate=coordinate, group=group, name=name, declared=declared,
                  embedded=list(embedded), apache='reviewed-apache', libyuv='reviewed-libyuv')
    append_embedded = next(node for node in loop.body if isinstance(node, ast.AugAssign)
                           and isinstance(node.target, ast.Name) and node.target.id == 'docs'
                           and isinstance(node.value, ast.Name) and node.value.id == 'embedded')
    policy = ast.Module(body=[selection, camera, append_embedded], type_ignores=[])
    exec(compile(ast.fix_missing_locations(policy), '<curator-license-policy>', 'exec'), values)
    return values['license_name'], values['docs']


class CameraNoticePolicyTest(unittest.TestCase):
    def test_reviewed_camera_retains_libyuv_bsd_attribution(self):
        license_name, documents = reviewed_policy(
            'androidx.camera:camera-core:1.6.2',
            ['The Apache Software License, Version 2.0', 'BSD-3-Clause'])
        self.assertEqual('Apache-2.0 AND BSD-3-Clause', license_name)
        self.assertEqual(['reviewed-apache', 'reviewed-libyuv'], documents)

    def test_unreviewed_camera_version_with_extra_license_is_rejected(self):
        with self.assertRaisesRegex(AssertionError, 'Review additional declared licenses'):
            reviewed_policy('androidx.camera:camera-core:1.6.3',
                            ['The Apache Software License, Version 2.0', 'BSD-3-Clause'])

    def test_unreviewed_component_with_extra_license_is_rejected(self):
        with self.assertRaisesRegex(AssertionError, 'Review additional declared licenses'):
            reviewed_policy('example:unreviewed:1.0', ['Apache-2.0', 'MIT'])

    def test_ordinary_apache_component_keeps_only_its_own_notice(self):
        self.assertEqual(('Apache-2.0', ['reviewed-apache']), reviewed_policy(
            'androidx.camera:camera-camera2:1.6.2', ['Apache-2.0']))

    def test_reviewed_parent_and_legacy_poms_supply_exact_apache_coordinates(self):
        for coordinate in ('com.google.guava:failureaccess:1.0.2',
                           'com.google.guava:guava:33.3.1-android',
                           'com.google.guava:listenablefuture:9999.0-empty-to-avoid-conflict-with-guava',
                           'javax.inject:javax.inject:1'):
            with self.subTest(coordinate=coordinate):
                self.assertEqual(('Apache-2.0', ['reviewed-apache']),
                                 reviewed_policy(coordinate, []))

    def test_unknown_guava_version_without_declared_license_is_rejected(self):
        with self.assertRaises(AssertionError):
            reviewed_policy('com.google.guava:failureaccess:1.0.3', [])

    def test_checker_qual_retains_actual_reviewed_mit_document(self):
        document = {'id': 'e90eaa08dea089df10f2bf7f9dba63a5f6237c01562c4741e2e86773e78582d5'}
        self.assertEqual(('MIT', [document]), reviewed_policy(
            'org.checkerframework:checker-qual:3.43.0', ['The MIT License'], [document]))

    def test_checker_qual_rejects_unknown_version_or_changed_license_document(self):
        for coordinate, declared, documents in (
                ('org.checkerframework:checker-qual:3.44.0', ['The MIT License'], []),
                ('org.checkerframework:checker-qual:3.43.0', ['The MIT License'], []),
                ('org.checkerframework:checker-qual:3.43.0', ['The MIT License'], [{'id': '0' * 64}]),
                ('org.checkerframework:checker-qual:3.43.0', ['GPL-2.0'], [])):
            with self.subTest(coordinate=coordinate, declared=declared, documents=documents):
                with self.assertRaises(AssertionError):
                    reviewed_policy(coordinate, declared, documents)


if __name__ == '__main__':
    unittest.main()
