from pathlib import Path
import sys,tempfile,unittest,json,subprocess
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from release_account_runner import AccountRun,finish_report,validate_account_proof,validate_recovery_proof,verified_file
from unittest.mock import Mock,patch
from types import SimpleNamespace

class ReleaseAccountRunnerTest(unittest.TestCase):
    def test_native_cleanup_escalates_without_hiding_business_failure_or_skipping_diagnostics(self):
        for terminate_error in (OSError('termination refused'),None):
            with self.subTest(terminate_error=terminate_error),tempfile.TemporaryDirectory() as temp:
                root=Path(temp);run=AccountRun.__new__(AccountRun)
                run.device=Mock();run.environment=Mock();run.report={}
                primary=ValueError('private primary business failure')
                run.device.read_driver_json.side_effect=primary
                run.device.call.side_effect=OSError('guest cleanup failed')
                native=Mock();native.poll.return_value=None
                native.terminate.side_effect=terminate_error
                native.wait.side_effect=subprocess.TimeoutExpired('native instrumentation',5)
                native.kill.side_effect=lambda:setattr(native.poll,'return_value',0)
                logfile=root/'native.log';diagnostic=root/'native-launch-diagnostics.json'
                def launch(*args,**kwargs):
                    kwargs['stdout'].write('System did not report a successful launch\n')
                    return native
                def collect(*args):diagnostic.write_text('safe diagnostic')
                with patch('release_account_runner.subprocess.Popen',side_effect=launch), \
                     patch('release_account_runner.collect_launch_failure',side_effect=collect):
                    with self.assertRaises(Exception) as failure:
                        run.instrument_with_mail('ReleaseAccountUiTest',logfile,Mock(),'public-case')
                self.assertIs(primary,failure.exception)
                self.assertEqual(0,native.poll());self.assertTrue(diagnostic.exists())
                self.assertTrue(run.report['instrumentationCleanupErrors'])
                self.assertNotIn('private primary',json.dumps(run.report))
    def test_existing_driver_is_a_preflight_failure_and_never_claimed_or_installed(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            args=SimpleNamespace(sdk=root,java=root/'java',avd='xallor_tls_fixture',
                app_apk=root/'app.apk',driver_apk=root/'driver.apk',server_distribution=root/'server.zip',
                app_apk_sha256='a'*64,driver_apk_sha256='b'*64,server_distribution_sha256='c'*64)
            for name in ('app.apk','driver.apk','server.zip'):(root/name).write_bytes(b'fixture')
            run=AccountRun(args,root,root/'private');run.device=Mock()
            run.device.packages.return_value={'package:com.xallor.device.tests'}
            with patch('release_account_runner.verified_file',side_effect=lambda p,_:p), \
                 patch('release_account_runner.verify_identity'),patch('release_account_runner.digest',return_value='0'*64), \
                 patch('release_account_runner.AccountEnvironment'),patch('release_account_runner.AccountFixture'), \
                 patch('release_account_runner.x509'),patch('release_account_runner.IsolatedAdb'):
                with self.assertRaisesRegex(RuntimeError,'existing independent driver'):run.execute()
            self.assertEqual('driver-preflight',run.phase)
            self.assertFalse(run.driver_owned);run.device.call.assert_not_called()

    def test_failure_report_keeps_safe_stage_without_exception_message(self):
        run=AccountRun.__new__(AccountRun);run.report={'passed':False};run.phase='certificate-preflight'
        run.report.update(failureType='RuntimeError',failurePhase=run.phase)
        run.report.pop('failureMessage',None)
        self.assertEqual('certificate-preflight',run.report['failurePhase']);self.assertNotIn('message',run.report)
    def test_parent_scope_does_not_describe_protected_optional_case_as_lock_off(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);run=AccountRun(SimpleNamespace(sdk=root),root,root/'private')
            self.assertNotIn('app lock OFF',run.report['scope'])
            self.assertEqual('OFF',run.report['baselineAppLock'])
            self.assertEqual('Read each optional native case proof for its own lock/sync conditions',run.report['optionalScope'])
    def test_pin_cleanup_failure_does_not_skip_other_owned_resources(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);run=AccountRun.__new__(AccountRun);run.output=root
            run.report={'passed':False};run.server=Mock();run.server.process=None;run.ime=None;run.device=Mock()
            run.environment=Mock();run.environment.tree=Mock();run.environment.report={}
            run.product_owned=False;run.driver_owned=False
            run.credential=Mock();run.credential.restore.side_effect=RuntimeError('Controlled PIN cleanup failure')
            run.fixture=Mock();run.fixture.process=None;run.fixture.front.certificate_mode='valid';run.fixture.front.counts.return_value={}
            run.fixture.secret=root/'absent-secret';run.fixture.certificates=Mock(valid_key=root/'absent1',wrong_san_key=root/'absent2',untrusted_key=root/'absent3')
            oracle=Mock();run.oracles=[oracle]
            run.close()
            self.assertIn('credential:RuntimeError',run.report['cleanupErrors'])
            oracle.close.assert_called_once();run.environment.close.assert_called_once();run.server.close.assert_called_once();run.fixture.close.assert_called_once()
    def test_failure_cleanup_restores_fixture_trust_before_oracle_logout(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);run=AccountRun.__new__(AccountRun)
            run.environment=None;run.server=None;run.ime=None;run.report={'passed':False};run.output=root
            fixture=Mock();run.fixture=fixture;fixture.process=None;fixture.secret=root/'absent.secret'
            fixture.certificates=Mock(valid_key=root/'absent1',wrong_san_key=root/'absent2',untrusted_key=root/'absent3')
            fixture.front.certificate_mode='wrong-san';fixture.front.counts.return_value={}
            calls=[]
            def restore(mode):calls.append('restore');fixture.front.certificate_mode=mode
            fixture.front.set_certificate.side_effect=restore
            oracle=Mock();run.oracles=[oracle]
            def logout():
                calls.append('logout')
                if fixture.front.certificate_mode!='valid':raise RuntimeError('Invalid fixture trust')
            oracle.close.side_effect=logout
            run.close()
            self.assertEqual(['restore','logout'],calls);self.assertEqual([],run.report['cleanupErrors'])
            fixture.close.assert_called_once()
    def test_unowned_product_cannot_be_stopped_or_reinstalled(self):
        run=AccountRun.__new__(AccountRun);run.product_owned=False;run.device=Mock()
        with self.assertRaises(RuntimeError):run.reinstall_product()
        self.assertFalse(run.device.mock_calls)
    def test_fresh_recovery_needs_negative_unlock_and_cold_proof(self):
        case='a'*32
        good=dict(passed=True,caseId=case,mode='email-recovery',driverUid=10101,appUid=10102,firstPid='300',secondPid='301',appLock=False,
            appDebuggable=False,productPrivateFilesRead=False,productionDebugHooksUsed=False,credentialsRecorded=False,
            freshLocalTokensEmpty=True,syncEnabledAfterRecovery=True,cloudTokenAndIndependentOtpRestored=True,coldAccountAndOtpPersisted=True,
            wrongEmailCodeRejected=True,emailIdentityAloneKeptTokensEmpty=True,wrongUnlockKeptTokensEmpty=True)
        validate_recovery_proof(good,'email-recovery',case,1,'OK (1 test)')
        for changes in ({'wrongUnlockKeptTokensEmpty':False},{'emailIdentityAloneKeptTokensEmpty':'true'},{'secondPid':'300'},{'caseId':'b'*32},{'appUid':10101}):
            with self.subTest(changes=changes),self.assertRaises(ValueError):validate_recovery_proof(good|changes,'email-recovery',case,1,'OK (1 test)')
    def test_failed_cleanup_cannot_produce_success_exit(self):
        with tempfile.TemporaryDirectory() as temp:
            output=Path(temp)
            self.assertEqual(1,finish_report({'passed':False,'cleanupErrors':['emulator:RuntimeError']},output))
            self.assertFalse(json.loads((output/'report.json').read_text())['passed'])
    def test_truthy_fields_and_same_pid_are_not_native_success(self):
        good={key:True for key in ('passed','registeredWithActualSmtp','defaultSyncEnabled','realCloudRowReadBack','coldAccountAndOtpPersisted','passwordLoginAndSyncVerified')}
        good.update(productPrivateFilesRead=False,appDebuggable=False,productionDebugHooksUsed=False,credentialsRecorded=False,firstPid=100,secondPid=101)
        validate_account_proof(good,1,'OK (1 test)')
        for changes in ({'passed':'true'},{'appDebuggable':0},{'secondPid':100},{'firstPid':True}):
            with self.subTest(changes=changes),self.assertRaises(ValueError):validate_account_proof(good|changes,1,'OK (1 test)')
        for count,text in ((0,'OK (1 test)'),(1,'FAILURES!!! OK (1 test)')):
            with self.assertRaises(ValueError):validate_account_proof(good,count,text)
    def test_artifact_digest_mismatch_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/'app.apk';path.write_bytes(b'not-the-approved-apk')
            with self.assertRaises(ValueError):verified_file(path,'0'*64)
