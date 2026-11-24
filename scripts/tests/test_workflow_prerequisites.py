"""Check job-local prerequisites; actionlint separately validates full YAML syntax.

This deliberately reads only the repository's block-style jobs/steps/run layout,
not general YAML. No YAML dependency or workflow commands are executed.
"""
import ast
from functools import lru_cache
from pathlib import Path
import re
import shlex
import unittest


ROOT = Path(__file__).resolve().parents[2]
DEVICE_GATE = ("github.event_name == 'workflow_dispatch' || "
               "(github.event_name == 'push' && "
               "(github.ref == format('refs/heads/{0}', github.event.repository.default_branch) || "
               "startsWith(github.ref, 'refs/tags/')))")


@lru_cache(maxsize=None)
def script_dependencies(path, seen=frozenset()):
    """Follow local imports and literal child-script paths without importing runners.

    Include conditional imports/children so changing a suite cannot silently start
    depending on an ambient package. Dynamic nonliteral paths need manual review.
    """
    path = Path(path)
    if path in seen:
        return frozenset()
    seen = seen | {path}
    tree = ast.parse(path.read_text(encoding='utf-8-sig'))
    dependencies = set()
    children = set()
    for node in ast.walk(tree):
        names = ([alias.name for alias in node.names] if isinstance(node, ast.Import)
                 else [node.module or ''] if isinstance(node, ast.ImportFrom) else [])
        for name in names:
            top = name.split('.')[0]
            if top in ('psutil', 'cryptography'):
                dependencies.add(top)
            local = ROOT / 'scripts' / f'{top}.py'
            if local.is_file():
                children.add(local)
        if isinstance(node, ast.Constant) and isinstance(node.value, str) and node.value.endswith('.py'):
            local = ROOT / 'scripts' / Path(node.value).name
            if local.is_file():
                children.add(local)
    for child in children:
        dependencies.update(script_dependencies(child, seen))
    return frozenset(dependencies)


def installed_dependencies(command):
    if not re.match(r'python3? -m pip\s', command):
        return set()
    tokens = shlex.split(command)
    if not {'--isolated', 'install', '--require-hashes', '--only-binary=:all:'} <= set(tokens):
        return set()
    dependencies = set()
    for i, token in enumerate(tokens[:-1]):
        if token != '-r':
            continue
        requirement = tokens[i + 1]
        if requirement == 'scripts/requirements-crypto.txt':
            dependencies.update(('cryptography', 'psutil'))
        elif requirement == 'scripts/requirements-process.txt':
            dependencies.add('psutil')
    return dependencies


def jobs(path):
    text = path.read_text(encoding='utf-8').split('\njobs:\n', 1)[1]
    matches = list(re.finditer(r'^  ([\w-]+):\s*$', text, re.MULTILINE))
    if not matches:
        raise AssertionError(f'Expected block-style jobs in {path}')
    for index, match in enumerate(matches):
        end = matches[index + 1].start() if index + 1 < len(matches) else len(text)
        body = text[match.end():end]
        steps = re.split(r'^      - ', body, flags=re.MULTILINE)[1:]
        if not steps:
            raise AssertionError(f'Expected block-style steps in {path}:{match[1]}')
        yield match[1], steps


def commands(step):
    match = re.search(r'^(?:run:|        run:)\s*(.*)$', step, re.MULTILINE)
    if not match:
        return []
    value = match[1]
    if value in ('|', '|-', '>', '>-'):
        lines = []
        for line in step[match.end():].splitlines():
            if line and not line.startswith('          '):
                break
            lines.append(line[10:])
        value = '\n'.join(lines)
        if match[1].startswith('>'):
            value = value.replace('\n', ' ')
    return [line.strip() for line in value.replace('\\\n', ' ').splitlines()
            if line.strip() and not line.lstrip().startswith('#')]


def required(step):
    return not re.search(r'^        (?:if|continue-on-error):', step, re.MULTILINE)


