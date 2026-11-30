"""Exercise retry policy with a fake wrapper, without network or Gradle."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
BASH = shutil.which('bash')
if os.name == 'nt':
    # Prefer Git Bash to the WindowsApps WSL launcher, on developer and CI hosts.
    git = shutil.which('git')
    candidates = (Path(git).parent.parent / 'bin/bash.exe', Path(git).parent / 'bash.exe') if git else ()
    BASH = next((str(path) for path in candidates if path.is_file()), None)


@unittest.skipUnless(BASH and Path(BASH).is_file(), 'Bash required')
class GradleRetryTest(unittest.TestCase):
    def run_case(self, message):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / 'gradlew').write_text(
                'echo attempt >> attempts\n'
                'if [ "$(wc -l < attempts)" -eq 1 ]; then\n'
                '  printf "%s\\n" "$TEST_FAILURE"\n  exit 7\nfi\n', encoding='utf-8')
            # Replace only the delay, preserving execution of the real policy.
            script = (ROOT / 'scripts/ci-gradle-retry.sh').read_text().replace(
                'sleep $((attempt * 25))', ':')
            (root / 'retry.sh').write_text(script, encoding='utf-8')
            result = subprocess.run([BASH, 'retry.sh', ':app:testReleaseUnitTest'], cwd=root,
                                    env={**os.environ, 'TEST_FAILURE': message}, capture_output=True, text=True)
            return result, len((root / 'attempts').read_text().splitlines())

    def test_test_failure_is_not_retried_into_a_green_build(self):
        result, attempts = self.run_case('There were failing tests. See the report at: file:///tests')
        self.assertEqual(7, result.returncode)
        self.assertEqual(1, attempts)

    def test_verification_failure_is_not_retried_even_with_network_noise(self):
        result, attempts = self.run_case('Dependency verification failed\nReceived status code 429 from server')
        self.assertEqual(7, result.returncode)
        self.assertEqual(1, attempts)

    def test_transport_throttling_can_retry(self):
        result, attempts = self.run_case('Could not GET artifact. Received status code 429 from server: Too Many Requests')
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(2, attempts)
