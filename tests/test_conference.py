"""Server-mixed conferences (server V26.12.300600+) and the minimum client version (V26.12.292000+).

Unit tests for app/conference.py, plus end-to-end tests of the phone (through the Android bridge) against a
small fake server that behaves as the server documents describe: REGISTER advertises the conference
feature or refuses an old version, INVITE to 1202*1203 answers with the conference id, the member list
arrives as a MESSAGE that must not become an SMS, and control MESSAGEs go to the conference id."""
import json, socket, tempfile, threading, time, unittest
from pathlib import Path
from urllib.parse import quote
from fakes import Bridge
from test_android_bridge import FakePcm
from app import conference as C
from app.sip import build_audio_sdp
from app.sip_server import Message, parse, tag

MEET = 'meet-1a2b3c4d'


class Parsing(unittest.TestCase):
    def test_caps(self):
        self.assertIsNone(C.parse_caps(None))
        self.assertIsNone(C.parse_caps(''))
        self.assertEqual(C.parse_caps('video=1'), {'video': True, 'max': None})   # no max = unlimited
        self.assertEqual(C.parse_caps('video=0;max=20'), {'video': False, 'max': 20})

    def test_header_and_roster(self):
        h = C.parse_header(f'id={MEET};owner=1201;members=1201,1202,1203')
        self.assertEqual(h['id'], MEET)
        self.assertEqual([m['number'] for m in h['members']], ['1201', '1202', '1203'])
        self.assertIsNone(C.parse_header(''))
        self.assertIsNone(C.parse_header('id=bad id;owner=1'))
        r = C.parse_roster(json.dumps({'v': 1, 'conference': MEET, 'room': '', 'owner': '1201', 'extra': 1, 'members': [
            {'number': '1201', 'state': 'joined', 'muted': False, 'video': True, 'new': 'x'},
            {'number': '1202', 'state': 'weird', 'muted': True}]}).encode())
        self.assertEqual(r['owner'], '1201')
        self.assertEqual(r['members'][1], {'number': '1202', 'state': 'failed', 'muted': True, 'video': False})
        with self.assertRaises(ValueError):
            C.parse_roster(b'{"members":[]}')

    def test_targets_extensions_only(self):
        self.assertEqual(C.target(['1202', '1203', '1202', '1201'], own='1201'), '1202*1203')
        for bad in (['13800138000'], ['+861202'], ['abc'], []):
            with self.assertRaises(ValueError):
                C.extensions(bad)
        with self.assertRaises(ValueError):
            C.target(['1201'], own='1201')
        self.assertEqual(C.action('mute', ['1202'], True), {'action': 'mute', 'numbers': ['1202'], 'on': True})
        self.assertEqual(C.action('end'), {'action': 'end'})

    def test_failures(self):
        self.assertEqual(C.failure(403, 'Extensions Only'), '只能邀请分机')
        self.assertEqual(C.failure(403, 'Not Invited'), '您没有加入这场会议的权限')
        self.assertEqual(C.failure(404, 'Conference Ended'), '会议已结束')
        self.assertEqual(C.failure(486, 'Conference Full'), '会议人数已满')
        self.assertEqual(C.failure(486, 'Busy Here'), '请先结束当前通话')
        self.assertIn('Opus', C.failure(488, 'Not Acceptable', '399 server "only Opus offered"'))
        self.assertEqual(C.failure(403, 'Forbidden'), '')

    def test_upgrade(self):
        msg = quote('版本太低，请更新后再试', safe='')
        u = C.parse_upgrade(f'required;platform=android;minimum=2.3.0;current=2.2.0;url=https%3A%2F%2Fexample.com%2Fapp;message={msg}')
        self.assertEqual(u, {'message': '版本太低，请更新后再试', 'minimum': '2.3.0', 'current': '2.2.0',
                             'platform': 'android', 'url': 'https://example.com/app'})
        self.assertEqual(C.parse_upgrade('required;url=javascript%3Aalert(1)')['url'], '')   # only http(s)
        self.assertEqual(C.parse_upgrade('required')['message'], '版本太低，请更新后再试')
        self.assertIsNone(C.parse_upgrade(''))
        self.assertIsNone(C.parse_upgrade('optional;minimum=1'))


