"""Admission checks for captured Android layout evidence, not UI execution."""
import re


def verify_layout_case(log, report, artifacts, case, height, scope, healthy):
    try:
        width, theme, scale = case.split('-')
        config_matches = (report.get('case') == case and report.get('widthDp') == int(width)
                          and abs(float(report.get('fontScale', -1))-float(scale)) < .01
                          and report.get('night') is (theme == 'dark')
                          and 0 < report.get('resourceHeightDp', 0) <= height)
    except (ValueError, TypeError):
        return False
    if scope not in ('home', 'pages') or not healthy or not config_matches:
        return False
    if (not re.search(r'OK \(1 test\)', log) or 'FAILURES' in log or 'INSTRUMENTATION_FAILED' in log
            or report.get('passed') is not True or report.get('proofVersion') != 3
            or report.get('publicFixtureFreshReset') is not True
            or report.get('issues') or report.get('failure')
            or report.get('requestedDisplayHeightDp') != height
            or report.get('liveBackendLoginVerified') is not False):
        return False
    if scope == 'home':
        return True
    observations = report.get('observations', [])
    required = [f'ui-layout-{case}-{page}.png' for page in
                ('login-password', 'login-code', 'register', 'transfer-qr', 'transfer-uri')]
    return (all(name in artifacts for name in required)
            and any(x.get('renderedQrDecoded') is True for x in observations)
            and any(x.get('publicSheetSecurityFlagRestored') is True for x in observations))
