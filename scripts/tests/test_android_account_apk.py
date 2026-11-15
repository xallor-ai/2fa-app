import sys,unittest,subprocess,os
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_account_apk import inspect_identity

def tree(package='com.xallor.device.tests',target='com.xallor.device.tests'):
    return '''E: manifest
  A: package="%s"
  E: instrumentation
    A: android:name="androidx.test.runner.AndroidJUnitRunner"
    A: android:targetPackage="%s"
  E: application
    A: android:debuggable="true"
'''%(package,target)

class AccountApkTest(unittest.TestCase):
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
