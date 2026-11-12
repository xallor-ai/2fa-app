"""Check generated manifests, not source declarations, for QR sharing isolation."""
import argparse
import hashlib
import json
from pathlib import Path
import xml.etree.ElementTree as ET

A = '{http://schemas.android.com/apk/res/android}'
ROOT = Path(__file__).resolve().parents[1]


def audit(path, debug):
    root = ET.parse(path).getroot()
    package = 'com.xallor.app.debug' if debug else 'com.xallor.app'
    assert root.get('package') == package, 'Unexpected application variant'
    providers = root.findall('./application/provider')
    qr = [p for p in providers if p.get(A + 'name') == 'com.xallor.app.transfer.ExpiringQrProvider']
    assert len(qr) == 1, 'Exactly one QR provider required'
    assert qr[0].get(A + 'exported') == 'false', 'Production QR provider must not be exported'
    assert qr[0].get(A + 'grantUriPermissions') == 'true', 'Explicit temporary grants required'
    assert qr[0].get(A + 'authorities') == package + '.files'
    fixtures = [p for p in providers if p.get(A + 'name') == 'com.xallor.app.transfer.QrExpiryFixtureProvider']
    test_files = [p for p in providers if p.get(A + 'authorities') == package + '.test-fixtures']
    permission = package + '.permission.QR_EXPIRY_FIXTURE'
    permissions = [p for p in root.findall('permission') if p.get(A + 'name') == permission]
    if debug:
        assert len(fixtures) == len(test_files) == len(permissions) == 1
        assert fixtures[0].get(A + 'permission') == permission
        assert permissions[0].get(A + 'protectionLevel') == 'signature'
        assert test_files[0].get(A + 'exported') == 'false'
    else:
        assert not fixtures and not test_files and not permissions, 'Test fixtures leaked into release'
        manifest = ET.tostring(root, encoding='unicode')
        assert 'test-fixtures' not in manifest and 'qr-expiry-fixture' not in manifest and 'QR_EXPIRY_FIXTURE' not in manifest
    return {'variant': 'debug' if debug else 'release', 'path': str(path.relative_to(ROOT)),
            'sha256': hashlib.sha256(path.read_bytes()).hexdigest(), 'passed': True}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    reports = [audit(ROOT / f'app/build/intermediates/merged_manifest/{variant}/process{variant.title()}MainManifest/AndroidManifest.xml', variant == 'debug') for variant in ('debug', 'release')]
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps({'passed': True, 'scope': 'Generated manifests, not release APK verification', 'manifests': reports}, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(reports, indent=2))


if __name__ == '__main__': main()
