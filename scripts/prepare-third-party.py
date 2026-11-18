"""Curate a checked-in notice catalog from a resolved inventory and reviewed source texts.

No networking or build-time guessing. Run thirdPartyInventory and fetch/review upstream
license sources first. This maintainer command is intentionally separate from packaging.
"""
from pathlib import Path
import argparse, hashlib, io, json, re, shutil, subprocess, tarfile, zipfile, xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--inventory', type=Path, action='append', help='Resolved graph; repeat to retain enabled/disabled build variants')
args=parser.parse_args()
SOURCES=ROOT/'.tools/third-party-sources'
OUT=ROOT/'third-party'
OUT.mkdir(exist_ok=True)
(OUT/'texts').mkdir(exist_ok=True)
(OUT/'poms').mkdir(exist_ok=True)
provenance=[]
def document(data, label, source):
    text=data.decode('utf-8-sig').replace('\r\r\n','\n').replace('\r\n','\n')
    assert len(text.strip())>50 and '\x00' not in text
    normalized=text.encode('utf-8')
    digest=hashlib.sha256(normalized).hexdigest()
    (OUT/'texts'/f'{digest}.txt').write_bytes(normalized)
    provenance.append({'sha256':digest,'rawSha256':hashlib.sha256(data).hexdigest(),'source':source,'label':label})
    return {'id':digest,'label':label}

downloaded={x['name']:x for x in json.loads((SOURCES/'sources.json').read_text())}
def source(name,label):
    meta=downloaded[name]; data=(SOURCES/name).read_bytes()
    assert hashlib.sha256(data).hexdigest()==meta['sha256']
    return document(data,label,meta['source'])

apache=source('apache.txt','Apache License 2.0')
inventories=[json.loads(path.read_text(encoding='utf-8')) for path in
    (args.inventory or [ROOT/'build/reports/third-party/inventory.json'])]
resolved=[a for inventory in inventories for rows in inventory.values() for a in rows]
for coordinate in {a['coordinate'] for a in resolved}:
    assert len({a['sha256'] for a in resolved if a['coordinate']==coordinate})==1, 'Review multiple artifacts for one coordinate'
