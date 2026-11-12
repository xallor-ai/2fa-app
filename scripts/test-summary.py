"""Summarize requested JVM reports; reject absent/empty/failed suites.

This does not execute tests or attest freshness. --started-after checks report
mtimes against the caller's command start. A copied report may have a new mtime;
bind logs, source hashes and reports separately for actual acceptance.
"""
import argparse
from datetime import datetime
from pathlib import Path
import json
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
MODULES = tuple('core/'+name for name in ('model', 'otp', 'import', 'crypto', 'vault', 'backup', 'account', 'account-client', 'sync')) + (
    'protocol', 'server', 'extension/profile', 'extension/profile-storage', 'provider/github')


def summarize(root, modules=MODULES, started_after=None):
    rows, issues = [], []
    for module in modules:
        if module not in MODULES:
            raise ValueError('Unknown JVM module')
        reports = sorted((root/module/'build/test-results/test').glob('TEST-*.xml'))
        if not reports:
            issues.append(f'{module}: no JUnit reports')
        for report in reports:
            name = report.relative_to(root).as_posix()
            try:
                suite = ET.parse(report).getroot()
                counts = {key: int(suite.attrib.get(key, 0)) for key in ('tests', 'failures', 'errors', 'skipped')}
                if suite.tag != 'testsuite' or any(n < 0 for n in counts.values()):
                    raise ValueError('Invalid suite')
                cases = list(suite.iter('testcase'))
                if counts['tests'] != len(cases) or counts['tests'] <= 0:
                    issues.append(f'{name}: zero tests or inconsistent testcase count')
                if any(counts[key] for key in ('failures', 'errors', 'skipped')) or any(
                    case.find(tag) is not None for case in cases for tag in ('failure', 'error', 'skipped')):
                    issues.append(f'{name}: failed, erroneous or skipped tests')
                if started_after is not None and report.stat().st_mtime < started_after:
                    issues.append(f'{name}: report predates requested command start')
                rows.append(dict(module=module, suite=suite.attrib.get('name'), **counts,
                                 timestamp=suite.attrib.get('timestamp'), report=name))
            except (ET.ParseError, ValueError, OSError):
                issues.append(f'{name}: unreadable or invalid JUnit XML')
    return dict(passed=not issues, requestedModules=list(modules), issues=issues,
                totals={key: sum(row[key] for row in rows) for key in ('tests', 'failures', 'errors', 'skipped')},
                suites=rows, reportMtimeChecked=started_after is not None,
                scope='Existing XML from requested modules only; not execution or freshness attestation',
                functionalAcceptance=False)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--module', action='append', choices=MODULES)
    parser.add_argument('--started-after', help='ISO 8601 command start including timezone')
    args = parser.parse_args()
    start = None
    if args.started_after:
        try:
            date = datetime.fromisoformat(args.started_after.replace('Z', '+00:00'))
            if date.tzinfo is None:
                raise ValueError('Timezone required')
            start = date.timestamp()
        except ValueError:
            parser.error('--started-after must include an ISO 8601 timezone')
    result = summarize(ROOT, args.module or MODULES, start)
    print(json.dumps(result, indent=2))
    raise SystemExit(0 if result['passed'] else 1)
