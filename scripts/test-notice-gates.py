"""Exercise real Gradle notice rejection; run serially, never during another build.

Only the checked-in catalog / one text is temporarily changed, with exact byte
restoration in finally. Original bytes, logs and restoration hashes are retained.
"""
from pathlib import Path
import argparse, hashlib, json, os, subprocess

root=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser()
parser.add_argument('--output',type=Path,required=True)
args=parser.parse_args()
output=args.output.resolve(); output.mkdir(parents=True,exist_ok=True)
catalog=root/'third-party/catalog.json'
original=catalog.read_bytes()
base=json.loads(original)
coordinate='com.google.zxing:core:3.5.3'
document=root/'third-party/texts'/f"{base['components'][coordinate]['documents'][0]['id']}.txt"
body=document.read_bytes()
(output/'catalog.original.json').write_bytes(original)
(output/'text.original.txt').write_bytes(body)
command=[str(root/('gradlew.bat' if os.name=='nt' else 'gradlew')),'-Dorg.gradle.jvmargs=-Xmx1024m -Dfile.encoding=UTF-8',
    '--offline','--max-workers=1','--no-parallel',':app:generateDebugThirdPartyNotices']
results=[]
try:
    for case,expected in [('missing-component','Missing reviewed notice'),('artifact-drift','Artifact hash changed'),('text-drift','Missing or changed notice text')]:
        value=json.loads(original)
        if case=='missing-component': del value['components'][coordinate]
        if case=='artifact-drift': value['components'][coordinate]['sha256']='0'*64
        catalog.write_text(json.dumps(value),encoding='utf-8')
        document.write_bytes(body+b'\nmodified by rejection test\n' if case=='text-drift' else body)
        with (output/f'{case}.log').open('wb') as log:
            result=subprocess.run(command,cwd=root,stdout=log,stderr=subprocess.STDOUT,timeout=240)
        text=(output/f'{case}.log').read_text(encoding='utf-8',errors='replace')
        assert result.returncode!=0 and expected in text, f'{case} did not reject for the expected reason'
        results.append({'case':case,'rejected':True,'expectedDiagnostic':expected,'exitCode':result.returncode})
        print('Passed rejection:',case,flush=True)
finally:
    catalog.write_bytes(original); document.write_bytes(body)
    assert catalog.read_bytes()==original and document.read_bytes()==body
    (output/'summary.json').write_text(json.dumps({'tests':results,'allPassed':len(results)==3,'exactInputsRestored':True,
        'catalogSha256':hashlib.sha256(original).hexdigest(),'textSha256':hashlib.sha256(body).hexdigest()},indent=2)+'\n')
