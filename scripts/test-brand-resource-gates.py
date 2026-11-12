"""Run serially after builds: reject changed brand bytes and invalid manifest paths.

Only this checkout's explicit resource/manifest is temporarily changed; restore exact
bytes in finally. Never run while Gradle packaging or asset generation is in progress.
"""
from pathlib import Path
import argparse,hashlib,json,os,subprocess

root=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--output',type=Path,required=True)
args=parser.parse_args();out=args.output.resolve();out.mkdir(parents=True,exist_ok=True)
manifest=root/'third-party/brand-assets/outputs.json';original=manifest.read_bytes()
record=json.loads(original);entry=next(e for e in record['files'] if e['path'].endswith('brand_google.png'))
asset=root/entry['path'];image=asset.read_bytes()
assert asset.resolve().is_relative_to((root/'app/src/main/res').resolve())
(out/'outputs.original.json').write_bytes(original)
command=[str(root/('gradlew.bat' if os.name=='nt' else 'gradlew')),
    '-Dorg.gradle.jvmargs=-Xmx1024m -Dfile.encoding=UTF-8','--offline','--max-workers=1','--no-parallel',':app:generateDebugThirdPartyNotices']
results=[]
try:
    for case,diagnostic in [('asset-drift','Brand resource hash changed'),('unsafe-path','Invalid brand resource path')]:
        data=json.loads(original)
        if case=='unsafe-path':data['files'][0]['path']='../outside.xml'
        manifest.write_text(json.dumps(data),encoding='utf-8')
        asset.write_bytes(image+b'\nchanged by resource gate test' if case=='asset-drift' else image)
        with (out/f'{case}.log').open('wb') as log:
            result=subprocess.run(command,cwd=root,stdout=log,stderr=subprocess.STDOUT,timeout=240)
        assert result.returncode!=0 and diagnostic in (out/f'{case}.log').read_text(encoding='utf-8',errors='replace'),case
        results.append({'case':case,'rejected':True,'diagnostic':diagnostic,'exitCode':result.returncode})
        print('Rejected as expected:',case,flush=True)
finally:
    manifest.write_bytes(original);asset.write_bytes(image)
    assert manifest.read_bytes()==original and asset.read_bytes()==image
    (out/'summary.json').write_text(json.dumps({'passed':len(results)==2,'tests':results,'exactInputsRestored':True,
        'manifestSha256':hashlib.sha256(original).hexdigest(),'resourceSha256':hashlib.sha256(image).hexdigest()},indent=2)+'\n')
