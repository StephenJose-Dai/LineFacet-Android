"""Ringback music sent by the line is recognised by its sound; silent packets do not count."""
import socket, struct, time, unittest
from types import SimpleNamespace
from app.sip import linear_to_mulaw
from app.sip_early_playback import EarlyPlayback

class Output:
    def __init__(self,**kw):pass
    def start(self):pass
    def stop(self):pass
    def close(self):pass

class EarlyRingback(unittest.TestCase):
    def setUp(self):
        self.rx=socket.socket(socket.AF_INET,socket.SOCK_DGRAM);self.rx.bind(('127.0.0.1',0));self.tx=socket.socket(socket.AF_INET,socket.SOCK_DGRAM);self.tx.bind(('127.0.0.1',0));self.seq=0
        self.early=EarlyPlayback(SimpleNamespace(rtp=self.rx),None,(0,8),backend=SimpleNamespace(RawOutputStream=Output))
        sdp=f"v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\ns=-\r\nc=IN IP4 127.0.0.1\r\nt=0 0\r\nm=audio {self.tx.getsockname()[1]} RTP/AVP 0\r\na=rtpmap:0 PCMU/8000\r\na=sendrecv\r\n"
        self.early.response(183,{'content-type':'application/sdp','to':'<sip:1@x>;tag=a'},sdp,('127.0.0.1',5060));self.assertIsNotNone(self.early.thread,self.early.error)
    def tearDown(self):self.early.close();self.rx.close();self.tx.close()
    def send(self,samples):
        for _ in range(8):
            self.tx.sendto(struct.pack('!BBHII',0x80,0,self.seq,self.seq*160,7)+bytes(linear_to_mulaw(v) for v in samples),self.rx.getsockname());self.seq+=1;time.sleep(.02)
        time.sleep(.2)
    def test_only_sound_counts(self):
        self.send([0]*160);self.assertGreater(self.early.bytes_received,0);self.assertIsNone(self.early.heard_at)
        self.send([4000 if i//9%2 else -4000 for i in range(160)]);self.assertIsNotNone(self.early.heard_at)
if __name__=='__main__':unittest.main()
