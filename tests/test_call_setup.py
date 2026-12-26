"""Extension-to-extension calls: choices made while it is still ringing, and readable failures."""
import json, tempfile, time, unittest
from pathlib import Path
from android_phone import Bridge
from app.sip_server import Registrar, SipServer
from client import call_failure
from test_android_bridge import FakePcm

class CallSetup(unittest.TestCase):
    def setUp(self):
        self.users={'1201':{'secret':'a'},'1202':{'secret':'b'},'1203':{'secret':'c'}}
        self.srv=SipServer(Registrar(self.users.get),port=0,transports=('UDP',));self.port=self.srv.start()['UDP']
        self.tmp=tempfile.TemporaryDirectory();self.phones={}
        for u in ('1201','1202'):
            x=self.phones[u]=Bridge(str(Path(self.tmp.name)/u),FakePcm)
            self.send(u,'connect',dict(host='127.0.0.1',port=self.port,user=u,password=self.users[u]['secret'],domain='NexusLink',transport='UDP',record=False))
        self.wait(lambda:self.states()==['ready','ready'])
    def tearDown(self):
        for x in self.phones.values():x.shutdown()
        self.srv.stop();self.tmp.cleanup()
    def send(self,u,name,*args):self.phones[u].submit(name,json.dumps(args))
    def snap(self,u):return json.loads(self.phones[u].snapshot())
    def states(self):return [self.snap(u)['state'] for u in ('1201','1202')]
    def wait(self,pred):
        end=time.monotonic()+8
        while time.monotonic()<end:
            if pred():return
            time.sleep(.03)
        self.fail(str([self.snap(u) for u in self.phones]))
    def test_mute_and_record_before_answer(self):
        self.send('1201','dial','1202');self.wait(lambda:self.states()==['dialing','ringing'])
        self.assertEqual(self.snap('1202')['peer'].split('@')[0].replace('sip:',''),'1201')
        self.send('1201','mute',True);self.send('1201','record',True)
        s=self.snap('1201');self.assertTrue(s['muted'] and s['recording'])
        self.send('1202','answer');self.wait(lambda:self.states()==['active','active'])
        self.wait(lambda:self.snap('1201')['muted'] and self.snap('1201')['recording'])
        self.send('1201','mute',False);self.wait(lambda:not self.snap('1201')['muted'])
        self.send('1201','hold');self.wait(lambda:self.snap('1201')['held']);self.send('1201','hold');self.wait(lambda:not self.snap('1201')['held'])
        self.send('1201','dtmf','5');time.sleep(.3)
        self.send('1201','hangup');self.wait(lambda:self.states()==['ready','ready'])
        self.assertTrue(self.snap('1201')['calls'][0]['recording'])
        # The next call starts with normal settings.
        self.send('1201','dial','1202');self.wait(lambda:self.states()==['dialing','ringing'])
        s=self.snap('1201');self.assertFalse(s['muted'] or s['recording'])
        self.send('1201','hangup');self.wait(lambda:self.states()==['ready','ready'])
    def test_failures_are_readable(self):
        self.send('1201','dial','1203');self.wait(lambda:'呼叫失败' in self.snap('1201')['detail'] and self.snap('1201')['state']=='ready')
        self.assertIn('对方未注册',self.snap('1201')['detail']);self.assertIn('480',self.snap('1201')['calls'][0]['state'])
        self.assertEqual(call_failure(RuntimeError('SIP INVITE 失败：486 SIP/2.0 486 Busy Here')),'对方正忙（SIP 486）')
        self.assertEqual(call_failure(RuntimeError('其他错误')),'其他错误')
if __name__=='__main__':unittest.main()
