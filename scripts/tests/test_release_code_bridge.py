from pathlib import Path
import sys,uuid,unittest,smtplib
from email.message import EmailMessage
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from release_mail import SmtpInbox
from release_code_bridge import PendingCodeBroker

class CodeBridgeTest(unittest.TestCase):
    def setUp(self):
        self.inbox=SmtpInbox();self.case=uuid.uuid4().hex;self.email=self.case+'@xallor.test';self.broker=PendingCodeBroker(self.case,self.email,self.inbox)
    def tearDown(self):self.inbox.close()
    def request(self,sequence=1):return dict(caseId=self.case,sequence=sequence,email=self.email,purpose='REGISTER')
    def send(self):
        message=EmailMessage();message['From']='support@xallor.test';message['To']=self.email;message['Subject']='Xallor verification'
        message.set_content('Your Xallor register code: 123456\n')
        with smtplib.SMTP('127.0.0.1',self.inbox.port,timeout=5) as sender:sender.send_message(message)
    def test_wrong_case_identity_and_sequence_cannot_consume_actual_mail(self):
        self.send()
        for change in ({'caseId':uuid.uuid4().hex},{'email':'other@xallor.test'},{'purpose':'RESET'},{'sequence':2},{'sequence':True},{'extra':'unexpected'}):
            value=self.request();value.update(change)
            with self.subTest(change=change),self.assertRaises(ValueError):self.broker.deliver(value,timeout=.2)
        reply=self.broker.deliver(self.request(),timeout=1)
        self.assertEqual('123456',reply['code']);self.assertEqual(self.case,reply['caseId'])
        with self.assertRaises(ValueError):self.broker.deliver(self.request(),timeout=.1)
    def test_mail_timeout_closes_case_instead_of_misrouting_a_late_message(self):
        with self.assertRaises(TimeoutError):self.broker.deliver(self.request(),timeout=.1)
        self.send()
        with self.assertRaises(RuntimeError):self.broker.deliver(self.request(2),timeout=1)
    def test_successful_delivery_does_not_reuse_a_consumed_code(self):
        self.send();self.broker.deliver(self.request(),timeout=1)
        with self.assertRaises(TimeoutError):self.broker.deliver(self.request(2),timeout=.1)