class WorkflowPrerequisitesTest(unittest.TestCase):
    def test_all_python_runner_transitive_dependencies_are_prepared_in_the_same_job(self):
        for path in sorted(ROOT.glob('.github/workflows/*.y*ml')):
            for job, steps in jobs(path):
                installed = set()
                python_ready = False
                for step in steps:
                    if required(step) and re.search(r'uses: actions/setup-python@[0-9a-f]{40}(?:\s|$)', step):
                        python_ready = bool(re.search(r"python-version: ['\"]3\.12['\"]", step))
                    for command in commands(step):
                        if required(step):
                            added = installed_dependencies(command)
                            if added:
                                self.assertTrue(python_ready, f'{path.name}:{job}: setup Python before pip')
                                installed.update(added)
                        match = re.match(r'python3? (scripts/[\w-]+\.py)\b', command)
                        if match:
                            needed = script_dependencies(ROOT / match[1])
                        elif re.match(r'python3? -m unittest discover\b', command):
                            tokens = shlex.split(command)
                            pattern = tokens[tokens.index('-p') + 1] if '-p' in tokens else 'test*.py'
                            needed = set().union(*(script_dependencies(p) for p in (ROOT / 'scripts/tests').glob(pattern)))
                        else:
                            continue
                        with self.subTest(workflow=path.name, job=job, command=command):
                            self.assertFalse(needed - installed, f'Missing hash-pinned dependencies: {sorted(needed - installed)}')

    def test_device_jobs_are_gated_but_prs_keep_android_compile_test_and_lint(self):
        text = (ROOT / '.github/workflows/verify.yml').read_text(encoding='utf-8')
        self.assertRegex(text, r'(?m)^  workflow_dispatch:\s*$')
        bodies = re.split(r'^  ([\w-]+):\s*$', text.split('\njobs:\n', 1)[1], flags=re.MULTILINE)
        jobs_by_name = dict(zip(bodies[1::2], bodies[2::2]))
        self.assertIn('android-build', jobs_by_name, 'PRs need a dedicated Android build gate')
        self.assertIn('core', jobs_by_name)
        for name in ('android-build', 'core'):
            self.assertNotRegex(jobs_by_name[name], r'(?m)^    if:', f'{name} must run on PR/push')
        for name, body in jobs_by_name.items():
            if name not in ('android-build', 'core'):
                self.assertIn(f'    if: ${{{{ {DEVICE_GATE} }}}}', body, name)
        build = jobs_by_name['android-build']
        self.assertIn('profile: [true, false]', build)
        for task in (':app:assembleDebug', ':app:assembleDebugAndroidTest', ':device-tests:assembleDebug',
                     ':app:assembleRelease', ':app:testDebugUnitTest', ':app:testReleaseUnitTest',
                     ':app:lintDebug', ':app:lintRelease'):
            self.assertIn(task, build)
        self.assertNotIn('avdmanager', build)
        self.assertNotIn('system-images/', build)

    def test_release_ui_jobs_request_the_scoped_ime_configuration(self):
        callers=[]
        for path in sorted(ROOT.glob('.github/workflows/*.yml')):
            for job,steps in jobs(path):
                for step in steps:
                    for command in commands(step):
                        if not re.match(r'python3? scripts/android_emulator_tests\.py\b',command):
                            continue
                        tokens=shlex.split(command)
                        suite=tokens[tokens.index('--suite')+1] if '--suite' in tokens else 'local'
                        if suite not in ('release','release-lock','release-backup'):
                            continue
                        callers.append((path.name,job,suite))
                        with self.subTest(workflow=path.name,job=job,suite=suite):
                            self.assertIn('--show-ime-with-hardware-keyboard',tokens,
                                'Release UI driver requires the actual IME before dismissing it')
        self.assertTrue(callers)

    def test_settled_detail_edit_jobs_request_the_scoped_ime_configuration(self):
        callers=[]
        for path in sorted(ROOT.glob('.github/workflows/*.yml')):
            for job,steps in jobs(path):
                for step in steps:
                    for command in commands(step):
                        if not re.match(r'python3? scripts/android_emulator_tests\.py\b',command):
                            continue
                        tokens=shlex.split(command)
                        def option(name,default):
                            return tokens[tokens.index(name)+1] if name in tokens else default
                        if option('--suite','local') not in ('local','copy','groups') or option('--detail-input-mode','settled')!='settled':
                            continue
                        callers.append((path.name,job))
                        with self.subTest(workflow=path.name,job=job):
                            self.assertIn('--show-ime-with-hardware-keyboard',tokens,
                                'Settled editing requires real IME visibility under a restored configuration lease')
        self.assertTrue(callers)

    def test_r8_job_generates_inventory_before_packaged_notice_verification(self):
        steps = dict(jobs(ROOT / '.github/workflows/verify.yml'))['android-r8-account-network']
        consumers = [i for i, step in enumerate(steps)
                     if any(re.match(r'python3? scripts/verify-packaged-notices\.py\b', cmd)
                            for cmd in commands(step))]
        self.assertTrue(consumers, 'R8 packaged notice verification must remain enabled')
        for consumer in consumers:
            self.assertTrue(any(required(step) and any(
                re.match(r'bash ./gradlew\s', cmd)
                and 'thirdPartyInventory' in shlex.split(cmd) for cmd in commands(step))
                for step in steps[:consumer]),
                'R8 notice verifier needs an unconditional prior thirdPartyInventory task in its own job')

    def test_every_emulator_runner_job_installs_hash_pinned_dependencies_first(self):
        callers = []
        paths = sorted([*ROOT.glob('.github/workflows/*.yml'),
                        *ROOT.glob('.github/workflows/*.yaml')])
        for path in paths:
            for job, steps in jobs(path):
                consumers = [i for i, step in enumerate(steps)
                             if any(re.match(r'python3? scripts/android_emulator_tests\.py\b', cmd)
                                    for cmd in commands(step))]
                if not consumers:
                    continue
                callers.append((path.name, job))
                with self.subTest(workflow=path.name, job=job):
                    prior = steps[:min(consumers)]
                    installs = [i for i, step in enumerate(prior) if required(step) and any(
                        re.match(r'python3? -m pip\s', cmd)
                        and {'--isolated', 'install', '--require-hashes', '--only-binary=:all:'}
                        <= set(shlex.split(cmd))
                        and re.search(r'-r scripts/requirements-(?:crypto|process)\.txt(?:\s|$)', cmd)
                        for cmd in commands(step))]
                    self.assertTrue(installs, 'Emulator runner needs an earlier hash-pinned requirements install')
                    self.assertTrue(any(required(step)
                        and re.search(r'uses: actions/setup-python@[0-9a-f]{40}(?:\s|$)', step)
                        and re.search(r"^          python-version: ['\"]3\.12['\"]$", step, re.MULTILINE)
                        for step in prior[:installs[0]]),
                        'Pinned Python 3.12 setup must precede dependency installation')
        self.assertTrue(callers, 'Expected workflow callers of the emulator runner')


if __name__ == '__main__':
    unittest.main()
