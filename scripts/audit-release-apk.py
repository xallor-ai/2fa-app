"""Audit the binary manifest and packaged resources of an actual release APK.

This is a packaging gate. It does not prove runtime behavior, TLS, signing
ownership, or production readiness. aapt2 must come from the installed SDK.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET
import zipfile


def manifest_tree(text):
    stack = []
    root = None
    for line in text.splitlines():
        element = re.fullmatch(r'(\s*)E: ([\w.-]+)(?: \(.*\))?', line)
        if element:
            depth = len(element[1])
            while stack and stack[-1][0] >= depth:
                stack.pop()
            node = ET.Element(element[2])
            if stack:
                stack[-1][1].append(node)
            else:
                assert root is None, 'Multiple manifest roots'
                root = node
            stack.append((depth, node))
        elif line.lstrip().startswith('A: '):
            match = re.fullmatch(r'\s*A: ([^=]+)=(.*)', line)
            assert match and stack, 'Unrecognized manifest attribute'
            name = re.sub(r'\(0x[0-9a-f]+\)$', '', match[1]).rsplit(':', 1)[-1]
            assert name not in stack[-1][1].attrib, 'Duplicate manifest attribute'
            value = match[2]
            if value.startswith('"'):
                value = json.JSONDecoder().raw_decode(value)[0]
            stack[-1][1].set(name, value)
    assert root is not None and root.tag == 'manifest', 'Missing binary manifest'
    return root


def inspect_manifest(root):
    assert root.get('package') == 'com.xallor.app', 'Expected production application ID'
    assert not root.findall('instrumentation'), 'Instrumentation must not ship in the app'
    apps = root.findall('application')
    assert len(apps) == 1
    app = apps[0]
    assert app.get('debuggable', 'false') == 'false', 'Debuggable release'
    assert app.get('testOnly', 'false') == 'false', 'Test-only release'
    assert app.get('allowBackup') == 'false', 'Automatic app backup must be disabled'
    assert app.get('usesCleartextTraffic') == 'false', 'Cleartext traffic must be disabled'
    assert app.get('networkSecurityConfig') is None, 'Review any release network policy override'
    sdk = root.find('uses-sdk')
    assert sdk is not None and sdk.get('minSdkVersion') == '30' and sdk.get('targetSdkVersion') == '36'
    text = ET.tostring(root, encoding='unicode')
    for forbidden in ('test-fixtures', 'qr-expiry-fixture', 'QR_EXPIRY_FIXTURE', 'com.xallor.app.debug'):
        assert forbidden not in text, f'Debug fixture in release: {forbidden}'
    providers = app.findall('provider')
    qr = [p for p in providers if p.get('authorities') == 'com.xallor.app.files']
    assert len(qr) == 1 and qr[0].get('exported') == 'false' and qr[0].get('grantUriPermissions') == 'true'
    startup = [p for p in providers if p.get('authorities') == 'com.xallor.app.androidx-startup']
    assert len(startup) == 1 and startup[0].get('exported') == 'false'
    launchers = [a for a in app.findall('activity') if any(
        f.find("action[@name='android.intent.action.MAIN']") is not None and
        f.find("category[@name='android.intent.category.LAUNCHER']") is not None
        for f in a.findall('intent-filter'))]
    assert len(launchers) == 1 and launchers[0].get('exported') == 'true'
    exported = []
    for component in app:
        if component.tag in ('activity', 'activity-alias', 'service', 'receiver', 'provider') and component.get('exported') == 'true':
            # A nonempty permission is not sufficient: a normal/custom permission
            # may still admit every app. New exported components require review.
            assert component is launchers[0] or (
                component.tag == 'receiver' and
                component.get('name') == 'androidx.profileinstaller.ProfileInstallReceiver' and
                component.get('permission') == 'android.permission.DUMP'
            ), 'Unreviewed additional exported component'
            exported.append(dict(kind=component.tag, name=component.get('name'), permission=component.get('permission')))
    return dict(minSdk=30, targetSdk=36, debuggable=False, allowBackup=False,
                cleartextPermitted=False, qrProvider=qr[0].get('name'), exportedComponents=exported)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apk', type=Path, required=True)
    parser.add_argument('--aapt2', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    report = dict(passed=False, scope='Actual APK binary manifest/resources only; no runtime or signing claim')
    try:
        report['apkSha256'] = hashlib.sha256(args.apk.read_bytes()).hexdigest()
        report['aapt2Sha256'] = hashlib.sha256(args.aapt2.read_bytes()).hexdigest()
        text = subprocess.run([str(args.aapt2.resolve()), 'dump', 'xmltree', '--file',
                               'AndroidManifest.xml', str(args.apk.resolve())],
                              check=True, capture_output=True, text=True, encoding='utf-8', timeout=60).stdout
        args.output.with_suffix('.manifest.txt').write_text(text, encoding='utf-8')
        report.update(inspect_manifest(manifest_tree(text)))
        with zipfile.ZipFile(args.apk) as archive:
            names = archive.namelist()
            for name in names:
                assert not any(v in name for v in ('debug_network_security', 'test_fixture_paths')), 'Debug resource in release'
            assert any(re.fullmatch(r'classes\d*\.dex', n) for n in names)
        report['passed'] = True
    except Exception as error:
        report['failure'] = str(error)
        raise
    finally:
        args.output.write_text(json.dumps(report, indent=2)+'\n', encoding='utf-8')
        print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
