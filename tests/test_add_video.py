"""Unit test for the mid-call video upgrade (re-INVITE): sip.SipClient.add_video builds a re-INVITE whose
audio section is unchanged (sendrecv) and which adds an H.264 m=video section, and on a 200 OK that answers
with video it records the peer's video in the dialog. The transaction and socket are faked (no real peer)."""
import socket, unittest
from app.sip import SipClient, build_audio_sdp
from app.sip_server import tag
from app.video_h264 import video_offer, parse_video


class FakeSock:
    def __init__(self):self.sent=[]
    def sendto(self,data,addr):self.sent.append((data,addr))


class AddVideo(unittest.TestCase):
    def client(self):
        c=SipClient.__new__(SipClient)
        c.transport='UDP';c.local_port=5062;c.server='10.0.0.1';c.port=5060;c.username='1201'
        c.secure_media=False;c.ice_enabled=False;c.stun_host=None;c.turn_host=None
        c.sock=FakeSock()
        c.incoming_finals={}
        c._signal_family=lambda:socket.AF_INET
        c.dialog={'state':'confirmed','cseq':2,'sdp_version':1,'rtp_port':40000,'local_ip':'10.0.0.9',
                  'from':'<sip:1201@dom>;tag=LOCAL','to':'<sip:1202@dom>;tag=REMOTE','call_id':'cid-1',
                  'target':'sip:1202@10.0.0.1','remote_tag':'REMOTE','sdp_origin':'o1',
                  'advertised_media_ip':'10.0.0.9','advertised_media_port':40000,
                  'advertised_rtcp_port':40001,'advertised_rtcp_host':'10.0.0.9',
                  'media':{'payload_type':0,'local_key':None,'remote_key':None}}
        return c

    def peer_answer(self, with_video=True):
        ans=build_audio_sdp('10.0.0.2',41000,(0,),'sendrecv','peer',1,secure_key=None,rtcp_port=41001)
        ans+=video_offer('10.0.0.2',41002 if with_video else 0,secure_key=None,rtcp_port=41003)
        return ans.encode()

    def test_reinvite_offers_audio_and_video_and_accepts(self):
        c=self.client();captured={}
        def tx(packet,deadline,invite=False,cancelable=True,provisional_callback=None):
            captured['packet']=packet
            return ('SIP/2.0 200 OK',{'to':'<sip:1202@dom>;tag=REMOTE'},self.peer_answer(True),200,('10.0.0.1',5060))
        c._transaction=tx
        ok=c.add_video(40002)
        self.assertTrue(ok)
        wire=captured['packet'].decode('utf-8',errors='replace')
        self.assertIn('INVITE sip:1202@10.0.0.1',wire)
        self.assertIn('m=audio 40000',wire);self.assertIn('a=sendrecv',wire)
        self.assertIn('m=video 40002',wire)   # our offered video port
        self.assertTrue(c.dialog['video'] and not c.dialog['video'].get('disabled'))
        # An ACK for the 200 OK was sent.
        self.assertTrue(any(b'ACK sip:1202@10.0.0.1' in d for d,_ in c.sock.sent))

    def test_peer_declines_video_leaves_audio(self):
        c=self.client()
        def tx(packet,deadline,invite=False,cancelable=True,provisional_callback=None):
            return ('SIP/2.0 200 OK',{'to':'<sip:1202@dom>;tag=REMOTE'},self.peer_answer(False),200,('10.0.0.1',5060))
        c._transaction=tx
        ok=c.add_video(40002)
        self.assertFalse(ok)
        self.assertIsNone(c.dialog['video'])

    def test_guard_rejects_when_already_video(self):
        c=self.client();c.dialog['video']={'payload_type':96}
        with self.assertRaises(ValueError):c.add_video(40002)

    def test_drop_video_removes_video_and_offers_port_zero(self):
        c=self.client();c.dialog['video']={'port':41002};c.dialog['video_local_key']=None;captured={}
        def tx(packet,deadline,invite=False,cancelable=True,provisional_callback=None):
            captured['packet']=packet
            return ('SIP/2.0 200 OK',{'to':'<sip:1202@dom>;tag=REMOTE'},b'',200,('10.0.0.1',5060))
        c._transaction=tx
        self.assertTrue(c.drop_video())
        self.assertIsNone(c.dialog['video'])
        wire=captured['packet'].decode('utf-8',errors='replace')
        self.assertIn('m=audio 40000',wire);self.assertIn('m=video 0',wire)

    def test_drop_video_noop_when_already_audio(self):
        c=self.client()  # no video in the dialog
        self.assertTrue(c.drop_video())

    def test_accept_incoming_added_video(self):
        from app.video_h264 import video_offer, parse_video
        c=self.client()
        # The peer's offer: our current audio + an added video section.
        offer=build_audio_sdp('10.0.0.2',41000,(0,),'sendrecv','peer',1,secure_key=None,rtcp_port=41001)
        offer+=video_offer('10.0.0.2',41002,secure_key=None,rtcp_port=41003)
        offered=parse_video(offer)
        self.assertIsNotNone(offered);self.assertFalse(offered.get('disabled'))
        captured={}
        class Req:
            body=offer.encode()
        def resp(req,peer,code,reason,text,answer=None):captured['code']=code;captured['answer']=answer;return b'pkt'
        c._incoming_response=resp
        c.dialog['remote_seq']=-1
        out=c._answer_added_video(Req(),('10.0.0.1',5060),'k',5,c.dialog,offered,40010)
        self.assertEqual(out,{'event':'video_added'})
        self.assertEqual(captured['code'],200)
        ans=captured['answer'].decode('utf-8','replace')
        self.assertIn('m=audio 40000',ans);self.assertIn('m=video 40010',ans)
        self.assertEqual(c.dialog['video'],offered)


if __name__=='__main__':
    unittest.main()
