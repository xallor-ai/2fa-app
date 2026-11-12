"""Fetch previously reviewed upstream license sources, rejecting changed content.

Maintenance only; normal Android/server builds use checked-in texts offline.
"""
from pathlib import Path
import base64, concurrent.futures, hashlib, json, urllib.request

ROOT=Path(__file__).resolve().parents[1]
target=ROOT/'.tools/third-party-sources'
target.mkdir(parents=True,exist_ok=True)
manifest=json.loads((ROOT/'third-party/source-manifest.json').read_text(encoding='utf-8'))

def fetch(row):
    name=row['name']; path=target/name
    assert Path(name).name==name
    if path.exists() and hashlib.sha256(path.read_bytes()).hexdigest()==row['sha256']: return name
    request=urllib.request.Request(row['source'],headers={'User-Agent':'Xallor-notice-audit'})
    with urllib.request.urlopen(request,timeout=30) as response: data=response.read(32_000_001)
    if len(data)>32_000_000: raise ValueError('License source too large')
    if 'api.github.com/repos/' in row['source']: data=base64.b64decode(json.loads(data)['content'])
    elif row['source'].endswith('format=TEXT'): data=base64.b64decode(data)
    if hashlib.sha256(data).hexdigest()!=row['sha256']: raise ValueError(f'Upstream changed: {name}; review before updating the manifest')
    if 'integrity' in row:
        assert 'sha512-'+base64.b64encode(hashlib.sha512(data).digest()).decode()==row['integrity']
    path.write_bytes(data)
    return name

with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
    for name in pool.map(fetch,manifest): print('Verified',name)
(target/'sources.json').write_text(json.dumps(manifest,indent=2)+'\n',encoding='utf-8')
