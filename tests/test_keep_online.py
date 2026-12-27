"""Staying reachable: keep-alive, network change, and starting before the network or server is ready."""
import json, socket, tempfile, time, unittest
from pathlib import Path
from fakes import Bridge
from app.sip_server import Registrar, SipServer
from test_android_bridge import FakePcm

class KeepOnline(unittest.TestCase):
    def setUp(self):
        self.users={'1201':{'secret':'a'},'1202':{'secret':'b'}};self.tmp=tempfile.TemporaryDirectory();self.phones={};self.srv=None
    def tearDown(self):
        for x in self.phones.values():x.shutdown()
        if self.srv:self.srv.stop()
        self.tmp.cleanup()
    def serve(self,port=0,transport='UDP'):
        self.registrar=Registrar(self.users.get);self.srv=SipServer(self.registrar,port=port,transports=(transport,));return self.srv.start()[transport]
    def phone(self,u,port,password=None,transport='UDP'):
        x=self.phones[u]=Bridge(str(Path(self.tmp.name)/u),FakePcm)
        self.send(u,'connect',dict(host='127.0.0.1',port=port,user=u,password=password or self.users[u]['secret'],domain='NexusLink',transport=transport,record=False))
    def send(self,u,name,*args):self.phones[u].submit(name,json.dumps(args))
    def snap(self,u):return json.loads(self.phones[u].snapshot())
    def wait(self,pred,limit=10):
        end=time.monotonic()+limit
        while time.monotonic()<end:
            if pred():return
            time.sleep(.03)
        self.fail(str([self.snap(u) for u in self.phones]))
    def ready(self,u):return self.snap(u)['state']=='ready'
    def call(self):
        self.send('1202','dial','1201');self.wait(lambda:self.snap('1201')['state']=='ringing')
        self.send('1202','hangup');self.wait(lambda:self.ready('1201') and self.ready('1202'))
    def test_network_change_and_keepalive(self):
        for transport in ('UDP','TCP'):
            with self.subTest(transport):
                port=self.serve(transport=transport)
                for u in self.users:self.phone(u,port,transport=transport)
                self.wait(lambda:self.ready('1201') and self.ready('1202'))
                p=self.phones['1201'].phone;old=p.client.sock
                self.send('1201','reconnect');self.wait(lambda:self.ready('1201') and p.client.sock not in (None,old));self.call()
                for _ in range(3):self.send('1201','check');time.sleep(.2)
                self.assertGreater(p.client.last_heard,0)
                self.assertTrue(self.ready('1201'));self.call()
                # A change during a call waits until the call has ended.
                self.send('1202','dial','1201');self.wait(lambda:self.snap('1201')['state']=='ringing');self.send('1201','answer')
                self.wait(lambda:self.snap('1201')['state']==self.snap('1202')['state']=='active')
                sock=p.client.sock;self.send('1201','reconnect');time.sleep(.4);self.assertEqual(self.snap('1201')['state'],'active')
                self.send('1202','hangup');self.wait(lambda:self.ready('1201') and self.ready('1202') and p.client.sock not in (None,sock));self.call()
                for x in self.phones.values():x.shutdown()
                self.phones.clear();self.srv.stop();self.srv=None
    def test_stopped_server_is_noticed_and_recovered(self):
        for transport in ('UDP','TCP'):
            with self.subTest(transport):
                port=self.serve(transport=transport);self.phone('1201',port,transport=transport);self.wait(lambda:self.ready('1201'))
                self.srv.stop();t=time.monotonic();self.wait(lambda:not self.ready('1201'),14);self.assertLess(time.monotonic()-t,14)
                self.wait(lambda:self.snap('1201')['state']=='offline',8);self.assertTrue(self.snap('1201')['retrying'])
                time.sleep(3);self.assertFalse(self.ready('1201'))
                self.serve(port,transport);self.wait(lambda:self.ready('1201'),20)
                self.phone('1202',port,transport=transport);self.wait(lambda:self.ready('1202'));self.call()
                for x in self.phones.values():x.shutdown()
                self.phones.clear();self.srv.stop();self.srv=None
    def test_opening_the_app_checks_at_once(self):
        port=self.serve();self.phone('1201',port);self.wait(lambda:self.ready('1201'));self.srv.stop();self.send('1201','check')
        self.wait(lambda:not self.ready('1201'),4.5)
    def test_server_that_ignores_probes_stays_registered(self):
        port=self.serve();self.phone('1201',port);self.wait(lambda:self.ready('1201'))
        p=self.phones['1201'].phone;p.client.send_probe=lambda:None
        self.send('1201','check');time.sleep(3.6);self.assertTrue(self.ready('1201'));self.assertFalse(p.probing)
        self.send('1201','check');end=time.monotonic()+4
        while time.monotonic()<end:self.assertTrue(self.ready('1201'));time.sleep(.02)
        self.srv.stop();self.send('1201','check');self.wait(lambda:not self.ready('1201'),7)
    def test_quick_restart_registers_again(self):
        port=self.serve();self.phone('1201',port);self.wait(lambda:self.ready('1201'));self.srv.stop();self.serve(port)
        self.phones['1201'].phone.next_register=0;self.wait(lambda:'1201' in self.registrar.bindings);self.phone('1202',port);self.wait(lambda:self.ready('1202'));self.call()
    def test_starts_before_server(self):
        with socket.socket(socket.AF_INET,socket.SOCK_DGRAM) as s:s.bind(('127.0.0.1',0));port=s.getsockname()[1]
        self.phone('1201',port);self.wait(lambda:self.snap('1201')['retrying'],12);s=self.snap('1201')
        self.assertEqual(s['state'],'offline');self.assertIn('自动重试',s['error']['text'])
        self.serve(port);self.wait(lambda:self.ready('1201'),15);self.assertFalse(self.snap('1201')['retrying'])
    def test_wrong_password_is_not_retried(self):
        self.phone('1201',self.serve(),password='wrong');self.wait(lambda:self.snap('1201').get('error'))
        s=self.snap('1201');self.assertEqual(s['state'],'offline');self.assertFalse(s['retrying']);self.assertIsNone(self.phones['1201'].phone.client)
    def test_reconnect_without_account(self):
        x=self.phones['1201']=Bridge(self.tmp.name,FakePcm);self.send('1201','reconnect');time.sleep(.2);self.assertEqual(self.snap('1201')['state'],'offline')
if __name__=='__main__':unittest.main()
