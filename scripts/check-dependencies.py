"""Check dependency baseline policy and its agreement with reviewed runtime hashes.

This does not authenticate publishers, scan vulnerabilities, resolve dependencies
or execute Gradle. Actual strict Gradle builds/negative probes are separate evidence.
"""
import argparse
import hashlib
import json
from pathlib import Path, PureWindowsPath
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
MODULES = {'root', 'core', 'extension', 'provider', 'app', 'device-tests', 'protocol', 'server',
           'extension-profile', 'extension-profile-storage', 'provider-github'} | {
               'core-' + n for n in ('model', 'otp', 'import', 'crypto', 'vault', 'backup',
                                    'account', 'account-client', 'sync')}


def inspect(root, inventory=None):
    issues, checksums = [], {}
    path = root / 'gradle/verification-metadata.xml'
    tree = ET.parse(path).getroot()
    ns = {'v': 'https://schema.gradle.org/dependency-verification'}
    if tree.tag != '{'+ns['v']+'}verification-metadata':
        issues.append('Unexpected verification namespace')
    configs = tree.findall('v:configuration', ns)
    config = configs[0] if len(configs) == 1 else None
    if config is None or config.findtext('v:verify-metadata', namespaces=ns) != 'true':
        issues.append('POM/module metadata verification must be enabled')
    if config is None or config.findtext('v:verify-signatures', namespaces=ns) != 'false':
        issues.append('Checksum-only baseline must not introduce alternate signature trust')
    if config is not None and list(config.iterfind('v:trusted-artifacts/v:trust', ns)):
        issues.append('Artifact verification bypasses are not allowed')
    components = tree.findall('v:components/v:component', ns)
    if not components:
        issues.append('No verified components')
    for component in components:
        coordinate = ':'.join(component.attrib.get(k, '') for k in ('group', 'name', 'version'))
        if not all(component.attrib.get(k) for k in ('group', 'name', 'version')) or re.search(r'\+|latest\.|SNAPSHOT', coordinate, re.I):
            issues.append('Invalid or changing component coordinate')
        for artifact in component.findall('v:artifact', ns):
            name = artifact.attrib.get('name', '')
            hashes = artifact.findall('v:sha256', ns)
            if not name or '/' in name or '\\' in name or name in {'.', '..'}:
                issues.append('Artifact name must be a filename')
            if len(hashes) != 1 or list(hashes[0]) or not re.fullmatch('[0-9a-f]{64}', hashes[0].attrib.get('value', '')) or len(artifact) != 1:
                issues.append('Each artifact must have exactly one SHA256 and no alternative trust')
                continue
            key = (coordinate, name)
            if key in checksums:
                issues.append('Duplicate verified artifact')
            checksums[key] = hashes[0].attrib['value']
    lock_rows = []
    for mode in ('enabled', 'disabled'):
        directory = root / 'gradle/locks' / mode
        paths = list(directory.glob('*.lockfile'))
        if {p.stem for p in paths} != MODULES:
            issues.append(f'{mode}: missing or unexpected module locks')
        for lock in paths:
            entries = [s for s in lock.read_text(encoding='utf-8').splitlines() if s and not s.startswith('#')]
            if not entries or not any(s.startswith('empty=') for s in entries):
                issues.append('Incomplete lock state')
            for line in entries:
                key, separator, _ = line.partition('=')
                if not separator or (key != 'empty' and (len(key.split(':')) != 3 or re.search(r'\+|latest\.|SNAPSHOT', key, re.I))):
                    issues.append('Invalid or changing locked dependency')
            lock_rows.append(dict(path=lock.relative_to(root).as_posix(), sha256=hashlib.sha256(lock.read_bytes()).hexdigest()))
    # Runtime binaries have already been reviewed for the legal inventory;
    # corroborate their exact hashes instead of approving new hashes silently.
    catalog = json.loads((root/'third-party/catalog.json').read_text(encoding='utf-8'))['components']
    matched = set()
    if inventory is not None:
        graphs = json.loads(inventory.read_text(encoding='utf-8'))
        for artifacts in graphs.values():
            for a in artifacts:
                raw = a['file']
                name = PureWindowsPath(raw).name if '\\' in raw else Path(raw).name
                key = (a['coordinate'], name)
                if checksums.get(key) != a['sha256'] or catalog.get(a['coordinate'], {}).get('sha256') != a['sha256']:
                    issues.append('Runtime hash differs from verification metadata or reviewed catalog')
                else:
                    matched.add(key)
    return dict(passed=not issues, issues=sorted(set(issues)), components=len(components), artifacts=len(checksums),
                locks=lock_rows, reviewedRuntimeArtifactsMatched=len(matched),
                verificationMetadataSha256=hashlib.sha256(path.read_bytes()).hexdigest(),
                scope='Source policy/runtime hash agreement only; no publisher authentication or Gradle/device execution')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--inventory', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    try:
        report = inspect(ROOT, args.inventory)
    except (OSError, ValueError, KeyError, ET.ParseError) as error:
        report = dict(passed=False, issues=[type(error).__name__])
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, indent=2)+'\n', encoding='utf-8')
    print(json.dumps({k:v for k,v in report.items() if k != 'locks'}, indent=2))
    raise SystemExit(0 if report['passed'] else 1)
