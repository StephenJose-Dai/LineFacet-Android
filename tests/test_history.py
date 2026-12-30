import json, re, tempfile, time, unittest, wave
from pathlib import Path
from fakes import Bridge, History
from app.sip_server import Registrar, SipServer
from test_android_bridge import FakePcm

class Deleting(unittest.TestCase):
    def setUp(self):self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name)
    def tearDown(self):self.tmp.cleanup()
    def call(self,h,**kw):
        ident=h.put('call',direction='呼出',account='1201',target='1202',end='x',**kw);d=self.root/'recordings'/ident;d.mkdir(parents=True)
        for n in ('call','uplink','downlink'):
            with wave.open(str(d/(n+'.wav')),'wb') as w:w.setparams((1,2,8000,0,'NONE',''));w.writeframes(b'\1\0'*100)
        h.update(ident,recording=str(d));return ident,d
    def test_delete(self):
        h=History(self.root);(a,da),(b,db),(c,dc)=[self.call(h) for _ in range(3)];m=h.put('message',text='x',direction='呼入')
        self.assertEqual(h.delete([a],recording_only=True),1);self.assertFalse(da.exists());self.assertEqual(len(h.every('call')),3)
        self.assertEqual(h.delete([a,b,c,'missing'],keep=c),2);self.assertFalse(db.exists());self.assertTrue(dc.exists());self.assertEqual([r['id'] for r in h.every('call')],[c]);self.assertEqual(len(h.every('message')),1)
        self.assertEqual(h.delete([m]),1);self.assertEqual(h.every('message'),[]);h.db.close()
    def test_delete_never_leaves_the_recordings_folder(self):
        h=History(self.root);other=self.root/'keep';other.mkdir();i=h.put('call',recording=str(other),end='x');h.delete([i]);self.assertTrue(other.exists());h.db.close()

class FileMessages(unittest.TestCase):
    def setUp(self):self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name)
    def tearDown(self):self.tmp.cleanup()
    def test_incoming_file_parsed(self):
        h=History(self.root)
        body=json.dumps({"v":1,"id":"a"*32,"name":"cat.jpg","kind":"image","mime":"image/jpeg","size":2048,"message":"m1","time":1700000000}).encode()
        aid=h.begin('MESSAGE','cid','1201','1202','1201',body=body,content_type='application/vnd.linefacet.file+json',direction='呼入')
        row=next(r for r in h.every('message') if r['id']==aid)
        self.assertEqual(row['file']['id'],'a'*32);self.assertEqual(row['file']['kind'],'image');self.assertEqual(row['file']['name'],'cat.jpg')
        self.assertIn('cat.jpg',row['text']);self.assertEqual(row.get('content_type'),'application/vnd.linefacet.file+json')
        h.db.close()
    def test_plain_text_unaffected(self):
        h=History(self.root)
        aid=h.begin('MESSAGE','cid','1201','1202','1201',body='你好世界'.encode(),content_type='text/plain; charset=utf-8',direction='呼入')
        row=next(r for r in h.every('message') if r['id']==aid)
        self.assertEqual(row['text'],'你好世界');self.assertIsNone(row.get('file'))
        h.db.close()

class DeviceReport(unittest.TestCase):
    def test_only_sent_while_agreed(self):
        users={'1201':{'secret':'a'}};seen=[];places=[]
        reg=Registrar(users.get);original=reg.reply
        def reply(p,m,*a,**k):
            if m.start.startswith('REGISTER'):seen.append(m.get('x-linefacet-device'));places.append((m.get('x-device-info'),m.get('x-linefacet-location')))
            return original(p,m,*a,**k)
        reg.reply=reply;srv=SipServer(reg,port=0,transports=('UDP',));port=srv.start()['UDP']
        def wait(pred):
            end=time.monotonic()+6
            while time.monotonic()<end:
                if pred():return
                time.sleep(.03)
            self.fail(str(seen))
        with tempfile.TemporaryDirectory() as td:
            b=Bridge(td,FakePcm)
            try:
                b.submit('connect',json.dumps([dict(host='127.0.0.1',port=port,user='1201',password='a',domain='NexusLink',transport='UDP',record=False)]))
                wait(lambda:json.loads(b.snapshot())['state']=='ready');self.assertTrue(seen);self.assertFalse(any(seen))
                seen.clear();b.submit('device',json.dumps(['id=1;brand=Xiaomi;model=%E5%B0%8F']));wait(lambda:seen);self.assertEqual(seen[-1],'id=1;brand=Xiaomi;model=%E5%B0%8F')
                net,loc='ipv4=192.168.1.20; ipv6=240e:3b0::9','state=on;lat=31.205120;lon=121.590340;acc=8;time=2026-12-27T03:40:00Z;src=beidou;addr=%E4%B8%8A'
                time.sleep(.2);places.clear();b.submit('report',json.dumps([net,loc]));wait(lambda:places);self.assertEqual(places[-1],(net,loc))
                time.sleep(.2);places.clear();b.submit('reconnect');wait(lambda:places);self.assertEqual(places[-1],(net,loc)) # kept for every registration
                wait(lambda:json.loads(b.snapshot())['state']=='ready');places.clear();b.submit('report',json.dumps(['a\r\nEvil: 1','state=off']));wait(lambda:places);self.assertIn(places[-1],((None,'state=off'),('','state=off')))
                time.sleep(.3);seen.clear();b.submit('device',json.dumps(['']));wait(lambda:seen);time.sleep(.2);self.assertFalse(any(seen))
                seen.clear();b.submit('device',json.dumps(['x\r\nEvil: 1']));wait(lambda:seen);self.assertFalse(any(seen));self.assertEqual(json.loads(b.snapshot())['state'],'ready')
            finally:b.shutdown();srv.stop()
if __name__=='__main__':unittest.main()
