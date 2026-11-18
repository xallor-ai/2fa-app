"""Audit the binary manifest and packaged resources of an actual release APK.

This is a packaging gate. It does not prove runtime behavior, TLS, signing
ownership, or production readiness. aapt2 must come from the installed SDK.
"""
import argparse
import ast
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET
import zipfile
from release_network_policy import inspect_network_policy, resolve_network_policy

ANDROID_NAMESPACE='http://schemas.android.com/apk/res/android'
# SDK37 data/res/values/public-final.xml; fixed system IDs, not app-defined local names.
ANDROID_ATTRIBUTE_IDS={
    'name':'0x01010003','permission':'0x01010006','debuggable':'0x0101000f',
    'exported':'0x01010010','authorities':'0x01010018','grantUriPermissions':'0x0101001b',
    'targetPackage':'0x01010021','minSdkVersion':'0x0101020c','targetSdkVersion':'0x01010270',
    'testOnly':'0x01010272','allowBackup':'0x01010280','usesCleartextTraffic':'0x010104ec',
    'networkSecurityConfig':'0x01010527',
}
CONSUMED_ANDROID_ATTRIBUTES={
    'uses-sdk':{'minSdkVersion','targetSdkVersion'},
    'application':{'allowBackup','debuggable','testOnly','usesCleartextTraffic','networkSecurityConfig'},
    'instrumentation':{'name','targetPackage'},
    'provider':{'name','authorities','exported','grantUriPermissions','permission'},
    'activity':{'name','exported','permission'},
    'activity-alias':{'name','exported','permission'},
    'service':{'name','exported','permission'},
    'receiver':{'name','exported','permission'},
    'action':{'name'},'category':{'name'},
}
BOOLEAN_ANDROID_ATTRIBUTES={'debuggable','testOnly','allowBackup','usesCleartextTraffic','exported','grantUriPermissions'}


def xml_tree(text, expected_root):
    stack = []
    root = None
    namespaces = []
    for line in text.splitlines():
        namespace=re.fullmatch(r'(\s*)N: ([\w.-]*)=(\S+?)(?: \(.*\))?',line)
        if namespace:
            depth=len(namespace[1])
            namespaces=[n for n in namespaces if n[0]<=depth]
            assert not any(n[0]==depth and n[1]==namespace[2] for n in namespaces), 'Duplicate namespace binding'
            namespaces.append((depth,namespace[2],namespace[3]))
            continue
        element = re.fullmatch(r'(\s*)E: ([\w.-]+)(?: \(.*\))?', line)
        if element:
            depth = len(element[1])
            namespaces=[n for n in namespaces if n[0]<depth]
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
            attribute=re.fullmatch(r'(.+)\((0x[0-9a-fA-F]{8})\)',match[1])
            name = re.sub(r'\(0x[0-9a-fA-F]+\)$', '', match[1])
            if expected_root == 'manifest':
                local=name.rsplit(':',1)[-1]
                if stack[-1][1] is root and local=='package':
                    assert match[1]=='package', 'Root package must be an unqualified literal attribute'
                consumed=CONSUMED_ANDROID_ATTRIBUTES.get(stack[-1][1].tag,set())
                consumed_ids={ANDROID_ATTRIBUTE_IDS[n] for n in consumed}
                if local in consumed or (attribute and attribute[2].lower() in consumed_ids):
                    assert local in consumed and attribute and attribute[2].lower()==ANDROID_ATTRIBUTE_IDS[local], 'Wrong Android system attribute ID'
                    assert ':' in name, 'Unqualified Android security/identity attribute'
                    namespace_name=name.rsplit(':',1)[0]
                    active_namespaces={prefix:uri for _,prefix,uri in namespaces}
                    assert (namespace_name==ANDROID_NAMESPACE and ANDROID_NAMESPACE in active_namespaces.values()) or active_namespaces.get(namespace_name)==ANDROID_NAMESPACE, 'Unbound or non-Android security/identity namespace'
                    raw_value=match[2]
                    if local in BOOLEAN_ANDROID_ATTRIBUTES:
                        assert raw_value in {'true','false'}, 'Expected compiled Android boolean'
                    elif local in {'minSdkVersion','targetSdkVersion'}:
                        assert re.fullmatch(r'0|[1-9][0-9]*',raw_value), 'Expected compiled decimal SDK integer'
                    elif local=='networkSecurityConfig':
                        assert re.fullmatch(r'@0x[0-9a-fA-F]{8}',raw_value), 'Expected compiled NSC resource reference, not a string'
                name=local
            assert name not in stack[-1][1].attrib, 'Duplicate manifest attribute'
            value = match[2]
            if value.startswith('"'):
                value = json.JSONDecoder().raw_decode(value)[0]
            stack[-1][1].set(name, value)
        elif line.lstrip().startswith('T: '):
            assert stack and stack[-1][1].text is None, 'Ambiguous XML text'
            value=ast.literal_eval(line.strip()[3:])
            assert isinstance(value,str)
            stack[-1][1].text=value
        elif line.strip():
            raise AssertionError('Unrecognized binary XML line')
    assert root is not None and root.tag == expected_root, 'Unexpected binary XML root'
    return root


