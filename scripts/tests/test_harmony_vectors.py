from pathlib import Path
import subprocess
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT/'scripts/harmony-vectors.py'


class HarmonyVectorsTest(unittest.TestCase):
    def run_script(self, *arguments):
        return subprocess.run([sys.executable, str(SCRIPT), *arguments], cwd=ROOT, capture_output=True, text=True, timeout=300)

    def test_committed_vectors_equal_the_independent_python_recomputation(self):
        result = self.run_script()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('match', result.stdout)

    def test_vector_files_are_public_and_complete(self):
        import json
        otp = json.loads((ROOT/'protocol/vectors/otp/totp-v1.json').read_text(encoding='utf-8'))
        xale = json.loads((ROOT/'protocol/vectors/crypto/xale-v1.json').read_text(encoding='utf-8'))
        self.assertEqual(1, otp['format'])
        self.assertEqual(1, xale['format'])
        self.assertGreaterEqual(len(otp['totp']), 50)
        ids = [case['id'] for case in otp['totp']]
        self.assertEqual(len(ids), len(set(ids)))
        for algorithm in ('SHA1', 'SHA256', 'SHA512'):
            self.assertTrue(any(c['algorithm'] == algorithm and c['time'] == 59 for c in otp['totp']), algorithm)


if __name__ == '__main__': unittest.main()