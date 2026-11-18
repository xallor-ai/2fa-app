"""Exact packaged policy/resource binding; mocks only the external aapt2 process."""
import copy,importlib.util,json,textwrap
from pathlib import Path
import subprocess,sys,tempfile,unittest,zipfile
from unittest.mock import patch
import xml.etree.ElementTree as ET
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
spec=importlib.util.spec_from_file_location('release_network_audit',Path(__file__).resolve().parents[1]/'audit-release-apk.py')
audit=importlib.util.module_from_spec(spec);spec.loader.exec_module(audit)

POLICY='''<network-security-config><base-config cleartextTrafficPermitted="false"/>
<domain-config cleartextTrafficPermitted="false"><domain includeSubdomains="false">localhost</domain></domain-config></network-security-config>'''
DUMP='''E: network-security-config (line=1)
  E: base-config (line=1)
    A: cleartextTrafficPermitted=false
  E: domain-config (line=2)
    A: cleartextTrafficPermitted=false
    E: domain (line=2)
      A: includeSubdomains=false
      T: 'localhost'
'''
RESOURCES='''Package name=com.xallor.app id=7f
  type xml id=0e entryCount=1
    resource 0x7f0e0004 xml/a
      () (file) res/a.xml type=XML
'''
MANIFEST='N: android=http://schemas.android.com/apk/res/android (line=1)\n'+textwrap.indent('''E: manifest
  A: package="com.xallor.app"
  E: uses-sdk
    A: http://schemas.android.com/apk/res/android:minSdkVersion(0x0101020c)=30
    A: http://schemas.android.com/apk/res/android:targetSdkVersion(0x01010270)=37
  E: application
    A: http://schemas.android.com/apk/res/android:allowBackup(0x01010280)=false
    A: http://schemas.android.com/apk/res/android:debuggable(0x0101000f)=false
    A: http://schemas.android.com/apk/res/android:testOnly(0x01010272)=false
    A: http://schemas.android.com/apk/res/android:usesCleartextTraffic(0x010104ec)=false
    A: http://schemas.android.com/apk/res/android:networkSecurityConfig(0x01010527)=@0x7f0e0004
    E: provider
      A: http://schemas.android.com/apk/res/android:name(0x01010003)="qr"
      A: http://schemas.android.com/apk/res/android:authorities(0x01010018)="com.xallor.app.files"
      A: http://schemas.android.com/apk/res/android:exported(0x01010010)=false
      A: http://schemas.android.com/apk/res/android:grantUriPermissions(0x0101001b)=true
    E: provider
      A: http://schemas.android.com/apk/res/android:name(0x01010003)="startup"
      A: http://schemas.android.com/apk/res/android:authorities(0x01010018)="com.xallor.app.androidx-startup"
      A: http://schemas.android.com/apk/res/android:exported(0x01010010)=false
    E: receiver
      A: http://schemas.android.com/apk/res/android:name(0x01010003)="androidx.profileinstaller.ProfileInstallReceiver"
      A: http://schemas.android.com/apk/res/android:exported(0x01010010)=true
      A: http://schemas.android.com/apk/res/android:permission(0x01010006)="android.permission.DUMP"
    E: activity
      A: http://schemas.android.com/apk/res/android:name(0x01010003)="main"
      A: http://schemas.android.com/apk/res/android:exported(0x01010010)=true
      E: intent-filter
        E: action
          A: http://schemas.android.com/apk/res/android:name(0x01010003)="android.intent.action.MAIN"
        E: category
          A: http://schemas.android.com/apk/res/android:name(0x01010003)="android.intent.category.LAUNCHER"
''','  ')