class FakeConferenceServer(threading.Thread):
    """One UDP socket, no authentication. mode: 'conference' or 'old' (refuse the version)."""

    def __init__(self):
        super().__init__(daemon=True)
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.sock.bind(('127.0.0.1', 0)); self.sock.settimeout(.05)
        self.port = self.sock.getsockname()[1]
        self.mode = 'conference'; self.stopped = False; self.registers = 0
        self.invites = []; self.controls = []; self.byes = 0; self.acks = 0; self.roster_ok = 0
        self.control_reply = (202, 'Accepted'); self.phone = None; self.dialog = None

    def reply(self, req, peer, code, reason, extra=(), body=b''):
        to = req.get('to')
        if code >= 200 and req.start.startswith(('INVITE', 'MESSAGE', 'REGISTER')) and not tag(to):
            to += ';tag=srv' + str(len(self.invites))
        hs = [(k, v) for k, v in req.headers if k in ('via', 'from', 'call-id', 'cseq')] + [('to', to)] + list(extra)
        self.sock.sendto(Message(f'SIP/2.0 {code} {reason}', hs, body).wire(), peer)
        return to

    def push_roster(self, members):
        body = json.dumps({'v': 1, 'conference': MEET, 'room': '', 'owner': '1201', 'members': members}).encode()
        hs = [('via', f'SIP/2.0/UDP 127.0.0.1:{self.port};branch=z9hG4bKr{time.time_ns()}'), ('max-forwards', '70'),
              ('from', f'<sip:{MEET}@NexusLink>;tag=meet'), ('to', '<sip:1201@NexusLink>'),
              ('call-id', f'roster-{time.time_ns()}'), ('cseq', '1 MESSAGE'), ('content-type', C.ROSTER_TYPE)]
        self.sock.sendto(Message('MESSAGE sip:1201@127.0.0.1 SIP/2.0', hs, body).wire(), self.phone)

    def send_bye(self):
        d = self.dialog
        hs = [('via', f'SIP/2.0/UDP 127.0.0.1:{self.port};branch=z9hG4bKb{time.time_ns()}'), ('max-forwards', '70'),
              ('from', d['to']), ('to', d['from']), ('call-id', d['call_id']), ('cseq', '9 BYE')]
        self.sock.sendto(Message('BYE sip:1201@127.0.0.1 SIP/2.0', hs).wire(), self.phone)

    def run(self):
        while not self.stopped:
            try:
                data, peer = self.sock.recvfrom(65535)
            except (socket.timeout, OSError):
                continue
            if data.startswith(b'SIP/2.0 200'):
                self.roster_ok += 1; continue
            try:
                req = parse(data)
            except ValueError:
                continue
            method, uri = req.start.split()[:2]
            if method == 'REGISTER':
                self.registers += 1; self.phone = peer
                if self.mode == 'old':
                    msg = quote('版本太低，请更新后再试', safe='')
                    self.reply(req, peer, 403, '版本太低，请更新后再试', [('x-linefacet-upgrade',
                        f'required;platform=android;minimum=26.12.300000;current=26.12.270067;url=https%3A%2F%2Fexample.com%2Fapp;message={msg}')])
                else:
                    self.reply(req, peer, 200, 'OK', [('expires', '120'), ('x-linefacet-conference', 'video=1;max=5')])
            elif method == 'INVITE':
                self.invites.append(req); conf = '*' in uri or uri.startswith('sip:meet-')
                sdp = build_audio_sdp('127.0.0.1', 47000 + 2 * len(self.invites), (0,), origin=1).encode()
                extra = [('contact', f'<sip:{MEET if conf else "1202"}@127.0.0.1:{self.port};transport=udp>'), ('content-type', 'application/sdp')]
                if conf:
                    extra.append(('x-linefacet-conference', f'id={MEET};owner=1201;members=1201,1202,1203'))
                to = self.reply(req, peer, 200, 'OK', extra, sdp)
                self.dialog = {'call_id': req.get('call-id'), 'from': req.get('from'), 'to': to}
            elif method == 'ACK':
                self.acks += 1
            elif method == 'BYE':
                self.byes += 1; self.reply(req, peer, 200, 'OK')
            elif method == 'MESSAGE':
                self.controls.append((uri, req.get('content-type'), json.loads(req.body)))
                self.reply(req, peer, *self.control_reply)

    def stop(self):
        self.stopped = True; self.join(2); self.sock.close()


