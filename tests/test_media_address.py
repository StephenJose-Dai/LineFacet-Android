"""Why a server answers 488, and what the phone does about it."""
import json, tempfile, time, unittest
from app.sip import SipClient, build_audio_sdp
from app.sip_media_relay import audio_description
from app.sip_server import Registrar, SipServer
from client import call_failure, needs_udp
from fakes import Bridge
from test_android_bridge import FakePcm


class SeenAddress(unittest.TestCase):
    def client(self, own, via):
        c = SipClient('sip.example.com', 5060, 'u', 'p'); c.local_host = own; c._seen_as({'via': via}); return c
    def test_behind_a_router_the_voice_address_is_the_one_the_server_sees(self):
        c = self.client('192.168.1.20', 'SIP/2.0/UDP 192.168.1.20:5000;branch=x;rport=40001;received=203.0.113.9')
        host, port = c.media_address('192.168.1.20', 30000); self.assertEqual((host, port), ('203.0.113.9', 30000))
        # The server's own check, before and after.
        with self.assertRaises(ValueError): audio_description(build_audio_sdp('192.168.1.20', port, (0, 8)).encode(), '203.0.113.9', telephone_events=True, offer_filter=True)
        self.assertEqual(audio_description(build_audio_sdp(host, port, (0, 8)).encode(), '203.0.113.9', telephone_events=True, offer_filter=True)['host'], host)
        c.media_advertise_host = '198.51.100.7'; self.assertEqual(c.media_address('192.168.1.20', 1)[0], '198.51.100.7')
    def test_same_network_and_nonsense_change_nothing(self):
        for via in ('SIP/2.0/UDP x;received=192.168.1.20', 'SIP/2.0/UDP x', 'SIP/2.0/UDP x;received=127.0.0.1', 'SIP/2.0/UDP x;received=evil', 'SIP/2.0/UDP x;received=2001:db8::1', ''):
            self.assertEqual(self.client('192.168.1.20', via).media_address('192.168.1.20', 1)[0], '192.168.1.20', via)


class UdpOnly(unittest.TestCase):
    def test_refusal_over_tcp_is_recognised_and_udp_works(self):
        users = {'1201': {'secret': 'a'}}; reg = Registrar(users.get); original = reg.receive; invites = []
        def receive(peer, data):
            if data.startswith(b'INVITE'):
                invites.append(data)
                if peer.transport != 'UDP':
                    from app.sip_server import parse
                    return reg.reply(peer, parse(data), 488, 'UDP Audio Gateway Required')
            return original(peer, data)
        reg.receive = receive; srv = SipServer(reg, port=0, transports=('UDP', 'TCP')); ports = srv.start()
        with tempfile.TemporaryDirectory() as td:
            b = Bridge(td, FakePcm)
            def snap(): return json.loads(b.snapshot())
            def wait(pred):
                end = time.monotonic() + 8
                while time.monotonic() < end:
                    if pred(): return
                    time.sleep(.03)
                self.fail(str(snap()))
            def connect(mode): b.submit('connect', json.dumps([dict(host='127.0.0.1', port=ports[mode], user='1201', password='a', domain='NexusLink', transport=mode, record=False, location='state=on;lat=1.0;lon=2.0;acc=8;time=x;src=gps;addr=%E4%B8%8A')])); wait(lambda: snap()['state'] == 'ready')
            try:
                before = time.time(); connect('TCP'); b.submit('dial', json.dumps(['13800138000', ''])); wait(lambda: snap()['calls'] and snap()['calls'][0].get('end'))
                s = snap(); self.assertIn('要求使用 UDP', s['calls'][0]['state']); self.assertGreaterEqual(s['needs_udp'], before - 1)
                self.assertIn(b'\r\nX-LineFacet-Location: state=on;lat=1.0;lon=2.0;acc=8;time=x;src=gps\r\n', invites[-1])
                asked = s['needs_udp']; connect('UDP'); b.submit('dial', json.dumps(['13800138000', ''])); wait(lambda: len(snap()['calls']) == 2 and snap()['calls'][0].get('end'))
                s = snap(); self.assertNotIn('UDP', s['calls'][0]['state']); self.assertEqual(s['needs_udp'], asked)
            finally: b.shutdown(); srv.stop()
    def test_words(self):
        e = RuntimeError('SIP INVITE 失败：488 SIP/2.0 488 Not Acceptable Here'); self.assertTrue(needs_udp(e, 'TLS')); self.assertFalse(needs_udp(e, 'UDP')); self.assertIn('488', call_failure(e))
        self.assertFalse(needs_udp(RuntimeError('SIP INVITE 失败：486 x'), 'TLS'))


if __name__ == '__main__': unittest.main()
