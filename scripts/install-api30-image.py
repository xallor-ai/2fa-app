"""Install pinned official API 30 AOSP image when SDK Manager's streaming download stalls.

Uses official HTTPS byte ranges, checks the catalog-pinned size/SHA1, and stages safe ZIP
extraction. Does not accept licenses, overwrite an installed image, or modify existing AVDs.
Run sdkmanager --list_installed after installation to verify SDK recognition.
"""
from concurrent.futures import ThreadPoolExecutor, as_completed
import argparse
import copy
import hashlib
import json
import re
from pathlib import Path
import stat
import time
import urllib.request
import zipfile
import xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]
SDK=ROOT/'.tools/android-sdk'
URL='https://dl.google.com/android/repository/sys-img/android/x86_64-30_r11.zip'
SIZE=676379777
SHA1='5e4de3946d46f88856c35efcc4d797b381456347'
CHUNK=4*1024*1024
PACKAGE='system-images;android-30;default;x86_64'


def local_metadata(catalog):
    """Use verified repository metadata, as the SDK installer does; never rewrite image properties."""
    namespaces=dict((prefix,uri) for _,(prefix,uri) in ET.iterparse(catalog,events=['start-ns']))
    repo=ET.parse(catalog).getroot()
    remote=next(e for e in repo if e.attrib.get('path')==PACKAGE)
    complete=remote.find('archives/archive/complete')
    assert complete is not None and complete.findtext('size')==str(SIZE)
    assert complete.findtext('checksum')==SHA1 and complete.findtext('url')==URL.rsplit('/',1)[1]
    assert remote.findtext('revision/major')=='11'
    license_id=remote.find('uses-license').attrib['ref']
    license_element=next(e for e in repo if e.tag=='license' and e.attrib.get('id')==license_id)
    accepted=(SDK/'licenses'/license_id).read_text().splitlines()
    # Match the installed SDK's TrimStringAdapter before License.getLicenseHash.
    value=re.sub(r'(?<=\s)[ \t]*','',license_element.text)
    value=re.sub(r'(?<!\n)\n(?!\n)',' ',value)
    value=re.sub(r' +',' ',value).strip()
    digest=hashlib.sha1(value.encode()).hexdigest()
    assert digest in [line.strip() for line in accepted], 'Catalog SDK license has not been accepted'
    type_prefix=remote.find('type-details').attrib['{http://www.w3.org/2001/XMLSchema-instance}type'].split(':')[0]
    common='http://schemas.android.com/repository/android/common/02'
    ET.register_namespace('common',common)
    ET.register_namespace('xsi','http://www.w3.org/2001/XMLSchema-instance')
    metadata=ET.Element('{'+common+'}repository',{'xmlns:'+type_prefix:namespaces[type_prefix]})
    local_license=copy.deepcopy(license_element);local_license.text=value
    metadata.append(local_license)
    local=ET.SubElement(metadata,'localPackage',{'path':PACKAGE,'obsolete':'false'})
    for child in remote:
        if child.tag in ('type-details','revision','display-name','uses-license','dependencies'):
            local.append(copy.deepcopy(child))
    return ET.tostring(metadata,encoding='utf-8',xml_declaration=True)


def owned(path):
    resolved=path.resolve()
    assert resolved.is_relative_to((ROOT/'.tools').resolve()), 'Path outside task tool directory'
    return resolved


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--workers',type=int,choices=(1,2,4),default=2)
    parser.add_argument('--catalog',type=Path,required=True,help='Official sys-img catalog containing the pinned package')
    args=parser.parse_args()
    # Reuse an existing accepted SDK license; this installer does not accept terms for the user.
    assert (SDK/'licenses/android-sdk-license').is_file(), 'Review the SDK license with sdkmanager first'
    metadata=local_metadata(args.catalog)
    downloads=owned(ROOT/'.tools/downloads/api30-r11');downloads.mkdir(parents=True,exist_ok=True)
    target=owned(SDK/'system-images/android-30/default/x86_64')
    assert not target.exists() or {p.name for p in target.iterdir()} <= {'.installer'}, 'Image already exists; do not replace'
    archive=downloads/'x86_64-30_r11.zip'
    def fetch(index):
        start=index*CHUNK;end=min(SIZE,start+CHUNK)-1
        part=downloads/f'{index:04}.part'
        if part.exists() and part.stat().st_size==end-start+1: return index
        temporary=downloads/f'{index:04}.partial'
        for attempt in range(3):
            try:
                request=urllib.request.Request(URL,headers={'Range':f'bytes={start}-{end}'})
                with urllib.request.urlopen(request,timeout=30) as response:
                    assert response.status==206
                    assert response.headers['Content-Range']==f'bytes {start}-{end}/{SIZE}'
                    remaining=end-start+1
                    with temporary.open('wb') as output:
                        while remaining:
                            block=response.read(min(65536,remaining))
                            if not block: raise IOError('Incomplete range')
                            output.write(block);remaining-=len(block)
                temporary.replace(part);return index
            except Exception:
                if attempt==2: raise
                time.sleep(attempt+1)
    count=(SIZE+CHUNK-1)//CHUNK
    with ThreadPoolExecutor(max_workers=args.workers) as pool:
        for done,future in enumerate(as_completed([pool.submit(fetch,i) for i in range(count)]),1):
            future.result()
            if done%8==0 or done==count: print(f'Ranges complete: {done}/{count}',flush=True)
    sha1=hashlib.sha1();sha256=hashlib.sha256()
    with archive.open('wb') as output:
        for i in range(count):
            with (downloads/f'{i:04}.part').open('rb') as source:
                for block in iter(lambda:source.read(1024*1024),b''):
                    output.write(block);sha1.update(block);sha256.update(block)
    assert archive.stat().st_size==SIZE and sha1.hexdigest()==SHA1, 'Official archive integrity check failed'
    staging=owned(SDK/'.temp/xallor-api30-r11-verified')
    assert not staging.exists(), 'Inspect the previous staging directory before retrying'
    staging.mkdir(parents=True)
    with zipfile.ZipFile(archive) as package:
        assert sum(info.file_size for info in package.infolist()) < 6*1024**3
        for info in package.infolist():
            path=Path(info.filename)
            assert not path.is_absolute() and path.parts[0]=='x86_64' and '..' not in path.parts
            assert not stat.S_ISLNK(info.external_attr >> 16)
            assert (staging/path).resolve().is_relative_to(staging)
        package.extractall(staging)
    source=owned(staging/'x86_64')
    properties=(source/'source.properties').read_text()
    assert 'AndroidVersion.ApiLevel=30' in properties.replace(' ','')
    assert 'SystemImage.Abi=x86_64' in properties.replace(' ','')
    (source/'package.xml').write_bytes(metadata)
    interrupted=owned(SDK/'.temp/xallor-api30-sdkmanager-interrupted')
    assert not interrupted.exists(), 'Previous interrupted operation already archived'
    if target.exists(): target.rename(interrupted)
    target.parent.mkdir(parents=True,exist_ok=True)
    try: source.rename(target)
    except Exception:
        if interrupted.exists() and not target.exists(): interrupted.rename(target)
        raise
    receipt={'url':URL,'size':SIZE,'sha1':sha1.hexdigest(),'sha256':sha256.hexdigest(),
             'target':str(target),'sourceProperties':properties,'catalogRevision':11,'sdkRecognitionVerified':False}
    (downloads/'receipt.json').write_text(json.dumps(receipt,indent=2),encoding='utf-8')
    print(json.dumps(receipt,indent=2),flush=True)


if __name__=='__main__': main()
