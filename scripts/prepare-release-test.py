"""Sign a separate release APK copy with an ephemeral test key, never a publishing key."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apk', type=Path, default=ROOT/'app/build/outputs/apk/release/app-release-unsigned.apk')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    assert not any(output.iterdir()), 'Use an empty signing evidence directory'
    java = Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name == 'nt' else 'java')
    keytool = java.with_name('keytool.exe' if os.name == 'nt' else 'keytool')
    signer = Path(os.environ['ANDROID_HOME'])/'build-tools/36.0.0/lib/apksigner.jar'
    signed = output/'app-release-local-test.apk'
    temporary = ROOT/'.tools/tmp'
    temporary.mkdir(parents=True, exist_ok=True)
    report = dict(passed=False, publishingKeyUsed=False, scope='Ephemeral test signature only; original release payload preserved')
    def run(*command):
        result = subprocess.run([str(x) for x in command], capture_output=True, text=True,
                                encoding='utf-8', errors='replace', timeout=120)
        if result.returncode:
            raise RuntimeError(result.stderr)
        return result.stdout + result.stderr
    try:
        original = args.apk.read_bytes()
        report['unsignedSha256'] = hashlib.sha256(original).hexdigest()
        with tempfile.TemporaryDirectory(prefix='release-test-key-', dir=temporary) as folder:
            key = Path(folder)/'local-test.p12'
            run(keytool, '-genkeypair', '-keystore', key, '-storetype', 'PKCS12', '-alias', 'local-test',
                '-storepass', 'local-test-only', '-keypass', 'local-test-only', '-keyalg', 'RSA', '-keysize', '2048',
                '-validity', '2', '-dname', 'CN=Xallor ephemeral local testing,OU=Not for publication', '-noprompt')
            run(java, '-jar', signer, 'sign', '--ks', key, '--ks-pass', 'pass:local-test-only',
                '--ks-key-alias', 'local-test', '--out', signed, args.apk.resolve())
            verification = run(java, '-jar', signer, 'verify', '--verbose', '--print-certs', signed)
            (output/'signature-verification.log').write_text(verification, encoding='utf-8')
        with zipfile.ZipFile(args.apk) as source, zipfile.ZipFile(signed) as result:
            for name in source.namelist():
                assert source.read(name) == result.read(name), f'Signing altered packaged payload: {name}'
            assert all(n.startswith('META-INF/') for n in set(result.namelist())-set(source.namelist()))
            report['unchangedPayloadEntries'] = len(source.namelist())
        assert args.apk.read_bytes() == original
        report.update(passed=True, signedSha256=hashlib.sha256(signed.read_bytes()).hexdigest(), ephemeralKeyRemoved=True)
    finally:
        (output/'signature.json').write_text(json.dumps(report, indent=2)+'\n', encoding='utf-8')
        print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
