import importlib.util
import os
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location('test_summary', Path(__file__).resolve().parents[1]/'test-summary.py')
summary = importlib.util.module_from_spec(spec)
spec.loader.exec_module(summary)


class SummaryTest(unittest.TestCase):
    def report(self, root, xml):
        path = root/'core/model/build/test-results/test/TEST-example.xml'
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(xml, encoding='utf-8')
        return path

    def test_partial_report_does_not_pass_full_module_request(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            self.report(root, '<testsuite tests="1"><testcase name="one"/></testsuite>')
            result = summary.summarize(root)
            self.assertFalse(result['passed'])
            self.assertTrue(any('server: no JUnit' in i for i in result['issues']))

    def test_zero_fake_count_and_hidden_failure_are_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            for xml in ('<testsuite tests="0"/>', '<testsuite tests="1"/>',
                        '<testsuite tests="1"><testcase><failure/></testcase></testsuite>',
                        '<testsuite tests="1" skipped="1"><testcase><skipped/></testcase></testsuite>',
                        '<testsuite tests="-1"/>', 'not XML'):
                self.report(root, xml)
                self.assertFalse(summary.summarize(root, ['core/model'])['passed'])

    def test_explicit_module_and_command_start_have_limited_scope(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            path = self.report(root, '<testsuite tests="1"><testcase name="one"/></testsuite>')
            os.utime(path, (1000, 1000))
            self.assertFalse(summary.summarize(root, ['core/model'], 1001)['passed'])
            result = summary.summarize(root, ['core/model'], 999)
            self.assertTrue(result['passed'])
            self.assertTrue(result['reportMtimeChecked'])
            self.assertFalse(result['functionalAcceptance'])
            self.assertFalse(summary.summarize(root, ['core/model'])['reportMtimeChecked'])
