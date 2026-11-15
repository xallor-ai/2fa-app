"""Inspect exact APK package/driver target before acquiring installation ownership."""
from pathlib import Path
import importlib.util,os,subprocess,json
from android_account_environment import digest

source=Path(__file__).with_name('audit-release-apk.py')
spec=importlib.util.spec_from_file_location('release_manifest_audit',source)
audit=importlib.util.module_from_spec(spec);spec.loader.exec_module(audit)

def inspect_identity(text,package,driver):
    if not __debug__:raise RuntimeError('Binary manifest gate requires normal Python execution')
    root=audit.manifest_tree(text)
    if root.get('package')!=package:raise ValueError('APK package identity mismatch')
    apps=root.findall('application')
    if len(apps)!=1:raise ValueError('Ambiguous APK application')
    if driver:
        instruments=root.findall('instrumentation')
        if len(instruments)!=1 or instruments[0].get('targetPackage')!=package or instruments[0].get('name')!='androidx.test.runner.AndroidJUnitRunner':raise ValueError('Wrong independent instrumentation target')
        if apps[0].get('debuggable')!='true':raise ValueError('Independent driver requires own run-as access')
    else:
        # Keep package/non-debug checks explicit even if Python is run with -O.
        if apps[0].get('debuggable','false')!='false' or root.findall('instrumentation'):raise ValueError('Not a production release APK')
        audit.inspect_manifest(root)
    return dict(package=package,driver=driver,debuggable=driver)

def verify_identity(apk,aapt2,package,driver,output):
    result=subprocess.run([str(aapt2),'dump','xmltree','--file','AndroidManifest.xml',str(apk)],capture_output=True,
        text=True,encoding='utf-8',timeout=60,creationflags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0)
    if result.returncode:raise RuntimeError('Binary manifest inspection failed')
    proof=inspect_identity(result.stdout,package,driver)
    proof.update(apkSha256=digest(apk),aapt2Sha256=digest(aapt2),scope='Binary manifest identity/packaging only')
    Path(output).write_text(json.dumps(proof,indent=2)+'\n',encoding='utf-8')
    return proof
