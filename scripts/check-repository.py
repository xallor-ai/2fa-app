"""Check explicit module boundaries and the source/Git handoff boundary.

This narrow source-policy check is not a Kotlin/Gradle compiler, secret scanner,
test-result validator or security certification. It executes no builds.
"""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('source_package', ROOT/'scripts/package-source.py')
pack = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pack)

# Allowed direct production edges, not transitive test dependencies. Changing
# these contracts requires updating architecture.md and reviewing the new edge.
EDGES = {
    ':core:model': set(),
    ':core:otp': {':core:model'},
    ':core:import': {':core:model', ':core:otp'},
    ':core:crypto': set(),
    ':core:vault': {':core:crypto', ':core:model', ':core:otp'},
    ':core:backup': {':core:model', ':core:otp', ':core:crypto', ':core:vault', ':core:import'},
    ':core:account': {':protocol', ':core:model', ':core:crypto'},
    ':core:sync': {':core:vault', ':core:account', ':core:crypto'},
    ':core:account-client': {':protocol', ':core:sync'},
    ':protocol': set(),
    ':extension:profile': set(),
    ':extension:profile-storage': {':extension:profile', ':core:sync'},
    ':provider:github': {':extension:profile'},
    ':server': {':protocol'},
    ':app': {':core:'+name for name in ('model', 'otp', 'import', 'crypto', 'vault', 'backup', 'account', 'account-client', 'sync')}
            | {':extension:profile-storage', ':provider:github'},
    ':device-tests': set(),
}
NETWORK_MODULES = {':core:account-client', ':provider:github', ':server', ':app', ':device-tests'}
# URI/IDN are parsers and intentionally allowed in offline modules.
NETWORK = re.compile(r'\b(?:okhttp3\b|io\.ktor\b|java\.net\.(?!(?:URI|IDN)(?:\s|;|$))|javax\.net\b)')


def uncomment(text):
    # Only used for build declarations/import scanning, not to interpret Kotlin.
    return re.sub(r'/\*.*?\*/|(?m:^\s*//[^\n]*)', '', text, flags=re.S)


def check_structure(root):
    issues, graph = [], {}
    settings = uncomment((root/'settings.gradle.kts').read_text(encoding='utf-8'))
    included = set(re.findall(r'["\'](:[\w:-]+)["\']', settings))
    if included != EDGES.keys():
        issues.append('Settings modules differ from reviewed module policy')
    for module, allowed in EDGES.items():
        directory = root/module.lstrip(':').replace(':', '/')
        build = directory/'build.gradle.kts'
        if not build.is_file():
            issues.append(f'{module}: missing build file')
            continue
        text = uncomment(build.read_text(encoding='utf-8'))
        calls = list(re.finditer(r'\bproject\s*\(', text))
        declarations = list(re.finditer(r'\b(\w+)\s*\(\s*project\s*\(\s*["\'](:[\w:-]+)["\']\s*\)\s*\)', text))
        if len(calls) != len(declarations):
            issues.append(f'{module}: project dependency syntax needs explicit policy support')
        targets = set()
        for declaration in declarations:
            configuration, target = declaration.groups()
            if target not in EDGES:
                issues.append(f'{module}: unknown project {target}')
            if configuration.startswith(('test', 'androidTest')):
                continue
            if configuration not in {'api', 'implementation', 'runtimeOnly', 'compileOnly'}:
                issues.append(f'{module}: unsupported production configuration {configuration}')
            targets.add(target)
        graph[module] = targets
        for target in sorted(targets - allowed):
            issues.append(f'{module}: forbidden production dependency {target}')
        for path in sorted((directory/'src').rglob('*.kt')):
            # Unit/instrumentation sources have deliberately broader fixtures.
            if not any(part in {'main', 'profileEnabled', 'profileDisabled'} for part in path.relative_to(directory/'src').parts[:1]):
                continue
            body = uncomment(path.read_text(encoding='utf-8'))
            for line in body.splitlines():
                if not line.lstrip().startswith('import '):
                    continue
                if module not in {':app', ':device-tests'} and re.search(r'\bandroid(?:x)?\.', line):
                    issues.append(f'{path.relative_to(root).as_posix()}: Android import outside platform modules')
                if module not in NETWORK_MODULES and NETWORK.search(line):
                    issues.append(f'{path.relative_to(root).as_posix()}: network import in offline module')
    visiting, done = set(), set()

    def visit(module):
        if module in visiting:
            issues.append(f'Production dependency cycle through {module}')
            return
        if module in done:
            return
        visiting.add(module)
        for target in sorted(graph.get(module, set())):
            visit(target)
        visiting.remove(module)
        done.add(module)
    for module in sorted(graph):
        visit(module)
    return issues, {key: sorted(value) for key, value in sorted(graph.items())}

