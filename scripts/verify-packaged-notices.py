"""Verify notices and source material inside the actual APK/server ZIP, not just build directories."""
from pathlib import Path
import argparse, hashlib, io, json, zipfile

root=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser()
parser.add_argument('--apk',type=Path)
parser.add_argument('--apk-variant',choices=('debug','release'),default='debug')
parser.add_argument('--server',type=Path)
parser.add_argument('--inventory',type=Path,default=root/'build/reports/third-party/inventory.json')
parser.add_argument('--output',type=Path,required=True)
args=parser.parse_args()
assert args.apk or args.server
inventory=json.loads(args.inventory.read_text(encoding='utf-8'))
catalog=json.loads((root/'third-party/catalog.json').read_text(encoding='utf-8'))
reports=[]
def check(path,graph,android):
    with zipfile.ZipFile(path) as archive:
        names=archive.namelist()
        indexes=[n for n in names if n.endswith('/legal/notices.json')]
        assert len(indexes)==1
        prefix=indexes[0].removesuffix('notices.json')
        data=json.loads(archive.read(indexes[0]))
        entries=data['components']; assert data['version']==1
        expected={a['coordinate'] for a in inventory[graph]}
        if android: expected|={a['coordinate'] for a in catalog['androidAssets']}
        assert len(entries)==len(expected) and {a['coordinate'] for a in entries}==expected
        reviewed=dict(catalog['components'])
        if android: reviewed.update({a['coordinate']:a for a in catalog['androidAssets']})
        for entry in entries: assert entry==reviewed[entry['coordinate']], 'Packaged component lost or changed reviewed notices'
        docs={d['id'] for a in entries for d in a['documents']}
        for digest in docs: assert hashlib.sha256(archive.read(prefix+f'texts/{digest}.txt')).hexdigest()==digest
        assert {n.removeprefix(prefix+'texts/').removesuffix('.txt') for n in names if n.startswith(prefix+'texts/') and n.endswith('.txt')}==docs
        source=False
        if not android:
            source_data=json.loads(archive.read(prefix+'sources/manifest.json'))
            raw=archive.read(prefix+'sources/'+source_data['file'])
            assert hashlib.sha256(raw).hexdigest()==source_data['sha256']
            with zipfile.ZipFile(io.BytesIO(raw)) as sources:
                assert 'jakarta/mail/Session.java' in sources.namelist()
                assert any(n.startswith('org/eclipse/angus/mail/') and n.endswith('.java') for n in sources.namelist())
            source=True
            for artifact in inventory[graph]:
                match=[n for n in names if n.endswith('/lib/'+Path(artifact['file']).name)]
                assert len(match)==1 and hashlib.sha256(archive.read(match[0])).hexdigest()==artifact['sha256']
        return {'artifact':path.name,'runtimeGraph':graph,'sha256':hashlib.sha256(path.read_bytes()).hexdigest(),'components':len(entries),
            'documents':len(docs),'allTextsVerified':True,'exactRuntimeGraph':True,'mailSourceArchiveVerified':source}
if args.apk: reports.append(check(args.apk,f':app:{args.apk_variant}RuntimeClasspath',True))
if args.server: reports.append(check(args.server,':server:runtimeClasspath',False))
args.output.parent.mkdir(parents=True,exist_ok=True)
args.output.write_text(json.dumps({'passed':True,'artifacts':reports},indent=2)+'\n',encoding='utf-8')
print(json.dumps(reports,indent=2))
