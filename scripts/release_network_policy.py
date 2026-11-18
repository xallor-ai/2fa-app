"""Pure release NSC and compiled resource binding gates; no trusted passed flags."""
from pathlib import PurePosixPath
import re


def inspect_network_policy(root):
    if not __debug__:raise RuntimeError('Network policy gate requires normal Python execution')
    assert root.tag=='network-security-config' and not root.attrib
    assert not (root.text or '').strip()
    assert len(root)==2 and sorted(n.tag for n in root)==['base-config','domain-config'], 'Unreviewed network policy elements'
    base=root.find('base-config');domain_config=root.find('domain-config')
    expected={'cleartextTrafficPermitted':'false'}
    assert base.attrib==expected and len(base)==0 and not (base.text or '').strip(), 'Unreviewed base network policy'
    assert domain_config.attrib==expected and len(domain_config)==1 and not (domain_config.text or '').strip(), 'Unreviewed domain network policy'
    domain=domain_config[0]
    assert domain.tag=='domain' and domain.attrib=={'includeSubdomains':'false'} and len(domain)==0
    assert (domain.text or '').strip()=='localhost', 'Expected exact explicit localhost policy'
    assert all(not (n.tail or '').strip() for n in (base,domain_config,domain))
    return dict(cleartextPermitted=False,explicitLocalhost='localhost',
                certificateTransparency='platform-default',encryptedClientHello='platform-default',trustAnchors='platform-default')


def resolve_network_policy(resources,reference,archive_names):
    if not __debug__:raise RuntimeError('Resource binding gate requires normal Python execution')
    assert re.fullmatch(r'@0x[0-9a-fA-F]{8}',reference or ''), 'Expected compiled NSC resource ID'
    resource_id=reference[1:].lower();lines=resources.splitlines();matches=[]
    for i,line in enumerate(lines):
        match=re.fullmatch(r'(\s*)resource (0x[0-9a-fA-F]{8}) (\S+)(?: .*)?',line)
        if match and match[2].lower()==resource_id:matches.append((i,len(match[1]),match[3]))
    assert len(matches)==1, 'NSC resource ID must resolve exactly once'
    start,indent,name=matches[0]
    assert re.fullmatch(r'(?:[^:\s]+:)?xml/[A-Za-z0-9_.]+',name), 'NSC must reference an XML resource'
    values=[]
    for line in lines[start+1:]:
        if not line.strip():continue
        if len(line)-len(line.lstrip())<=indent:break
        values.append(line)
    assert len(values)==1, 'Qualified or multiple NSC configurations require review'
    value=re.fullmatch(r'\s+\(\) \(file\) (\S+) type=XML\s*',values[0])
    assert value, 'NSC aliases and qualified configurations require review'
    path=value[1];parts=path.split('/')
    assert not PurePosixPath(path).is_absolute() and not any(p in ('','..','.') for p in parts)
    assert not any(c in path for c in ('\\',':','\x00')) and path.endswith('.xml'), 'Unsafe NSC resource path'
    assert archive_names.count(path)==1, 'Referenced NSC XML missing or duplicated in APK'
    return dict(resourceId=resource_id,resourceName=name,file=path,configuration='default')
