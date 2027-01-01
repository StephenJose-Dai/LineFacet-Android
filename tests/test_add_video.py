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
        c.sock=FakeSock();c.cancel_requested=__import__('threading').Event()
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
        c=self.client();c.dialog['video']={'payload_type':96};c.dialog['video_send']=True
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

class PeerAsksVideo(AddVideo):
    """The peer's add-video re-INVITE waits for the user (100 Trying), then is answered as they choose."""
    def reinvite(self,direction='sendrecv',seq=7):
        from app.sip_server import parse
        body=(build_audio_sdp('10.0.0.2',41000,(0,),'sendrecv','peer',2,secure_key=None,rtcp_port=41001)+video_offer('10.0.0.2',41002,secure_key=None,rtcp_port=41003,direction=direction)).encode()
        head=('INVITE sip:1201@10.0.0.9:5062 SIP/2.0\r\nVia: SIP/2.0/UDP 10.0.0.1:5060;branch=z9hG4bKre\r\nFrom: <sip:1202@dom>;tag=REMOTE\r\n'
              f'To: <sip:1201@dom>;tag=LOCAL\r\nCall-ID: cid-1\r\nCSeq: {seq} INVITE\r\nContent-Type: application/sdp\r\n'
              f'Content-Length: {len(body)}\r\n\r\n').encode()
        return parse(head+body)
    def asked(self):
        c=self.client();c.dialog.update(peer=('10.0.0.1',5060),local_tag='LOCAL',media_direction='sendrecv');c.dialog['media'].update(host='10.0.0.2',port=41000,rtcp_port=41001,rtcp_host='10.0.0.2');c.local_host='10.0.0.9'
        req=self.reinvite();ev=c._handle_reinvite(req,('10.0.0.1',5060),'k7',7,c.dialog)
        return c,req,ev
    def test_waits_for_the_user(self):
        c,req,ev=self.asked()
        self.assertEqual(ev,{'event':'video_request'});self.assertTrue(c.video_request_pending())
        self.assertTrue(c.sock.sent[-1][0].startswith(b'SIP/2.0 180 Ringing'))
        self.assertIsNone(c._handle_reinvite(req,('10.0.0.1',5060),'k7',7,c.dialog))   # retransmission
        self.assertTrue(c.sock.sent[-1][0].startswith(b'SIP/2.0 180 Ringing'))
    def test_accept(self):
        c,req,ev=self.asked()
        self.assertTrue(c.answer_video_request(True,40002))
        self.assertIn(b'm=video 40002',c.sock.sent[-1][0]);self.assertTrue(c.sock.sent[-1][0].startswith(b'SIP/2.0 200 OK'))
        self.assertFalse(c.video_request_pending())
    def test_peer_withdraws(self):
        # CANCEL for the re-INVITE while the user decides: 200 for the CANCEL, 487 for the request
        c,req,ev=self.asked()
        c.pending_incoming=None;c.registered=True;c.message_finals={};c.incoming_finals={};c.username='1201'
        c._trusted_peer=lambda p:True
        raw=b'CANCEL sip:1201@10.0.0.9:5062 SIP/2.0\r\nVia: SIP/2.0/UDP 10.0.0.1:5060;branch=z9hG4bKre\r\nFrom: <sip:1202@dom>;tag=REMOTE\r\nTo: <sip:1201@dom>;tag=LOCAL\r\nCall-ID: cid-1\r\nCSeq: 7 CANCEL\r\nContent-Length: 0\r\n\r\n'
        from app.sip_server import parse
        c.dialog['video_offer']['key']=c._incoming_key(parse(raw),('10.0.0.1',5060))
        before=len(c.sock.sent)
        out=c._handle_incoming_request(raw,('10.0.0.1',5060))
        codes=[d.split(b' ',2)[1] for d,_ in c.sock.sent[before:]]
        self.assertEqual(out,{'event':'video_cancelled'});self.assertEqual(codes,[b'200',b'487']);self.assertFalse(c.video_request_pending())
    def test_asking_side_glare_and_decline(self):
        from app.sip import VideoGlare
        c=self.client();c.cancel_requested=__import__('threading').Event()
        c._transaction=lambda packet,deadline,invite=False,cancelable=True,provisional_callback=None:('SIP/2.0 491 Request Pending',{'to':'<sip:1202@dom>;tag=REMOTE'},b'',491,('10.0.0.1',5060))
        with self.assertRaises(VideoGlare):c.add_video(40002)
        c.dialog['cseq']+=0
        waited=[]
        def tx(packet,deadline,invite=False,cancelable=True,provisional_callback=None):
            self.assertTrue(cancelable);self.assertGreaterEqual(deadline-__import__('time').monotonic(),45)
            provisional_callback(180,{},b'',None)
            return ('SIP/2.0 603 Decline',{'to':'<sip:1202@dom>;tag=REMOTE'},b'',603,('10.0.0.1',5060))
        c._transaction=tx
        with self.assertRaises(RuntimeError):c.add_video(40002,waiting=lambda:waited.append(1))
        self.assertEqual(waited,[1])
    def again(self,c,direction,seq):
        c.dialog.pop('reinvite_ack',None)   # the ACK for our last answer came
        return c._handle_reinvite(self.reinvite(direction,seq),('10.0.0.1',5060),f'k{seq}',seq,c.dialog)
    def test_declined_still_shows_their_picture(self):
        # declined: our camera stays closed, the asking side's picture still comes (recvonly)
        c,req,ev=self.asked()
        self.assertTrue(c.answer_video_request(False,40002))
        last=c.sock.sent[-1][0];self.assertIn(b'm=video 40002',last);self.assertIn(b'a=recvonly',last)
        self.assertEqual((c.dialog['video_send'],c.dialog['remote_video_send']),(False,True))
        # it opens ours later: a re-INVITE on the same port, sendrecv
        captured={}
        def tx(packet,deadline,invite=False,cancelable=True,provisional_callback=None):
            captured['p']=packet;ans=build_audio_sdp('10.0.0.2',41000,(0,),'sendrecv','peer',3,secure_key=None,rtcp_port=41001)+video_offer('10.0.0.2',41002,secure_key=None,rtcp_port=41003)
            return ('SIP/2.0 200 OK',{'to':'<sip:1202@dom>;tag=REMOTE'},ans.encode(),200,('10.0.0.1',5060))
        c._transaction=tx;c.dialog.pop('reinvite_ack',None)
        self.assertTrue(c.add_video(49999))
        self.assertIn(b'm=video 40002',captured['p']);self.assertTrue(c.dialog['video_send'] and c.dialog['remote_video_send'])
    def test_other_side_closes_and_opens_its_camera(self):
        c,req,ev=self.asked();c.answer_video_request(True,40002)
        # it closes its video: we keep sending (sendonly), no question asked
        self.assertEqual(self.again(c,'recvonly',8),{'event':'video_changed'})
        self.assertIn(b'a=sendonly',c.sock.sent[-1][0]);self.assertEqual((c.dialog['video_send'],c.dialog['remote_video_send']),(True,False))
        # it opens it again: our camera is on, so no question either
        self.assertEqual(self.again(c,'sendrecv',9),{'event':'video_changed'})
        self.assertIn(b'a=sendrecv',c.sock.sent[-1][0].split(b'm=video')[1]);self.assertTrue(c.dialog['remote_video_send'])
        # we close ours while it still shows its picture: recvonly, the video stays
        captured={}
        def tx(packet,deadline,invite=False,cancelable=True,provisional_callback=None):
            captured['p']=packet;ans=build_audio_sdp('10.0.0.2',41000,(0,),'sendrecv','peer',4,secure_key=None,rtcp_port=41001)+video_offer('10.0.0.2',41002,secure_key=None,rtcp_port=41003,direction='sendonly')
            return ('SIP/2.0 200 OK',{'to':'<sip:1202@dom>;tag=REMOTE'},ans.encode(),200,('10.0.0.1',5060))
        c._transaction=tx;c.dialog.pop('reinvite_ack',None)
        self.assertTrue(c.drop_video())
        self.assertIn(b'a=recvonly',captured['p'].split(b'm=video')[1]);self.assertTrue(c.dialog['video']);self.assertFalse(c.dialog['video_send'])
    def test_asks_even_when_the_phones_encryption_settings_differ(self):
        # this phone is set to SRTP, but the call's voice is plain RTP: the (plain) video request is still asked
        c=self.client();c.secure_media=True;c.dialog.update(peer=('10.0.0.1',5060),local_tag='LOCAL',media_direction='sendrecv')
        c.dialog['media'].update(host='10.0.0.2',port=41000,rtcp_port=41001,rtcp_host='10.0.0.2');c.local_host='10.0.0.9'
        self.assertEqual(c._handle_reinvite(self.reinvite(),('10.0.0.1',5060),'k7',7,c.dialog),{'event':'video_request'})
    def test_video_impossible_is_said_not_silently_declined(self):
        c=self.client();c.ice_enabled=True;c.dialog.update(peer=('10.0.0.1',5060),local_tag='LOCAL',media_direction='sendrecv')
        c.local_host='10.0.0.9'
        self.assertIsNone(c._handle_reinvite(self.reinvite(),('10.0.0.1',5060),'k7',7,c.dialog))
        last=c.sock.sent[-1][0];self.assertTrue(last.startswith(b'SIP/2.0 488'));self.assertIn(b'video unsupported',last)
    def test_nobody_sends_removes_video(self):
        c,req,ev=self.asked();c.answer_video_request(False,40002)
        self.assertEqual(self.again(c,'recvonly',8),{'event':'video_removed'})
        self.assertIn(b'm=video 0 ',c.sock.sent[-1][0]);self.assertIsNone(c.dialog['video'])
    def test_decline(self):
        c,req,ev=self.asked()
        self.assertFalse(c.answer_video_request(False))   # no video port (video not possible here): voice only
        last=c.sock.sent[-1][0];self.assertTrue(last.startswith(b'SIP/2.0 200 OK'));self.assertIn(b'm=video 0 ',last)


if __name__ == '__main__':
    unittest.main()