class EndToEnd(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(); self.srv = FakeConferenceServer(); self.srv.start()
        self.bridge = Bridge(str(Path(self.tmp.name) / '1201'), FakePcm)

    def tearDown(self):
        self.bridge.shutdown(); self.srv.stop(); self.tmp.cleanup()

    def send(self, name, *args): self.bridge.submit(name, json.dumps(args))
    def snap(self): return json.loads(self.bridge.snapshot())

    def wait(self, pred, limit=10):
        end = time.monotonic() + limit
        while time.monotonic() < end:
            s = self.snap()
            if pred(s):
                return s
            time.sleep(.03)
        self.fail(json.dumps(self.snap(), ensure_ascii=False)[:2000])

    def connect(self):
        self.send('connect', dict(host='127.0.0.1', port=self.srv.port, user='1201', password='x', domain='NexusLink', transport='UDP', record=False))

    def test_conference_flow(self):
        self.connect()
        s = self.wait(lambda s: s['state'] == 'ready')
        self.assertEqual(s['conference_caps'], {'video': True, 'max': 5})
        # Outside numbers are refused before anything is dialled.
        self.send('conference', ['13800138000'], False)
        self.wait(lambda s: '只能邀请分机' in (s.get('error') or {}).get('text', ''))
        self.assertEqual(self.srv.invites, [])
        # Over the server's limit (max=5 including the organiser).
        self.send('conference', ['1202', '1203', '1204', '1205', '1206'], False)
        self.wait(lambda s: '最多 5 人' in (s.get('error') or {}).get('text', ''))
        # Start: one INVITE to 1202*1203 (own number dropped), asking for the member list.
        self.send('conference', ['1202', '1203', '1201'], False)
        s = self.wait(lambda s: s['state'] == 'active' and s.get('conference'))
        inv = self.srv.invites[-1]
        self.assertTrue(inv.start.startswith('INVITE sip:1202*1203@NexusLink '))
        self.assertEqual(inv.get('x-linefacet-conference'), '1')
        self.assertEqual(s['conference']['id'], MEET)
        self.assertEqual([m['number'] for m in s['conference']['members']], ['1201', '1202', '1203'])
        # The member list arrives as a MESSAGE: answered 200, shown as members, never as an SMS.
        self.srv.push_roster([{'number': '1201', 'state': 'joined', 'muted': False, 'video': False},
                              {'number': '1202', 'state': 'joined', 'muted': True, 'video': False},
                              {'number': '1203', 'state': 'declined', 'muted': False, 'video': False}])
        s = self.wait(lambda s: any(m['number'] == '1203' and m['state'] == 'declined' for m in s['conference']['members']))
        self.assertTrue(next(m for m in s['conference']['members'] if m['number'] == '1202')['muted'])
        self.assertGreaterEqual(self.srv.roster_ok, 1)
        time.sleep(.3); self.assertEqual(self.snap()['messages'], [])
        # Controls go to the conference id.
        self.send('conference_mute', '1202', False)
        self.wait(lambda s: len(self.srv.controls) == 1)
        uri, ctype, body = self.srv.controls[0]
        self.assertEqual((uri, ctype, body), (f'sip:{MEET}@NexusLink', C.ROSTER_TYPE, {'action': 'mute', 'numbers': ['1202'], 'on': False}))
        self.send('conference_add', ['1204'])
        self.wait(lambda s: len(self.srv.controls) == 2)
        self.assertEqual(self.srv.controls[1][2], {'action': 'invite', 'numbers': ['1204']})
        self.srv.control_reply = (403, 'Owner Only')
        self.send('conference_remove', '1203')
        self.wait(lambda s: '只有主持人可以操作' in (s.get('error') or {}).get('text', ''))
        self.assertEqual(self.snap()['state'], 'active')   # a refused control never ends the call
        # The server ends it with BYE.
        self.srv.send_bye()
        s = self.wait(lambda s: s['state'] == 'ready')
        self.assertIsNone(s['conference'])
        # The call record keeps the conference id, so the app can offer "back to the meeting".
        self.assertEqual(s['calls'][0].get('conference'), MEET)

    def test_two_party_call_becomes_a_conference(self):
        self.connect(); self.wait(lambda s: s['state'] == 'ready')
        self.send('dial', '1202')
        s = self.wait(lambda s: s['state'] == 'active')
        self.assertIsNone(s['conference'])
        self.assertEqual(self.srv.invites[0].get('x-linefacet-conference'), '1')   # extensions ask for the list
        t = time.monotonic(); self.send('conference_add', ['1203'])
        s = self.wait(lambda s: s['state'] == 'active' and s.get('conference'))
        self.assertEqual(self.srv.byes, 1)                                          # BYE first …
        self.assertTrue(self.srv.invites[1].start.startswith('INVITE sip:1202*1203@'))   # … then peer*new
        self.assertGreaterEqual(time.monotonic() - t, 1)
        self.send('hangup'); self.wait(lambda s: s['state'] == 'ready')

    def test_outside_number_call_cannot_become_conference(self):
        self.connect(); self.wait(lambda s: s['state'] == 'ready')
        self.send('dial', '13800138000'); self.wait(lambda s: s['state'] == 'active')
        self.assertEqual(self.srv.invites[0].get('x-linefacet-conference'), '')     # outside numbers never ask
        self.send('conference_add', ['1203'])
        self.wait(lambda s: '外线通话不能转为会议' in (s.get('error') or {}).get('text', ''))
        self.assertEqual((self.srv.byes, len(self.srv.invites)), (0, 1))
        self.send('hangup'); self.wait(lambda s: s['state'] == 'ready')

    def test_version_too_low_stops_relogin(self):
        self.srv.mode = 'old'; self.connect()
        s = self.wait(lambda s: s.get('upgrade'))
        self.assertEqual(s['upgrade']['message'], '版本太低，请更新后再试')
        self.assertEqual(s['upgrade']['minimum'], '26.12.300000')
        self.assertEqual(s['upgrade']['url'], 'https://example.com/app')
        self.assertEqual(s['state'], 'offline'); self.assertFalse(s['retrying'])
        self.assertNotIn('密码', s['detail'])
        n = self.srv.registers; time.sleep(3.5)
        self.assertEqual(self.srv.registers, n)                                      # no automatic re-login
        # The user updated / pressed retry: logs in again.
        self.srv.mode = 'conference'; self.connect()
        s = self.wait(lambda s: s['state'] == 'ready')
        self.assertIsNone(s['upgrade'])


if __name__ == '__main__':
    unittest.main()
