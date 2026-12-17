"""Create a source-only handoff archive with exact contents and no workstation state.

This is not a signing, secret-scanning or test-acceptance tool. Evidence/APKs/backend
runtime data are delivered separately. Rebuild the extracted source to verify it.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ROOT_FILES = ('.gitignore', '.gitattributes', 'README.md', 'build.gradle.kts', 'settings.gradle.kts',
              'gradle.properties', 'gradlew', 'gradlew.bat')
SOURCE_DIRS = ('.github', 'app', 'clients', 'core', 'device-tests', 'docs', 'extension', 'gradle',
               'outputs', 'protocol', 'provider', 'scripts', 'server', 'third-party')
EXCLUDED_DIRS = {'.git', '.gradle', '.kotlin', '.tools', '.idea', 'build', 'runtime',
                 'node_modules', '__pycache__', 'oh_modules', '.hvigor', '.preview', '.cxx'}
FORBIDDEN_SUFFIXES = {'.jks', '.keystore', '.p12', '.pfx', '.pem', '.key', '.secret', '.db',
                      '.sqlite', '.sqlite3', '.apk', '.aab', '.hap', '.hsp', '.app', '.p7b', '.cer', '.csr'}


def select_sources(root):
    root = root.resolve()
    paths = []
    for name in ROOT_FILES:
        path = root/name
        if not path.is_file() or path.is_symlink() or not path.resolve().is_relative_to(root):
            raise ValueError(f'Required source missing or linked: {name}')
        paths.append(path)
    for name in SOURCE_DIRS:
        directory = root/name
        if not directory.is_dir() or directory.is_symlink() or not directory.resolve().is_relative_to(root):
            raise ValueError(f'Required source directory missing or linked: {name}')
        for current, directories, files in os.walk(directory, followlinks=False):
            for entry in directories:
                child = Path(current)/entry
                if child.is_symlink() or not child.resolve().is_relative_to(root):
                    raise ValueError('Linked source directory requires explicit review')
            directories[:] = sorted(n for n in directories if n.lower() not in EXCLUDED_DIRS)
            for entry in sorted(files):
                path = Path(current)/entry
                if path.is_symlink() or not path.is_file() or not path.resolve().is_relative_to(root):
                    raise ValueError('Linked or non-regular source requires explicit review')
                lower = entry.lower()
                if lower in ('local.properties', '.ds_store', 'buildprofile.ets', 'oh-package-lock.json5') or lower.endswith(('.pyc', '.iml')):
                    continue
                if lower == '.env' or lower.startswith('.env.') or path.suffix.lower() in FORBIDDEN_SUFFIXES:
                    raise ValueError(f'Unexpected credential/runtime file in source: {path.relative_to(root).as_posix()}')
                paths.append(path)
    return sorted(paths, key=lambda p: p.relative_to(root).as_posix())


def package(root, output):
    root, output = root.resolve(), output.resolve()
    paths = select_sources(root)
    if output.exists() or output in paths:
        raise ValueError('Use a new archive path outside the source files')
    output.parent.mkdir(parents=True, exist_ok=True)
    descriptor, temporary = tempfile.mkstemp(prefix='.xallor-source-', suffix='.zip', dir=output.parent)
    os.close(descriptor)
    temporary = Path(temporary)
    rows = []

    def write(archive, name, data):
        info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
        info.create_system = 3
        info.external_attr = (0o100755 if name == 'gradlew' else 0o100644) << 16
        info.compress_type = zipfile.ZIP_DEFLATED
        archive.writestr(info, data, compresslevel=9)

    try:
        with zipfile.ZipFile(temporary, 'w') as archive:
            for path in paths:
                name = path.relative_to(root).as_posix()
                data = path.read_bytes()
                rows.append(dict(path=name, bytes=len(data), sha256=hashlib.sha256(data).hexdigest()))
                write(archive, name, data)
            manifest = dict(format=1, scope='Source and design references only; no build or test acceptance claim',
                            omitted=['local tools/caches', 'build outputs', 'runtime data', 'evidence', 'Git metadata'], files=rows)
            write(archive, 'SOURCE-PACKAGE.json', (json.dumps(manifest, indent=2, ensure_ascii=False)+'\n').encode('utf-8'))
        if select_sources(root) != paths:
            raise RuntimeError('Source inventory changed during packaging')
        for path, row in zip(paths, rows):
            with path.open('rb') as stream:
                if hashlib.file_digest(stream, 'sha256').hexdigest() != row['sha256']:
                    raise RuntimeError('Source changed during packaging')
        # Exclusive copy rather than replace: never overwrite another export.
        with temporary.open('rb') as source, output.open('xb') as target:
            import shutil
            shutil.copyfileobj(source, target)
        with output.open('rb') as stream:
            digest = hashlib.file_digest(stream, 'sha256').hexdigest()
        return dict(passed=True, files=len(rows), archive=str(output), sha256=digest,
                    buildVerified=False, secretScanPerformed=False)
    finally:
        temporary.unlink(missing_ok=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    print(json.dumps(package(ROOT, args.output), indent=2))