artifacts={a['coordinate']:a for a in resolved}
bc_artifact=artifacts['org.bouncycastle:bcprov-jdk18on:1.83']
bc_output=subprocess.run([shutil.which('java') or 'java','-cp',bc_artifact['file'],'org.bouncycastle.LICENSE'],check=True,capture_output=True).stdout
bc=document(bc_output,'Bouncy Castle license','org.bouncycastle:bcprov-jdk18on:1.83!org.bouncycastle.LICENSE.licenseText')
libyuv=source('libyuv.txt','libyuv BSD license')
cache=Path.home()/'.gradle/caches/modules-2/files-2.1'
ns={'m':'http://maven.apache.org/POM/4.0.0'}
entries={}
for coordinate,artifact in sorted(artifacts.items()):
    group,name,version=coordinate.split(':')
    poms=list((cache/group/name/version).glob('*/*.pom')); assert len(poms)==1,coordinate
    pom=poms[0].read_bytes()
    (OUT/'poms'/f'{coordinate.replace(":","_")}.pom').write_bytes(pom)
    root=ET.fromstring(pom)
    declared=[x.findtext('m:name',namespaces=ns) for x in root.findall('m:licenses/m:license',ns)]
    docs=[]
    embedded=[]
    def extract(archive,prefix=''):
        for member in sorted(archive.namelist()):
            base=member.rsplit('/',1)[-1]
            if re.match(r'^(?:LICENSE|LICENCE|NOTICE|COPYRIGHT)(?:[._-].*)?$',base,re.I) and not base.endswith('.class'):
                embedded.append(document(archive.read(member),prefix+member,coordinate+'!'+prefix+member))
    with zipfile.ZipFile(artifact['file']) as archive:
        extract(archive)
        if 'classes.jar' in archive.namelist():
            with zipfile.ZipFile(io.BytesIO(archive.read('classes.jar'))) as nested: extract(nested,'classes.jar!')
    if group=='org.bouncycastle':
        assert coordinate=='org.bouncycastle:bcprov-jdk18on:1.83', 'Review the new Bouncy Castle version'
        license_name='Bouncy Castle (MIT)'; docs=[bc]
    elif group=='org.slf4j':
        license_name='MIT'; assert embedded
    elif group=='org.checkerframework':
        assert coordinate=='org.checkerframework:checker-qual:3.43.0' and declared==['The MIT License'], 'Review updated Checker Framework licensing'
        assert len(embedded)==1 and embedded[0]['id']=='e90eaa08dea089df10f2bf7f9dba63a5f6237c01562c4741e2e86773e78582d5', 'Missing or changed Checker Framework license'
        license_name='MIT'; docs=[]
    elif group.startswith(('org.eclipse.angus','jakarta.activation')):
        assert coordinate in {'jakarta.activation:jakarta.activation-api:2.1.4','org.eclipse.angus:angus-activation:2.0.3','org.eclipse.angus:jakarta.mail:2.0.5'}, 'Review updated Eclipse licensing'
        license_name='EDL-1.0 (BSD-3-Clause)' if name in ('jakarta.activation-api','angus-activation') else 'EPL-2.0 OR GPL-2.0 WITH Classpath-exception-2.0'
        assert embedded
    else:
        # Missing parsed declarations have reviewed parent or legacy-POM Apache
        # licenses. These exact coordinates are not a wildcard fallback.
        inherited={'com.google.auto.value:auto-value-annotations:1.6.3','com.google.guava:listenablefuture:1.0','com.google.guava:failureaccess:1.0.2','com.google.guava:guava:33.3.1-android','com.google.guava:listenablefuture:9999.0-empty-to-avoid-conflict-with-guava','com.google.zxing:core:3.5.4','javax.inject:javax.inject:1','org.xerial:sqlite-jdbc:3.54.1.0'}
        assert coordinate in inherited or any('Apache' in str(x) for x in declared), (coordinate,declared)
        assert coordinate=='androidx.camera:camera-core:1.6.2' or all('Apache' in str(x) for x in declared), 'Review additional declared licenses'
        license_name='Apache-2.0'; docs=[apache]
    if coordinate=='androidx.camera:camera-core:1.6.2':
        license_name+=' AND BSD-3-Clause'; docs.append(libyuv)
    if group=='org.jetbrains.kotlin':
        if name=='kotlin-stdlib':
            for extra in ['gwt_license.txt','guava_license.txt','boost_LICENSE.txt','threetenbp_license.txt']:
                docs.append(source(f'kotlin-{version}-{extra}',f'Kotlin bundled {extra}'))
            # Origin attribution from the pinned upstream license/README.md;
            # these parts apply to JVM stdlib, unlike compiler/test-only licenses.
            docs.append(document(b'Kotlin JVM standard library includes code derived from GWT (Copyright 2007-08 Google Inc.), Guava (Copyright 2011 The Guava Authors), Boost special math functions (Copyright Eric Ford & Hubert Holin 2001), and ThreeTen backport (Copyright 2007-present Stephen Colebourne & Michael Nascimento Santos).\n',
                'Kotlin JVM bundled code origins',f'https://github.com/JetBrains/kotlin/blob/v{version}/license/README.md'))
            license_name+=' AND BSD-3-Clause AND BSL-1.0'
        elif name=='kotlin-reflect':
            docs.append(source(f'kotlin-{version}-protobuf_license.txt','Kotlin reflect bundled Protocol Buffers'))
            license_name+=' AND BSD-3-Clause'
    if group=='org.xerial': license_name+=' AND BSD-2-Clause'
    docs+=embedded
    # Content-addressed documents may be shared; retain one label per document.
    docs=list({d['id']:d for d in docs}.values())
    assert docs
    entries[coordinate]={'coordinate':coordinate,'name':name,'license':license_name,'sha256':artifact['sha256'],
        'source':root.findtext('m:url',default='',namespaces=ns),'documents':docs}

with tarfile.open(SOURCES/'simple-icons.tgz','r:gz') as archive:
    candidates=[n for n in archive.getnames() if n in ('package/LICENSE.md','package/LICENSE.txt','package/LICENSE')]
    assert len(candidates)==1
    simple=document(archive.extractfile(candidates[0]).read(),'Simple Icons CC0-1.0',downloaded['simple-icons.tgz']['source']+'!'+candidates[0])
svgl=document((ROOT/'outputs/SVGL-LICENSE.txt').read_bytes(),'SVGL MIT license','https://github.com/pheralb/svgl/blob/c0ec7ab121354ac1096b17b3aebbb293c8ce5600/LICENSE')
modifications=document('服务图标已由上游 SVG 转换为 Android VectorDrawable；Google 的渐变和滤镜在开发时渲染为透明 PNG。图标保留原色与比例，部分黑白标志按主题调整颜色，AWS 使用上游主题版本。品牌商标归各自权利人；使用图标不表示合作或背书。第三方许可不代表 Xallor 自身采用同一许可。\n'.encode(),
    '图标转换与品牌说明','scripts/android-brand-assets.py; outputs/图标来源.md')
assets=[
 {'coordinate':'asset:Simple Icons:16.36.0','name':'Simple Icons','license':'CC0-1.0','source':'https://github.com/simple-icons/simple-icons','documents':[simple,modifications]},
 {'coordinate':'asset:SVGL:c0ec7ab121354ac1096b17b3aebbb293c8ce5600','name':'SVGL','license':'MIT','source':'https://github.com/pheralb/svgl','documents':[svgl,modifications]},
]
(OUT/'catalog.json').write_text(json.dumps({'version':1,'components':entries,'androidAssets':assets,'prototypeAssets':assets},ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
(OUT/'provenance.json').write_text(json.dumps(provenance,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
print(f'Curated {len(entries)} runtime components, {len(assets)} asset sources, {len(list((OUT/"texts").glob("*.txt")))} unique documents.')
