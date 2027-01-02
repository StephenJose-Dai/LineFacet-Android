"""发送位置 / 共享实时位置 (docs/server/实时位置共享.md)."""
import queue, time, types, unittest
from app.sip import parse_location, LOCATION_TYPE
import client


class LiveLocation(unittest.TestCase):
    def test_parse(self):
        self.assertEqual(LOCATION_TYPE, 'application/vnd.linefacet.location+json')
        d = parse_location(b'{"v":1,"op":"update","session":"ab12","lat":22.54321,"lon":114.05,"acc":12.5,"time":1798761600}')
        self.assertEqual(d, {'op': 'update', 'session': 'ab12', 'lat': 22.54321, 'lon': 114.05, 'acc': 12.5, 'time': 1798761600})
        self.assertEqual(parse_location(b'{"v":1,"op":"stop","session":"ab12"}')['op'], 'stop')
        self.assertIsNone(parse_location(b'{"op":"update","lat":91,"lon":0}'))          # out of range
        self.assertIsNone(parse_location(b'{"op":"update","lat":"x","lon":0}'))
        self.assertIsNone(parse_location(b'{"op":"other"}'))
        self.assertIsNone(parse_location(b'not json'))
        self.assertIsNone(parse_location(b'{"op":"update","lat":NaN,"lon":0}'))

    def phone(self, status=200):
        p = client.Phone.__new__(client.Phone)
        p.events = queue.Queue(); p.live_in = {}; p.live_error = None
        sent = []
        p.client = types.SimpleNamespace(registered=True, send_live_location=lambda t, d: (sent.append((t, d)), status)[1])
        return p, sent

    def test_send_and_refusals(self):
        p, sent = self.phone()
        p.live_location('1203', 'start', 22.5, 114.0, 8, 's1')
        self.assertEqual(sent[0][0], '1203')
        self.assertEqual({k: sent[0][1][k] for k in ('v', 'op', 'session', 'lat', 'lon', 'acc')}, {'v': 1, 'op': 'start', 'session': 's1', 'lat': 22.5, 'lon': 114.0, 'acc': 8.0})
        self.assertIsNone(p.live_error)
        p.live_location('1203', 'stop', session='s1')
        self.assertNotIn('lat', sent[1][1])
        p, _ = self.phone(415)
        p.live_location('1203', 'start', 1, 2, 3, 's')
        self.assertIn('服务端暂不支持', p.live_error['text'])
        p, _ = self.phone(480)
        p.live_location('1203', 'update', 1, 2, 3, 's')
        self.assertIn('不在线', p.live_error['text'])

    def test_incoming_and_timeout(self):
        p, _ = self.phone()
        p._location_in('1203', {'op': 'start', 'session': 's', 'lat': 1.0, 'lon': 2.0, 'acc': 5.0, 'time': 0})
        self.assertEqual(p.live_rows()['1203']['lat'], 1.0)
        p.live_in['1203']['at'] = time.time() - 61                 # silent for a minute = stopped
        self.assertEqual(p.live_rows(), {})
        p._location_in('1203', {'op': 'start', 'session': 's', 'lat': 1.0, 'lon': 2.0, 'acc': 5.0, 'time': 0})
        p._location_in('1203', {'op': 'stop', 'session': 's', 'time': 0})
        self.assertEqual(p.live_rows(), {})


if __name__ == '__main__':
    unittest.main()