HARMONY = 'clients/harmony'
HARMONY_REQUIRED = ('build-profile.json5', 'hvigorfile.ts', 'oh-package.json5', 'hvigor/hvigor-config.json5', 'AppScope/app.json5',
                    'core/oh-package.json5', 'core/Index.ets', 'core/src/main/module.json5',
                    'entry/oh-package.json5', 'entry/src/main/module.json5')
# The portable core must stay free of platform APIs (kits, @ohos.*, @system.*), mirroring the Android-import
# ban on the JVM core modules: only the entry module may touch the operating system.
HARMONY_PLATFORM = re.compile(r"""(?:\bfrom\s*|\bimport\s*\(?\s*|\brequire\s*\(\s*)['"](?:@kit\.|@ohos\.|@system\.|@hms\.|node:)""")
HARMONY_SIGNING = re.compile(r'"(?:signingConfigs|storePassword|keyPassword|keyAlias|storeFile|certpath|profile)"\s*:\s*(?!\[\s*\])\S')


def check_harmony(root):
    base = root/HARMONY
    if not base.is_dir():
        return []
    issues = [f'{HARMONY}: missing {name}' for name in HARMONY_REQUIRED if not (base/name).is_file()]
    profile = base/'build-profile.json5'
    if profile.is_file() and HARMONY_SIGNING.search(profile.read_text(encoding='utf-8')):
        issues.append(f'{HARMONY}/build-profile.json5: signing material must not be committed')
    for path in sorted((base/'core'/'src').rglob('*')):
        if path.suffix in {'.ts', '.ets'} and HARMONY_PLATFORM.search(uncomment(path.read_text(encoding='utf-8'))):
            issues.append(f'{path.relative_to(root).as_posix()}: platform import in portable core')
    return issues

def check_git(root, sources):
    process = subprocess.run(['git', 'ls-files', '-z', '--cached', '--others', '--exclude-standard'],
                             cwd=root, capture_output=True, check=True)
    visible = set(process.stdout.decode('utf-8').split('\0')) - {''}
    allowed = sources | {'evidence/README.md'}
    issues = [f'Git-visible file outside source policy: {p}' for p in sorted(visible-allowed)]
    issues += [f'Source hidden from Git: {p}' for p in sorted(sources-visible)]
    return issues


def inspect(root):
    paths = pack.select_sources(root)
    rows = [dict(path=p.relative_to(root).as_posix(), bytes=p.stat().st_size,
                 sha256=hashlib.sha256(p.read_bytes()).hexdigest()) for p in paths]
    issues, graph = check_structure(root)
    issues += check_harmony(root)
    issues += check_git(root, {row['path'] for row in rows})
    return dict(format=1, passed=not issues, scope='Static declared module/import and Git/source boundary checks only',
                secretScanPerformed=False, functionalAcceptance=False, modules=graph, issues=issues,
                sourceTreeSha256=hashlib.sha256(json.dumps(rows, sort_keys=True, separators=(',', ':')).encode()).hexdigest(),
                files=rows)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    try:
        result = inspect(ROOT)
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        result = dict(passed=False, error=type(error).__name__, functionalAcceptance=False)
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(result, indent=2, ensure_ascii=False)+'\n', encoding='utf-8')
    print(json.dumps({k: v for k, v in result.items() if k not in {'files', 'modules'}}, indent=2))
    raise SystemExit(0 if result['passed'] else 1)
