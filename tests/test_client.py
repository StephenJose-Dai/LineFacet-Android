import io,pathlib,queue,tempfile,time,unittest,wave,subprocess,shutil
from client import Phone
from app.recorder import decrypt_recording
from fakes import History,KEY
from app.sip_server import Registrar,SipServer

class FakeStream:
    def __init__(self,**kw):self.callback=kw['callback']
    def start(self):pass
    def stop(self):pass
    def close(self):pass
class FakeAudio:
    RawInputStream=RawOutputStream=FakeStream

class Integration(unittest.TestCase):
    def wait(self,fn,phones,seconds=8):
        end=time.monotonic()+seconds
        while time.monotonic()<end:
            if fn():return
            time.sleep(.02)
        logs=[]
        for p in phones:
            while not p.events.empty():
                item=p.events.get()
                if item[0] in ('log','error','state'):logs.append(item)
        self.fail(str(logs))
    def run_pair(self,mode):
        users={'100':{'secret':'test100'},'101':{'secret':'test101'}}
        with tempfile.TemporaryDirectory() as tmp:
            tls={}
            if mode=='TLS':
                cert=str(pathlib.Path(tmp)/'cert.pem');key=str(pathlib.Path(tmp)/'key.pem')
                subprocess.run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','2','-subj','/CN=127.0.0.1','-addext','subjectAltName=IP:127.0.0.1','-keyout',key,'-out',cert],check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
                tls=dict(tls_port=0,certificate=cert,private_key=key)
            server=SipServer(Registrar(users.get),port=0,transports=(mode,),**tls);port=server.start()[mode]
            phones=[]
            try:
                for user in users:
                    p=Phone(History(pathlib.Path(tmp)/user),queue.Queue(),backend=FakeAudio());phones.append(p);p.start();p.submit('connect',dict(host='127.0.0.1',port=port,user=user,password=users[user]['secret'],domain='NexusLink',transport=mode,record=True,ca=tls.get('certificate')))
                a,b=phones;self.wait(lambda:all(p.state=='ready' for p in phones),phones)
                a.submit('message','101','中文测试 MESSAGE');self.wait(lambda:b.history.rows('message') and a.history.rows('message') and '200' in a.history.rows('message')[0]['state'],phones);self.assertEqual(b.history.rows('message')[0]['text'],'中文测试 MESSAGE')
                a.submit('dial','101');self.wait(lambda:b.state=='ringing',phones);b.submit('answer');self.wait(lambda:all(p.state=='active' for p in phones),phones)
                for _ in range(12):
                    a.media.input_stream.callback(b'\xe8\x03'*160,160,None,None);b.media.input_stream.callback(b'\x18\xfc'*160,160,None,None);time.sleep(.025)
                self.wait(lambda:all(p.media.rtp.quality.received>0 for p in phones),phones)
                self.wait(lambda:not b.client.dialog.get('await_ack'),phones)
                a.submit('hold');self.wait(lambda:a.client.dialog.get('local_held') and b.media.media_direction=='inactive',phones)
                a.submit('hold');self.wait(lambda:not a.client.dialog.get('local_held') and b.media.media_direction=='sendrecv',phones)
                a.submit('hangup');self.wait(lambda:all(p.state=='ready' for p in phones),phones)
                for p in phones:
                    row=p.history.rows('call')[0];self.assertTrue(row['end']);self.assertTrue(row['call_id'])
                    for n in ('uplink','downlink'):
                        with wave.open(io.BytesIO(decrypt_recording(pathlib.Path(row['recording'])/f'{n}.wav.nlrec',KEY)),'rb') as w:self.assertGreater(w.getnframes(),0);self.assertEqual(w.getframerate(),8000)
                a.submit('dial','101');self.wait(lambda:b.state=='ringing',phones);b.submit('hangup');self.wait(lambda:all(p.state=='ready' for p in phones),phones)
                a.submit('dial','101');self.wait(lambda:b.state=='ringing',phones);a.submit('hangup');self.wait(lambda:all(p.state=='ready' for p in phones),phones)
                b.submit('message','100','回复');self.wait(lambda:any(r['text']=='回复' for r in a.history.rows('message')),phones)
            finally:
                for p in phones:p.submit('shutdown')
                for p in phones:p.join(15);self.assertFalse(p.is_alive());p.history.db.close()
                server.stop()
    def test_udp(self):self.run_pair('UDP')
    def test_tcp(self):self.run_pair('TCP')
    @unittest.skipUnless(shutil.which('openssl'),'openssl required for TLS certificate')
    def test_tls(self):self.run_pair('TLS')
if __name__=='__main__':unittest.main()
