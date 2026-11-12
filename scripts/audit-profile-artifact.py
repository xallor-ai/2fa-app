"""Verify the optional profile implementation is present/absent in an actual APK's DEX files.

This is a packaging gate, not a device/offline behavior test. No APK or secret contents are printed.
"""
import argparse
import hashlib
import json
import re
import zipfile
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument('--mode', choices=['enabled', 'disabled'], required=True)
parser.add_argument('apk', type=Path)
args = parser.parse_args()
with zipfile.ZipFile(args.apk) as apk:
    dex = [apk.read(name) for name in apk.namelist() if re.fullmatch(r'classes\d*\.dex', name)]
if not dex or any(not value.startswith(b'dex\n') for value in dex):
    raise SystemExit('Expected a real APK with standard DEX entries')
required = [b'Lcom/xallor/profile/ProfileRuntime;', b'Lcom/xallor/profile/storage/ProfileCoordinator;',
            b'Lcom/xallor/github/GitHubProfileAdapter;']
present = [any(name in value for value in dex) for name in required]
any_optional = any(prefix in value for prefix in [b'Lcom/xallor/profile/', b'Lcom/xallor/github/'] for value in dex)
passed = all(present) if args.mode == 'enabled' else not any_optional
print(json.dumps({'mode': args.mode, 'apk': str(args.apk), 'sha256': hashlib.sha256(args.apk.read_bytes()).hexdigest(),
                  'dex_files': len(dex), 'expected_classes_present': present, 'optional_package_references': any_optional,
                  'passed': passed, 'scope': 'APK packaging only; no device behavior claimed'}, indent=2))
raise SystemExit(0 if passed else 1)
