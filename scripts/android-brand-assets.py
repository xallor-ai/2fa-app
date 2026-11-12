"""Convert pinned SVG paths to Android vectors; Google filters use a committed PNG.

Run render-google-brand.cjs before this development-only, network-free converter.
"""
import hashlib
import json
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT/'third-party/brand-assets'
ANDROID = 'http://schemas.android.com/apk/res/android'
ET.register_namespace('android', ANDROID)
def attr(name): return '{'+ANDROID+'}'+name
def tag(element): return element.tag.split('}')[-1]
def color(value):
    if value == 'none': return '#00000000'
    if value == 'white': return '#FFFFFF'
    if value == 'black': return '#000000'
    assert value.startswith('#') and len(value) in (4,7,9), value
    return '#'+''.join(c*2 for c in value[1:]) if len(value)==4 else value

def convert(path, night=False):
    source=ET.parse(path).getroot()
    x,y,width,height=map(float,source.attrib['viewBox'].split())
    assert x==y==0
    size=max(width,height)
    vector=ET.Element('vector',{attr('width'):'32dp',attr('height'):'32dp',
        attr('viewportWidth'):str(size),attr('viewportHeight'):str(size)})
    group=ET.SubElement(vector,'group',{attr('translateX'):str((size-width)/2),attr('translateY'):str((size-height)/2)})
    clips={e.attrib['id']:e for e in source.iter() if tag(e)=='clipPath'}
    def walk(node,parent,fill,rule):
        kind=tag(node)
        if kind in ('defs','title','desc'): return
        fill=node.attrib.get('fill',fill); rule=node.attrib.get('fill-rule',rule)
        assert not any(k in node.attrib for k in ('transform','filter','stroke','opacity')), path
        if kind in ('svg','g'):
            if kind=='g': parent=ET.SubElement(parent,'group')
            if 'clip-path' in node.attrib:
                ref=node.attrib['clip-path'];assert ref.startswith('url(#') and ref.endswith(')')
                clip=clips[ref[5:-1]];assert len(clip)==1 and tag(clip[0])=='rect'
                rect=clip[0];w=rect.attrib['width'];h=rect.attrib['height']
                assert rect.attrib.get('x','0')==rect.attrib.get('y','0')=='0'
                ET.SubElement(parent,'clip-path',{attr('pathData'):f'M0,0 H{w} V{h} H0 Z'})
            for child in node: walk(child,parent,fill,rule)
        elif kind=='path':
            ET.SubElement(parent,'path',{attr('pathData'):node.attrib['d'],
                attr('fillColor'):'#F5F7F8' if night else color(fill),
                attr('fillType'):'evenOdd' if rule=='evenodd' else 'nonZero'})
        else: raise ValueError(f'Unsupported SVG element {kind}: {path}')
    walk(source,group,'#000000','nonzero')
    return ET.tostring(vector,encoding='utf-8')+b'\n'

def main():
    manifest=json.loads((BASE/'sources.json').read_text())
    for item in manifest['sources']:
        assert hashlib.sha256((BASE/'sources'/item['file']).read_bytes()).hexdigest()==item['sha256'], item['file']
    outputs=[]
    for item in manifest['sources']:
        name=Path(item['file']).stem
        if name=='google': continue
        resource='amazonwebservices' if name.startswith('aws_') else name
        qualifier='drawable-night' if name=='aws_dark' else 'drawable'
        destination=ROOT/'app/src/main/res'/qualifier/f'brand_{resource}.xml'
        destination.parent.mkdir(exist_ok=True)
        destination.write_bytes(convert(BASE/'sources'/item['file']))
        outputs.append(destination)
        if name in ('github','notion'):
            night=ROOT/'app/src/main/res/drawable-night'/f'brand_{name}.xml'
            night.parent.mkdir(exist_ok=True);night.write_bytes(convert(BASE/'sources'/item['file'],night=True));outputs.append(night)
    image=ROOT/'app/src/main/res/drawable-nodpi/brand_google.png'
    assert image.is_file(), 'Run render-google-brand.cjs first'
    outputs.append(image)
    (BASE/'outputs.json').write_text(json.dumps({'version':1,'files':[
        {'path':p.relative_to(ROOT).as_posix(),'sha256':hashlib.sha256(p.read_bytes()).hexdigest()} for p in sorted(outputs)]},indent=2)+'\n')
    print(f'Generated/recorded {len(outputs)} resources for 13 brands including night variants')

if __name__=='__main__':main()
