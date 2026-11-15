from pathlib import Path
import sys,unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from release_account_tls import validate_product_tls

class ProductTlsProofTest(unittest.TestCase):
    def test_negative_needs_actual_tls_alert_zero_forward_and_empty_cold_ui(self):
        p=dict(passed=True,caseId='a'*32,tlsMode='wrong-san',driverUid=10100,appUid=10101,firstPid='200',secondPid='201',
            appDebuggable=False,productPrivateFilesRead=False,productionDebugHooksUsed=False,credentialsRecorded=False,
            initialLocalTokensEmpty=True,networkFailureVisible=True,failedLoginKeptEmptyAndSignedOut=True,coldStateVerified=True)
        validate_product_tls(p,'wrong-san','a'*32,'OK (1 test)',0,0,{'SSLV3_ALERT_CERTIFICATE_UNKNOWN':1})
        validate_product_tls(p,'wrong-san','a'*32,'OK (1 test)',0,0,{},handshakes=1)
        validate_product_tls(p,'wrong-san','a'*32,'OK (1 test)',0,0,{},client_hellos=1)
        with self.assertRaises(ValueError):validate_product_tls(p|{'tlsMode':'untrusted'},'untrusted','a'*32,'OK (1 test)',0,0,{},handshakes=1)
        with self.assertRaises(ValueError):validate_product_tls(p|{'tlsMode':'untrusted'},'untrusted','a'*32,'OK (1 test)',0,0,{},client_hellos=1)
        for change in ({'coldStateVerified':False},{'networkFailureVisible':'true'},{'secondPid':'200'}):
            with self.assertRaises(ValueError):validate_product_tls(p|change,'wrong-san','a'*32,'OK (1 test)',0,0,{'SSLV3_ALERT_CERTIFICATE_UNKNOWN':1})
        for forwarded,alerts in ((0,{}),(1,{'SSLV3_ALERT_CERTIFICATE_UNKNOWN':1})):
            with self.assertRaises(ValueError):validate_product_tls(p,'wrong-san','a'*32,'OK (1 test)',forwarded,0,alerts)