class NetworkPolicyTest(unittest.TestCase):
    def test_binary_value_kinds_cannot_be_laundered_by_text_decoding(self):
        cases=[('minSdkVersion(0x0101020c)=30','minSdkVersion(0x0101020c)="30"'),
            ('targetSdkVersion(0x01010270)=37','targetSdkVersion(0x01010270)="37"'),
            ('networkSecurityConfig(0x01010527)=@0x7f0e0004','networkSecurityConfig(0x01010527)="@0x7f0e0004"')]
        for name,identifier,value in [('allowBackup','0x01010280','false'),('debuggable','0x0101000f','false'),
                ('testOnly','0x01010272','false'),('usesCleartextTraffic','0x010104ec','false'),
                ('exported','0x01010010','false'),('grantUriPermissions','0x0101001b','true')]:
            for poisoned in (f'"{value}"','0','1','@0x7f020001'):
                cases.append((f'{name}({identifier})={value}',f'{name}({identifier})={poisoned}'))
        for good,bad in cases:
            self.assertIn(good,MANIFEST)
            with self.subTest(value=bad),self.assertRaises(AssertionError):
                audit.inspect_manifest(audit.manifest_tree(MANIFEST.replace(good,bad,1)))

    def test_all_consumed_android_attributes_reject_namespace_or_id_poison(self):
        # Independent SDK37 public-final.xml constants; not derived from the parser.
        ids={'name':'0x01010003','permission':'0x01010006','debuggable':'0x0101000f','exported':'0x01010010',
            'authorities':'0x01010018','grantUriPermissions':'0x0101001b','minSdkVersion':'0x0101020c',
            'targetSdkVersion':'0x01010270','testOnly':'0x01010272','allowBackup':'0x01010280',
            'usesCleartextTraffic':'0x010104ec','networkSecurityConfig':'0x01010527'}
        for name,identifier in ids.items():
            correct=f'http://schemas.android.com/apk/res/android:{name}({identifier})'
            self.assertIn(correct,MANIFEST)
            for poisoned in (f'evil:{name}(0x7f010001)',f'evil:{name}({identifier})',f'{name}({identifier})',
                             f'android:{name}(0x7f010001)',f'android:{name}',f'android:unconsumed({identifier})'):
                text='N: evil=https://example.invalid/app (line=1)\n'+MANIFEST.replace(correct,poisoned,1)
                with self.subTest(attribute=name,poison=poisoned),self.assertRaises(AssertionError):
                    audit.inspect_manifest(audit.manifest_tree(text))

    def test_root_package_cannot_be_namespaced_or_have_a_resource_id(self):
        for attribute in ('evil:package','android:package','package(0x7f010001)'):
            with self.subTest(attribute=attribute),self.assertRaises(AssertionError):
                audit.inspect_manifest(audit.manifest_tree(MANIFEST.replace('A: package=',f'A: {attribute}=')))

    def test_unconsumed_manifest_custom_attribute_is_not_overconstrained(self):
        text=MANIFEST.replace('A: package="com.xallor.app"','A: package="com.xallor.app"\n    A: custom:unconsumed(0x7f010001)="value"')
        self.assertEqual(37,audit.inspect_manifest(audit.manifest_tree(text))['targetSdk'])

    def test_compiled_manifest_rejects_spoofed_nsc_namespace_or_attribute_id(self):
        attribute='http://schemas.android.com/apk/res/android:networkSecurityConfig(0x01010527)'
        variants=[MANIFEST.replace(attribute,'https://example.invalid:networkSecurityConfig(0x01010527)'),
            MANIFEST.replace(attribute,'networkSecurityConfig(0x01010527)'),
            MANIFEST.replace(attribute,'android:networkSecurityConfig(0x01010526)'),
            MANIFEST.replace(attribute,'android:networkSecurityConfig'),
            MANIFEST.split('\n',1)[1],
            MANIFEST.replace('android=http://schemas.android.com/apk/res/android','android=https://example.invalid'),
            MANIFEST.replace(attribute,'android:networkSecurityConfig(0x01010527)').split('\n',1)[1]]
        for text in variants:
            with self.subTest(text=text),self.assertRaises(AssertionError):audit.inspect_manifest(audit.manifest_tree(text))

    def test_compiled_manifest_accepts_bound_android_namespace_and_preserves_pure_api(self):
        attribute='http://schemas.android.com/apk/res/android:networkSecurityConfig(0x01010527)'
        for text in (MANIFEST,MANIFEST.replace(attribute,'android:networkSecurityConfig(0x01010527)')):
            root=audit.manifest_tree(text)
            self.assertEqual('@0x7f0e0004',audit.inspect_manifest(root)['networkSecurityConfigResource'])

    def test_exact_policy_accepts_text_xml_and_actual_aapt_text_shape(self):
        for root in (ET.fromstring(POLICY),audit.xml_tree(DUMP,'network-security-config')):
            result=audit.inspect_network_policy(root)
            self.assertEqual('localhost',result['explicitLocalhost'])
            self.assertFalse(result['cleartextPermitted'])

    def test_policy_rejects_all_unreviewed_security_overrides(self):
        root=ET.fromstring(POLICY)
        mutations=[]
        for tag in ('debug-overrides','trust-anchors','certificateTransparency','domainEncryption','pin-set'):
            invalid=copy.deepcopy(root);ET.SubElement(invalid,tag);mutations.append(invalid)
            invalid=copy.deepcopy(root);ET.SubElement(invalid.find('base-config'),tag);mutations.append(invalid)
        for node,attribute,value in [('base-config','cleartextTrafficPermitted','true'),('domain-config','cleartextTrafficPermitted','true'),('domain-config/domain','includeSubdomains','true'),('base-config','unknown','value')]:
            invalid=copy.deepcopy(root);invalid.find(node).set(attribute,value);mutations.append(invalid)
        for host in ('127.0.0.1','localhost.example','LOCALHOST',''):
            invalid=copy.deepcopy(root);invalid.find('domain-config/domain').text=host;mutations.append(invalid)
        invalid=copy.deepcopy(root);invalid.append(copy.deepcopy(root.find('base-config')));mutations.append(invalid)
        invalid=copy.deepcopy(root);ET.SubElement(invalid.find('domain-config'),'domain').text='other';mutations.append(invalid)
        invalid=copy.deepcopy(root);invalid.remove(invalid.find('domain-config'));mutations.append(invalid)
        for invalid in mutations:
            with self.subTest(xml=ET.tostring(invalid)),self.assertRaises(AssertionError):audit.inspect_network_policy(invalid)

    def test_resource_binding_accepts_shortened_path_and_rejects_unreviewed_variants(self):
        self.assertEqual('res/a.xml',audit.resolve_network_policy(RESOURCES,'@0x7f0e0004',['res/a.xml'])['file'])
        variants=[RESOURCES.replace('0x7f0e0004','0x7f0e0005'),RESOURCES.replace('(file) res/a.xml type=XML','@0x7f0e0005'),RESOURCES.replace('() (file)','(v37) (file)'),RESOURCES+'      (night) (file) res/b.xml type=XML\n',RESOURCES+RESOURCES,RESOURCES.replace('res/a.xml','../outside.xml')]
        for dump in variants:
            with self.subTest(dump=dump),self.assertRaises(AssertionError):audit.resolve_network_policy(dump,'@0x7f0e0004',['res/a.xml','res/b.xml'])
        with self.assertRaises(AssertionError):audit.resolve_network_policy(RESOURCES,'@0x7f0e0004',[])
        with self.assertRaises(AssertionError):audit.resolve_network_policy(RESOURCES,'@0x7f0e0004',['res/a.xml','res/a.xml'])

    def run_cli(self,folder,resources=RESOURCES,policy=DUMP):
        root=Path(folder);apk=root/'candidate.apk';exe=root/'aapt2';exe.write_bytes(b'controlled external tool')
        with zipfile.ZipFile(apk,'w') as z:
            z.writestr('classes.dex',b'fixture');z.writestr('res/a.xml',b'packaged referenced XML')
            z.writestr('res/xml/release_network_security.xml',b'irrelevant same-named decoy')
        calls=[]
        def dump(args,**kwargs):
            calls.append(args)
            if args[1:3]==['dump','resources']:value=resources
            elif args[1:3]==['dump','xmltree']:
                file=args[args.index('--file')+1]
                value=MANIFEST if file=='AndroidManifest.xml' else policy if file=='res/a.xml' else 'unexpected decoy'
            else:raise AssertionError(args)
            return subprocess.CompletedProcess(args,0,value,'')
        out=root/'audit.json'
        with patch.object(sys,'argv',['audit','--apk',str(apk),'--aapt2',str(exe),'--output',str(out)]),patch.object(audit.subprocess,'run',side_effect=dump):
            audit.main()
        return json.loads(out.read_text()),calls

    def test_actual_cli_checks_manifest_referenced_short_path_not_named_decoy(self):
        with tempfile.TemporaryDirectory() as folder:
            result,calls=self.run_cli(folder)
            self.assertTrue(result['passed']);self.assertEqual('res/a.xml',result['networkSecurityPolicy']['file'])
            self.assertTrue(any('--file' in c and c[c.index('--file')+1]=='res/a.xml' for c in calls))

    def test_actual_cli_rejects_referenced_unsafe_policy_or_qualified_variant(self):
        for resources,policy in [(RESOURCES,DUMP.replace('cleartextTrafficPermitted=false','cleartextTrafficPermitted=true',1)),(RESOURCES+'      (v37) (file) res/a.xml type=XML\n',DUMP)]:
            with tempfile.TemporaryDirectory() as folder:
                with self.assertRaises(AssertionError):self.run_cli(folder,resources,policy)
                self.assertFalse(json.loads((Path(folder)/'audit.json').read_text())['passed'])
