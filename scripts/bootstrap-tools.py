"""Install isolated, checksum-verified build tools. No global PATH changes."""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import argparse
import hashlib
import os
import platform
import shutil
import subprocess
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / '.tools'
TOOLS.mkdir(exist_ok=True)


def install(name, url, checksum, algorithm, destination):
    archive = TOOLS / f'{name}.zip'
    actual = hashlib.new(algorithm, archive.read_bytes()).hexdigest() if archive.exists() else None
    if actual != checksum:
        print(f'Downloading {name}', flush=True)
        temporary = archive.with_suffix('.part')
        subprocess.run([shutil.which('curl.exe') or shutil.which('curl') or 'curl', '--fail', '--location', '--silent', '--show-error',
                        '--connect-timeout', '20', '--max-time', '600', '--speed-time', '30',
                        '--speed-limit', '1024', '--retry', '2', '--output', str(temporary), url], check=True)
        actual = hashlib.new(algorithm, temporary.read_bytes()).hexdigest()
        if actual != checksum:
            raise RuntimeError(f'{name}: checksum mismatch')
        temporary.replace(archive)
    target = TOOLS / destination
    marker = target / '.verified'
    if marker.exists() and marker.read_text().strip() != f'{algorithm}:{actual}\n{url}':
        raise RuntimeError('Installed tool marker differs from the pinned archive; review the directory before replacing it')
    if not marker.exists():
        target.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(archive) as z:
            for info in z.infolist():
                if not (target / info.filename).resolve().is_relative_to(target.resolve()):
                    raise RuntimeError('Tool archive escaped its destination')
            z.extractall(target)
            if os.name != 'nt':
                for info in z.infolist():
                    if info.external_attr >> 16 & 0o111:
                        (target / info.filename).chmod(0o755)
        marker.write_text(f'{algorithm}:{actual}\n{url}\n')
    print(f'Installed {name}: {target}', flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--android-cli-only', action='store_true',
                        help='Install the pinned SDK CLI only; CI supplies JDK and Gradle Wrapper')
    args = parser.parse_args()
    host = platform.system()
    if host not in ('Windows', 'Linux') or (host != 'Windows' and not args.android_cli_only):
        raise SystemExit('Full bootstrap supports Windows; CLI-only also supports Linux x86_64.')
    if platform.machine().lower() not in ('amd64', 'x86_64'):
        raise SystemExit('This tool bundle is pinned for x86_64 hosts.')
    xml = ET.fromstring(urllib.request.urlopen(
        'https://dl.google.com/android/repository/repository2-3.xml').read())
    sdk_url, sdk_expected = (
        ('commandlinetools-win-16111833_latest.zip', '57d04f2d75eb8e8fffc5000a987e5de4b5a63e9d') if host == 'Windows' else
        ('commandlinetools-linux-16111833_latest.zip', 'e025545c62a8e64c7559119566a569fb1dec5f60'))
    complete = next(e for e in xml.iter('complete') if e.findtext('url') == sdk_url)
    sdk_sha = complete.findtext('checksum')
    if sdk_sha != sdk_expected:
        raise RuntimeError('Pinned SDK tool checksum differs from the official repository')
    sdk_job = ('android-cli-23', f'https://dl.google.com/android/repository/{sdk_url}', sdk_sha, 'sha1', 'android-cli-23')
    if args.android_cli_only:
        install(*sdk_job)
        return
    jobs = [
        ('jdk17', 'https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.20.1%2B1/OpenJDK17U-jdk_x64_windows_hotspot_17.0.20.1_1.zip',
         'e53a79c3c3d86865bd7e787903884331068e71321714ffd44f145785affc7cb0', 'sha256', 'jdk'),
        ('gradle', 'https://services.gradle.org/distributions/gradle-9.3.1-bin.zip',
         'b266d5ff6b90eada6dc3b20cb090e3731302e553a27c5d3e4df1f0d76beaff06', 'sha256', 'gradle-9.3.1'),
        sdk_job,
    ]
    with ThreadPoolExecutor(max_workers=3) as pool:
        for future in [pool.submit(install, *job) for job in jobs]:
            future.result()


if __name__ == '__main__':
    main()