def manifest_tree(text):
    return xml_tree(text,'manifest')


def inspect_manifest(root):
    if not __debug__:raise RuntimeError('Binary manifest gate requires normal Python execution')
    assert root.get('package') == 'com.xallor.app', 'Expected production application ID'
    assert not root.findall('instrumentation'), 'Instrumentation must not ship in the app'
    apps = root.findall('application')
    assert len(apps) == 1
    app = apps[0]
    assert app.get('debuggable', 'false') == 'false', 'Debuggable release'
    assert app.get('testOnly', 'false') == 'false', 'Test-only release'
    assert app.get('allowBackup') == 'false', 'Automatic app backup must be disabled'
    assert app.get('usesCleartextTraffic') == 'false', 'Cleartext traffic must be disabled'
    network_policy=app.get('networkSecurityConfig')
    assert re.fullmatch(r'@0x[0-9a-fA-F]{8}',network_policy or ''), 'Expected explicit compiled release NSC reference'
    sdk_nodes = root.findall('uses-sdk')
    assert len(sdk_nodes)==1, 'Expected exactly one SDK declaration'
    sdk=sdk_nodes[0]
    assert sdk.get('minSdkVersion') == '30' and sdk.get('targetSdkVersion') == '37'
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
    return dict(minSdk=30, targetSdk=37, debuggable=False, allowBackup=False,networkSecurityConfigResource=network_policy,
                cleartextPermitted=False, qrProvider=qr[0].get('name'), exportedComponents=exported)


def aapt2_dump(apk,aapt2,*arguments):
    return subprocess.run([str(Path(aapt2).resolve()),'dump',*arguments,str(Path(apk).resolve())],
        check=True,capture_output=True,text=True,encoding='utf-8',timeout=60,
        creationflags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0).stdout


def inspect_compiled_apk(apk,aapt2,dump_prefix=None):
    """Complete release gate for CLI and installation admission; no trusted proofs as input."""
    def preserve(suffix,text):
        if dump_prefix is not None:Path(dump_prefix).with_suffix(suffix).write_text(text,encoding='utf-8')
    text=aapt2_dump(apk,aapt2,'xmltree','--file','AndroidManifest.xml')
    preserve('.manifest.txt',text)
    root=manifest_tree(text)
    result=inspect_manifest(root)
    with zipfile.ZipFile(apk) as archive:
        names=archive.namelist()
        for name in names:
            assert not any(v in name for v in ('debug_network_security','test_fixture_paths')), 'Debug resource in release'
        assert any(re.fullmatch(r'classes\d*\.dex',n) for n in names)
        resources=aapt2_dump(apk,aapt2,'resources')
        preserve('.resources.txt',resources)
        binding=resolve_network_policy(resources,result['networkSecurityConfigResource'],names)
        policy_text=aapt2_dump(apk,aapt2,'xmltree','--file',binding['file'])
        preserve('.network-security.txt',policy_text)
        policy=inspect_network_policy(xml_tree(policy_text,'network-security-config'))
        result['networkSecurityPolicy']=dict(binding,**policy,sha256=hashlib.sha256(archive.read(binding['file'])).hexdigest())
    return dict(package=root.get('package'),**result)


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
        report.update(inspect_compiled_apk(args.apk,args.aapt2,args.output))
        report['passed'] = True
    except Exception as error:
        report['failure'] = str(error)
        raise
    finally:
        args.output.write_text(json.dumps(report, indent=2)+'\n', encoding='utf-8')
        print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
