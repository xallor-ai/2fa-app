import sys,unittest,subprocess,os,tempfile,json,zipfile
from pathlib import Path
from unittest.mock import patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_account_apk import inspect_identity,verify_identity
from scripts.tests.test_release_network_policy import MANIFEST,DUMP,RESOURCES

def tree(package='com.xallor.device.tests',target='com.xallor.device.tests'):
    return '''N: android=http://schemas.android.com/apk/res/android (line=1)
  E: manifest
    A: package="%s"
    E: instrumentation
      A: android:name(0x01010003)="androidx.test.runner.AndroidJUnitRunner"
      A: android:targetPackage(0x01010021)="%s"
    E: application
      A: android:debuggable(0x0101000f)=true
'''%(package,target)

class AccountApkTest(unittest.TestCase):
    def test_driver_rejects_string_typed_debuggable_boolean(self):
        with self.assertRaises((AssertionError,ValueError)):
            inspect_identity(tree().replace('debuggable(0x0101000f)=true','debuggable(0x0101000f)="true"'),'com.xallor.device.tests',True)
    def test_driver_identity_rejects_foreign_or_wrong_system_attribute_ids(self):
        for name,identifier in [('name','0x01010003'),('targetPackage','0x01010021'),('debuggable','0x0101000f')]:
            for poisoned in (f'evil:{name}(0x7f010001)',f'evil:{name}({identifier})',f'android:{name}(0x7f010001)',f'{name}({identifier})',f'android:{name}'):
                text=tree().replace(f'android:{name}({identifier})',poisoned,1)
                with self.subTest(name=name,poison=poisoned),self.assertRaises((AssertionError,ValueError)):
                    inspect_identity(text,'com.xallor.device.tests',True)

    def admission(self,folder,package='com.xallor.app',policy=DUMP,resources=RESOURCES,manifest=MANIFEST):
        root=Path(folder);apk=root/'product.apk';exe=root/'aapt2';exe.write_bytes(b'controlled tool')
        with zipfile.ZipFile(apk,'w') as z:
            z.writestr('classes.dex',b'fixture');z.writestr('res/a.xml',b'actual referenced file')
        calls=[]
        def dump(args,**kwargs):
            calls.append(args)
            if args[1:3]==['dump','resources']:text=resources
            else:text=manifest if args[args.index('--file')+1]=='AndroidManifest.xml' else policy
            return subprocess.CompletedProcess(args,0,text,'')
        output=root/'identity.json'
        with patch('subprocess.run',side_effect=dump):proof=verify_identity(apk,exe,package,False,output)
        self.assertEqual(proof,json.loads(output.read_text()))
        return proof,calls

    def test_account_admission_checks_actual_referenced_policy_and_dumps_manifest_once(self):
        with tempfile.TemporaryDirectory() as folder:
            proof,calls=self.admission(folder)
            self.assertIn('networkSecurityPolicy',proof)
            self.assertEqual('res/a.xml',proof['networkSecurityPolicy']['file'])
            self.assertEqual(3,len(calls));self.assertFalse(proof['driver'])
            self.assertEqual('com.xallor.app',proof['package'])
            self.assertEqual(1,sum('--file' in c and c[c.index('--file')+1]=='AndroidManifest.xml' for c in calls))

    def test_account_admission_rejects_unsafe_nsc_or_unreviewed_resource_variant(self):
        for policy,resources in [(DUMP.replace('cleartextTrafficPermitted=false','cleartextTrafficPermitted=true',1),RESOURCES),(DUMP,RESOURCES+'      (v37) (file) res/a.xml type=XML\n')]:
            with tempfile.TemporaryDirectory() as folder:
                with self.assertRaises(AssertionError):self.admission(folder,policy=policy,resources=resources)
                self.assertFalse((Path(folder)/'identity.json').exists())

    def test_complete_policy_verification_does_not_replace_expected_package_pin(self):
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaises(ValueError):self.admission(folder,package='other.app')
            self.assertFalse((Path(folder)/'identity.json').exists())

    def test_product_admission_rejects_poisoned_backup_and_sdk_system_attributes(self):
        for name,identifier in [('allowBackup','0x01010280'),('minSdkVersion','0x0101020c'),('targetSdkVersion','0x01010270')]:
            correct=f'http://schemas.android.com/apk/res/android:{name}({identifier})'
            poisoned='N: evil=https://example.invalid/app (line=1)\n'+MANIFEST.replace(correct,f'evil:{name}(0x7f010001)',1)
            with self.subTest(attribute=name),tempfile.TemporaryDirectory() as folder:
                with self.assertRaises(AssertionError):self.admission(folder,manifest=poisoned)
                self.assertFalse((Path(folder)/'identity.json').exists())

    def test_optimized_python_cannot_silently_disable_manifest_gate(self):
        result=subprocess.run([sys.executable,'-O','-c',"from android_account_apk import inspect_identity; inspect_identity('', 'com.xallor.app', False)"],
            cwd=Path(__file__).resolve().parents[1],capture_output=True,text=True,timeout=15,
            creationflags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0)
        self.assertNotEqual(0,result.returncode)
        self.assertIn('Binary manifest gate requires normal Python execution',result.stderr)
    def test_wrong_package_and_instrumentation_target_are_rejected_before_install(self):
        for text in (tree(package='other.app'),tree(target='com.xallor.app')):
            with self.assertRaises(ValueError):inspect_identity(text,'com.xallor.device.tests',driver=True)
        self.assertEqual('com.xallor.device.tests',inspect_identity(tree(),'com.xallor.device.tests',driver=True)['package'])
    def test_debug_product_is_rejected(self):
        with self.assertRaises((ValueError,AssertionError)):inspect_identity(tree(package='com.xallor.app'),'com.xallor.app',driver=False)
