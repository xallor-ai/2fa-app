"""Check job-local prerequisites; actionlint separately validates full YAML syntax.

This deliberately reads only the repository's block-style jobs/steps/run layout,
not general YAML. No YAML dependency or workflow commands are executed.
"""
from pathlib import Path
import re
import shlex
import unittest


ROOT = Path(__file__).resolve().parents[2]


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
                re.match(r'bash (?:./gradlew|scripts/ci-gradle-retry\.sh)\s', cmd)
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

    def test_android_sdk_install_exports_cli_path_for_avdmanager(self):
        """Issue #6: ubuntu-latest may omit ANDROID_HOME/avdmanager; CI must self-contain."""
        path = ROOT / '.github/workflows/verify.yml'
        text = path.read_text(encoding='utf-8')
        self.assertIn('ANDROID_HOME: ${{ github.workspace }}/.tools/android-sdk', text)
        self.assertIn('ANDROID_AVD_HOME: ${{ github.workspace }}/.tools/android-user/avd', text)
        self.assertTrue((ROOT / 'scripts/ci-android-path.sh').is_file())
        self.assertTrue((ROOT / 'scripts/ci-create-avd.sh').is_file())
        for job, steps in jobs(path):
            if not job.startswith('android'):
                continue
            installs = [step for step in steps if any(
                'android-cli-23/cmdline-tools/bin/android' in cmd and 'sdk install' in cmd
                for cmd in commands(step))]
            if not installs:
                continue
            with self.subTest(job=job):
                self.assertTrue(any('. scripts/ci-android-path.sh' in cmd
                                    for step in installs for cmd in commands(step)),
                                'SDK install must export pinned cmdline-tools for later avdmanager steps')
        creates = [cmd for _, steps in jobs(path) for step in steps for cmd in commands(step)
                   if 'avdmanager create' in cmd or 'ci-create-avd.sh' in cmd]
        self.assertTrue(creates, 'Expected AVD create steps')
        self.assertTrue(all('ci-create-avd.sh' in cmd for cmd in creates),
                        'AVD create must go through scripts/ci-create-avd.sh')
        self.assertFalse(any('echo no | avdmanager create' in cmd for cmd in creates))


if __name__ == '__main__':
    unittest.main()
