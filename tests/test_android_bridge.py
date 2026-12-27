import io, json, tempfile, time, unittest, wave
from pathlib import Path
from app.recorder import decrypt_recording
from fakes import Bridge, KEY
from app.sip_server import Registrar, SipServer

class FakePcm:
    """Mimics Android's blocking PCM device, without claiming Android hardware validation."""
    def __init__(self,capture,rate,frame_bytes):
        self.capture=capture; self.rate=rate; self.live=False; self.written=0
    def start(self):self.live=True
    def read(self,n):
        time.sleep(n/2/self.rate)
        return b'\xe8\x03'*(n//2) if self.live else b''
    def write(self,b):
        time.sleep(len(b)/2/self.rate); self.written+=len(b)
    def stop(self):self.live=False
    def close(self):self.stop()

class BridgeIntegration(unittest.TestCase):
    def test_udp_bridge_with_pcm_recording(self):
        users={'100':{'secret':'test100'},'101':{'secret':'test101'}}
        srv=SipServer(Registrar(users.get),port=0,transports=('UDP',)); port=srv.start()['UDP']; bridges=[]
        def send(b,name,*args):b.submit(name,json.dumps(args))
        def snap(b):return json.loads(b.snapshot())
        def wait(pred):
            deadline=time.monotonic()+8
            while time.monotonic()<deadline:
                if pred():return
                time.sleep(.04)
            self.fail(str([snap(b) for b in bridges]))
        with tempfile.TemporaryDirectory() as td:
            try:
                for u in users:
                    b=Bridge(str(Path(td)/u),FakePcm); bridges.append(b)
                    send(b,'connect',dict(host='127.0.0.1',port=port,user=u,password=users[u]['secret'],domain='NexusLink',transport='UDP',record=True))
                a,b=bridges; wait(lambda:all(snap(x)['state']=='ready' for x in bridges))
                send(a,'message','101','安卓桥接中文测试','req-1');wait(lambda:any(x['text']=='安卓桥接中文测试' for x in snap(b)['messages']))
                wait(lambda:snap(a).get('message_result',{}).get('request')=='req-1')
                self.assertTrue(snap(a)['message_result']['ok'])
                self.assertEqual(len(snap(b)['incoming_events']),1)
                self.assertEqual(snap(b)['incoming_events'][0]['source'],'100')
                self.assertEqual(len(snap(b)['incoming_events']),1)
                send(b,'message','100','安卓短信回复','req-2');wait(lambda:any(x['text']=='安卓短信回复' for x in snap(a)['messages']))
                self.assertEqual(len(snap(a)['incoming_events']),1)
                send(a,'message','invalid address','失败测试','req-3');wait(lambda:snap(a).get('message_result',{}).get('request')=='req-3')
                self.assertFalse(snap(a)['message_result']['ok'])
                send(a,'dial','101');wait(lambda:snap(b)['state']=='ringing');send(b,'answer');wait(lambda:all(snap(x)['state']=='active' for x in bridges))
                wait(lambda:all(x.phone.media.rtp.quality.received>0 for x in bridges));time.sleep(.3)
                send(a,'mute',True);wait(lambda:a.phone.media.mic_muted);send(a,'mute',False);wait(lambda:not a.phone.media.mic_muted)
                send(a,'hold');wait(lambda:a.phone.client.dialog.get('local_held'));send(a,'hold');wait(lambda:not a.phone.client.dialog.get('local_held'))
                send(a,'hangup');wait(lambda:all(snap(x)['state']=='ready' for x in bridges))
                for x in bridges:
                    row=snap(x)['calls'][0];self.assertTrue(row['end']);self.assertTrue(row['call_id'])
                    for side in ('uplink','downlink'):
                        with wave.open(io.BytesIO(decrypt_recording(Path(row['recording'])/f'{side}.wav.nlrec',KEY)),'rb') as w:self.assertGreater(w.getnframes(),0);self.assertEqual(w.getframerate(),8000)
            finally:
                for x in bridges:x.shutdown()
                srv.stop()
            restored=Bridge(str(Path(td)/'101'),FakePcm)
            try:
                saved=json.loads(restored.snapshot());self.assertTrue(saved['messages']);self.assertEqual(saved['incoming_events'],[])
            finally:restored.shutdown()
if __name__=='__main__':unittest.main()
