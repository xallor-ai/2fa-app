"""Validate Actions syntax/expressions with a pinned actionlint, not YAML parsing alone.

Installs only its verified executable under .tools. No actions, workflow commands,
shellcheck or pyflakes are executed. This is not proof that remote CI jobs ran.
"""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import platform
import subprocess
import tarfile
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
VERSION = '1.7.7'
ARCHIVES = {
    'Windows': ('windows_amd64.zip', '7f12f1801bca3d480d67aaf7774f4c2a6359a3ca8eebe382c95c10c9704aa731'),
    'Linux': ('linux_amd64.tar.gz', '023070a287cd8cccd71515fedc843f1985bf96c436b7effaecce67290e7e0757'),
}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def executable():
    host = platform.system()
    if host not in ARCHIVES or platform.machine().lower() not in ('amd64', 'x86_64'):
        raise RuntimeError('Pinned workflow checker supports Windows/Linux x86_64')
    suffix, expected = ARCHIVES[host]
    name = f'actionlint_{VERSION}_{suffix}'
    url = f'https://github.com/rhysd/actionlint/releases/download/v{VERSION}/{name}'
    folder = ROOT/'.tools'/f'actionlint-{VERSION}-{host.lower()}'
    folder.mkdir(parents=True, exist_ok=True)
    archive = folder/name
    if not archive.exists():
        with urllib.request.urlopen(url, timeout=60) as response:
            data = response.read(16 * 1024 * 1024 + 1)
        if len(data) > 16 * 1024 * 1024 or digest(data) != expected:
            raise RuntimeError('Workflow checker archive checksum/size mismatch')
        with archive.open('xb') as file:
            file.write(data)
    data = archive.read_bytes()
    if digest(data) != expected:
        raise RuntimeError('Cached workflow checker archive differs from pinned checksum')
    binary_name = 'actionlint.exe' if host == 'Windows' else 'actionlint'
    if host == 'Windows':
        with zipfile.ZipFile(io.BytesIO(data)) as package:
            entries = [i for i in package.infolist() if i.filename == binary_name]
            if len(entries) != 1 or entries[0].file_size > 32 * 1024 * 1024:
                raise RuntimeError('Unexpected workflow checker executable entry')
            binary = package.read(entries[0])
    else:
        with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz') as package:
            entries = [i for i in package.getmembers() if i.name == binary_name]
            if len(entries) != 1 or not entries[0].isfile() or entries[0].size > 32 * 1024 * 1024:
                raise RuntimeError('Unexpected workflow checker executable entry')
            binary = package.extractfile(entries[0]).read()
    target = folder/binary_name
    if target.exists():
        if digest(target.read_bytes()) != digest(binary):
            raise RuntimeError('Installed workflow checker differs from verified archive')
    else:
        with target.open('xb') as file:
            file.write(binary)
    if host != 'Windows':
        target.chmod(0o755)
    return target, {'version': VERSION, 'archiveUrl': url, 'archiveSha256': expected,
                    'executableSha256': digest(binary)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--workflow', type=Path, action='append', help='Explicit file(s), including negative fixtures')
    args = parser.parse_args()
    output = args.output.resolve(); output.mkdir(parents=True, exist_ok=True)
    if any(output.iterdir()):
        raise RuntimeError('Use an empty workflow evidence directory')
    report = {'passed': False, 'shellCommandsExecuted': False, 'remoteJobsExecuted': False}
    try:
        files = [p.resolve() for p in args.workflow] if args.workflow else sorted(
            [*ROOT.glob('.github/workflows/*.yml'), *ROOT.glob('.github/workflows/*.yaml')])
        if not files or any(not p.is_file() for p in files):
            raise RuntimeError('Expected existing workflow files')
        report['files'] = [{'path': str(p), 'sha256': digest(p.read_bytes())} for p in files]
        tool, provenance = executable(); report['tool'] = provenance
        flags = subprocess.CREATE_NO_WINDOW if os.name == 'nt' else 0
        result = subprocess.run([str(tool), '-oneline', '-shellcheck=', '-pyflakes=', *map(str, files)],
            cwd=ROOT, capture_output=True, text=True, encoding='utf-8', timeout=60, creationflags=flags)
        (output/'actionlint.log').write_text(result.stdout+result.stderr, encoding='utf-8')
        if any(digest(p.read_bytes()) != row['sha256'] for p, row in zip(files, report['files'])):
            raise RuntimeError('Workflow changed during validation')
        report.update(passed=result.returncode == 0, exitCode=result.returncode)
    except Exception as error:
        report['failure'] = f'{type(error).__name__}: {error}'
        raise
    finally:
        (output/'result.json').write_text(json.dumps(report, indent=2)+'\n', encoding='utf-8')
        print(json.dumps(report, indent=2))
    return 0 if report['passed'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
