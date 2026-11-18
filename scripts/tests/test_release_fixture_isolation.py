from pathlib import Path
import sys,unittest,tempfile,zipfile,hashlib,io,subprocess
from unittest.mock import patch,Mock
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import release_account_fixture as subject

class FixtureIsolationTest(unittest.TestCase):
    def test_backend_terminate_refusal_still_kills_and_closes_other_resources(self):
        with tempfile.TemporaryDirectory() as folder:
            fixture=subject.AccountFixture.__new__(subject.AccountFixture)
            fixture.runtime=Path(folder).resolve();fixture.secret=fixture.runtime/'server.secret';fixture.secret.write_bytes(b'fixture')
            fixture.stream=io.StringIO();stream=fixture.stream
            fixture.front=Mock();fixture.inbox=Mock()
            process=Mock();process.poll.return_value=None
            process.terminate.side_effect=OSError('termination refused')
            process.wait.side_effect=subprocess.TimeoutExpired('owned backend',5)
            process.kill.side_effect=lambda:setattr(process.poll,'return_value',0)
            fixture.process=process
            with self.assertRaises(RuntimeError):fixture.close()
            self.assertEqual(0,process.poll());self.assertTrue(stream.closed)
            fixture.front.close.assert_called_once();fixture.inbox.close.assert_called_once()
            self.assertFalse(fixture.secret.exists())

    def test_unstoppable_backend_keeps_secret_and_still_closes_smtp(self):
        with tempfile.TemporaryDirectory() as folder:
            fixture=subject.AccountFixture.__new__(subject.AccountFixture)
            fixture.runtime=Path(folder).resolve();fixture.secret=fixture.runtime/'server.secret';fixture.secret.write_bytes(b'fixture')
            fixture.stream=io.StringIO();fixture.front=Mock();fixture.inbox=Mock()
            process=Mock();process.poll.return_value=None
            process.terminate.side_effect=OSError('termination refused')
            process.kill.side_effect=OSError('kill refused')
            process.wait.side_effect=subprocess.TimeoutExpired('owned backend',5)
            fixture.process=process
            with self.assertRaises(RuntimeError):fixture.close()
            process.kill.assert_called_once();self.assertTrue(fixture.secret.exists())
            fixture.inbox.close.assert_called_once()
    def test_jvm_injection_and_deployment_environment_is_not_inherited(self):
        source={'PATH':'keep','SystemRoot':'keep','JAVA_TOOL_OPTIONS':'-javaagent:unexpected.jar','_JAVA_OPTIONS':'unexpected','JDK_JAVA_OPTIONS':'unexpected','CLASSPATH':'unexpected','JAVA_OPTS':'unexpected','LD_PRELOAD':'unexpected','XALLOR_DATABASE':'outside','xallor_server_secret_file':'outside'}
        env=subject.production_environment(source)
        self.assertEqual({'PATH':'keep','SystemRoot':'keep'},env)
    def test_constructor_failure_removes_owned_secret_and_partial_private_keys(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);archive=root/'server.zip'
            with zipfile.ZipFile(archive,'w') as z:z.writestr('server/lib/server-0.1.0-dev.jar',b'construction-policy-fixture')
            digest=hashlib.sha256(archive.read_bytes()).hexdigest();runtime=root/'runtime'
            def broken(path):
                path.mkdir();(path/'valid.key').write_bytes(b'partial-test-key');raise RuntimeError('Controlled generator failure')
            with patch.object(subject,'create_certificates',side_effect=broken):
                with self.assertRaises(RuntimeError):subject.AccountFixture(archive,digest,runtime,root/'out',Path('unused-java'))
            self.assertFalse((runtime/'server.secret').exists());self.assertFalse((runtime/'certs/valid.key').exists())
    def test_cleanup_failure_does_not_skip_other_owned_resources(self):
        called=[]
        def first():called.append('first');raise RuntimeError('controlled')
        errors=subject.cleanup_steps([('first',first),('second',lambda:called.append('second'))])
        self.assertEqual(['first','second'],called);self.assertEqual(['first:RuntimeError'],errors)
