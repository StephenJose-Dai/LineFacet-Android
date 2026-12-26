import json, os, struct, tempfile, threading, time, unittest, wave
from array import array
from pathlib import Path
from android_phone import Bridge
from app.sip_server import Registrar, SipServer
from client import History, Recording
from test_android_bridge import FakePcm

def pcm(value,ms=20):return array('h',[value]*(8*ms)).tobytes()
def samples(path):
    with wave.open(str(path),'rb') as w:return array('h',w.readframes(w.getnframes()))

class RecordingFile(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.t=100.0
        self.rec=Recording(self.tmp.name,'c1',clock=lambda:self.t)
    def tearDown(self):self.rec.close();self.tmp.cleanup()
    def run_for(self,seconds,up=None,down=None):
        for _ in range(int(seconds*50)):
            self.t+=.02
            if up is not None:self.rec.feed('uplink',pcm(up))
            if down is not None:self.rec.feed('downlink',pcm(down))
    def result(self):
        self.assertTrue(self.rec.close());out={n:samples(self.rec.path/(n+'.wav')) for n in Recording.NAMES}
        self.assertEqual(len({len(x) for x in out.values()}),1);return out
    def test_both_sides_are_mixed(self):
        self.run_for(2,1000,300);r=self.result()
        self.assertEqual(len(r['call']),16000);self.assertEqual(set(r['call']),{1300})
    def test_loud_sides_clip_instead_of_wrapping(self):
        self.run_for(1,30000,30000);self.assertEqual(set(self.result()['call']),{32767})
    def test_gap_stays_aligned(self):
        self.run_for(1,1000,300);self.run_for(2,1000);self.run_for(1,1000,300);r=self.result()
        self.assertAlmostEqual(len(r['call'])/8000,4,delta=.1)
        self.assertEqual(r['call'][16000],1000);self.assertEqual(r['call'][-800],1300);self.assertEqual(r['call'][24400],1300)
        self.assertAlmostEqual(sum(v==300 for v in r['downlink'])/8000,2,delta=.05)
    def test_total_silence_during_hold_is_kept(self):
        self.run_for(1,1000,300);self.t+=30;self.run_for(1,1000,300);r=self.result()
        self.assertAlmostEqual(len(r['call'])/8000,32,delta=.1);self.assertEqual(r['call'][-800],1300)
    def test_pause_leaves_no_gap(self):
        self.run_for(1,1000,300);self.rec.pause(True);self.assertFalse(self.rec.active);self.run_for(10,5,5)
        self.rec.pause(False);self.run_for(1,1000,300);r=self.result()
        self.assertAlmostEqual(len(r['call'])/8000,2,delta=.05);self.assertEqual(set(r['call']),{1300})
    def test_empty_recording_leaves_nothing(self):
        self.assertFalse(self.rec.close());self.assertFalse(self.rec.path.exists())
    def test_killed_process_is_recovered(self):
        root=Path(self.tmp.name)/'h';h=History(root);ident=h.put('call',direction='呼出')
        rec=Recording(root,ident);h.update(ident,recording=str(rec.path))
        for _ in range(100):rec.feed('uplink',pcm(1000));rec.feed('downlink',pcm(300))
        for w in rec.files.values():w._file.flush()
        copy={n:(rec.path/(n+'.wav')).read_bytes() for n in Recording.NAMES};rec.close()
        for n,b in copy.items():(rec.path/(n+'.wav')).write_bytes(b)
        self.assertLess(len(samples(rec.path/'call.wav')),200) # header only knows the first frame
        h.db.close();h=History(root);h.db.close()
        self.assertGreater(len(samples(rec.path/'call.wav')),4000);self.assertEqual(set(samples(rec.path/'call.wav')),{1300})

class RecordingCall(unittest.TestCase):
    def test_manual_and_automatic(self):
        users={'100':{'secret':'a'},'101':{'secret':'b'}}
        srv=SipServer(Registrar(users.get),port=0,transports=('UDP',));port=srv.start()['UDP'];bridges=[]
        def send(b,name,*args):b.submit(name,json.dumps(args))
        def snap(b):return json.loads(b.snapshot())
        def wait(pred):
            end=time.monotonic()+8
            while time.monotonic()<end:
                if pred():return
                time.sleep(.04)
            self.fail(str([snap(b) for b in bridges]))
        def call():
            send(a,'dial','101');wait(lambda:snap(b)['state']=='ringing');send(b,'answer');wait(lambda:all(snap(x)['state']=='active' for x in bridges))
        def hangup():send(a,'hangup');wait(lambda:all(snap(x)['state']=='ready' for x in bridges))
        with tempfile.TemporaryDirectory() as td:
            try:
                for u in users:
                    x=Bridge(str(Path(td)/u),FakePcm);bridges.append(x)
                    send(x,'connect',dict(host='127.0.0.1',port=port,user=u,password=users[u]['secret'],domain='NexusLink',transport='UDP',record=False))
                a,b=bridges;wait(lambda:all(snap(x)['state']=='ready' for x in bridges))
                call();self.assertFalse(snap(a)['recording']);time.sleep(.3)
                send(a,'record',True);wait(lambda:snap(a)['recording']);time.sleep(1)
                send(a,'record',False);wait(lambda:not snap(a)['recording']);time.sleep(.5)
                send(a,'record',True);wait(lambda:snap(a)['recording']);time.sleep(.5);hangup()
                row=snap(a)['calls'][0];mixed=samples(Path(row['recording'])/'call.wav')
                self.assertAlmostEqual(len(mixed)/8000,1.6,delta=.4);self.assertGreater(max(mixed),1500) # 1000 + 1000
                self.assertFalse(snap(b)['calls'][0].get('recording'))
                send(b,'autorecord',True);call();wait(lambda:snap(b)['recording']);self.assertFalse(snap(a)['recording']);time.sleep(.5);hangup()
                self.assertGreater(len(samples(Path(snap(b)['calls'][0]['recording'])/'call.wav')),0)
                send(a,'dial','101');wait(lambda:snap(b)['state']=='ringing');send(b,'hangup');wait(lambda:all(snap(x)['state']=='ready' for x in bridges))
                self.assertEqual(snap(b)['calls'][0]['recording'],'')
            finally:
                for x in bridges:x.shutdown()
                srv.stop()
if __name__=='__main__':unittest.main()
