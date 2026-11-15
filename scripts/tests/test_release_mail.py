from pathlib import Path
import sys,unittest,smtplib,socket,time
from email.message import EmailMessage
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from release_mail import SmtpInbox

class RealSmtpInboxTest(unittest.TestCase):
    def setUp(self):self.inbox=SmtpInbox()
    def tearDown(self):self.inbox.close()
    def send(self,email,purpose,code):
        message=EmailMessage();message['From']='support@xallor.test';message['To']=email;message['Subject']='Xallor verification'
        message.set_content('Your Xallor '+purpose.lower()+' code: '+code+'\nValid for 5 minutes. Do not share this code.\n')
        with smtplib.SMTP('127.0.0.1',self.inbox.port,timeout=5) as smtp:smtp.send_message(message)
    def test_actual_smtp_mime_message_is_scoped_and_consumed_once(self):
        self.send('a@example.test','REGISTER','123456')
        with self.assertRaises(TimeoutError):self.inbox.receive('b@example.test','REGISTER',timeout=.1)
        with self.assertRaises(TimeoutError):self.inbox.receive('a@example.test','LOGIN',timeout=.1)
        item=self.inbox.receive('a@example.test','REGISTER',timeout=1)
        self.assertEqual('123456',item.code);self.assertGreater(item.sequence,0)
        self.assertNotIn('123456',repr(item));self.assertNotIn('a@example.test',repr(item))
        with self.assertRaises(TimeoutError):self.inbox.receive('a@example.test','REGISTER',timeout=.1)
    def test_old_sequence_cannot_satisfy_a_new_pending_code_request(self):
        self.send('a@example.test','LOGIN','123456');first=self.inbox.receive('a@example.test','LOGIN',timeout=1)
        self.send('a@example.test','LOGIN','654321')
        second=self.inbox.receive('a@example.test','LOGIN',after_sequence=first.sequence,timeout=1)
        self.assertEqual('654321',second.code);self.assertGreater(second.sequence,first.sequence)
    def test_idle_smtp_client_does_not_prevent_close(self):
        peer=socket.create_connection(('127.0.0.1',self.inbox.port),timeout=2);peer.recv(1024)
        try:
            started=time.monotonic();self.inbox.close();self.assertLess(time.monotonic()-started,2)
        finally:peer.close()
