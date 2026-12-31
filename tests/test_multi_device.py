"""One extension signed in on several devices: the server's client guide (多设备登录, server V26.12.310100+)."""
import types, unittest
from app import sip
from app.conference import device_limit, in_call, elsewhere, elsewhere_text, session_event
from client import emergency, outcome


class MultiDevice(unittest.TestCase):
    def test_refusal_texts(self):
        self.assertEqual(device_limit(''), '')                                   # plain 403: password / version
        self.assertIn('已在其他设备登录', device_limit('replaced'))
        self.assertIn('管理员', device_limit('signed-out'))
        self.assertIn('2 台 Android', device_limit('refused;reason=limit;limit=2;type=android'))
        self.assertIn('最多同时登录 3 台设备', device_limit('refused;reason=limit;limit=3'))
        self.assertIn('不允许在 iPhone / iPad 上登录', device_limit('refused;reason=type;type=ios'))

    def test_in_call_and_elsewhere(self):
        self.assertEqual(in_call('in-call;device=HUAWEI%20Mate%2060'), 'HUAWEI Mate 60')
        self.assertEqual(in_call('in-call'), '')
        self.assertIsNone(in_call(''))
        self.assertEqual(elsewhere('SIP;cause=200;text="Call completed elsewhere"', '%E4%B9%A6%E6%88%BF Android 14'), ('answered', '书房 Android 14'))
        self.assertEqual(elsewhere('SIP;cause=603;text="Declined elsewhere"', ''), ('declined', ''))
        self.assertIsNone(elsewhere('', 'x'))                                    # no Reason: a missed call
        self.assertEqual(elsewhere_text('declined', ''), '已在 其他设备 拒接')

    def test_session_messages(self):
        self.assertEqual(session_event(b'{"v":1,"event":"signed-out","reason":"replaced","by":"HUAWEI Mate 60 Android 14"}'),
                         ('signed-out', '此分机已在 HUAWEI Mate 60 Android 14 登录，本机已退出'))
        self.assertEqual(session_event('{"v":1,"event":"in-call","active":true,"device":"Mate","n":7}'), ('in-call', True, 'Mate', 7))
        self.assertIsNone(session_event('{"v":1,"event":"future"}'))
        self.assertIsNone(session_event('not json'))

    def test_device_info_carries_random_id(self):
        cls = next(v for v in vars(sip).values() if isinstance(v, type) and hasattr(v, '_device_info'))
        obj = types.SimpleNamespace(network='brand=HUAWEI; model=Mate; os=Android 14; app=26.12.270070', login_id='3b0e6c1f9a0d4e2b8c7f6a5d4e3c2b1a')
        self.assertEqual(cls._device_info(obj), 'id=3b0e6c1f9a0d4e2b8c7f6a5d4e3c2b1a; brand=HUAWEI; model=Mate; os=Android 14; app=26.12.270070')
        obj.login_id = 'short'
        self.assertEqual(cls._device_info(obj), 'brand=HUAWEI; model=Mate; os=Android 14; app=26.12.270070')
        self.assertFalse(hasattr(cls, '_instance_param'))

    def test_emergency_numbers_are_never_held_back(self):
        self.assertTrue(all(emergency(n) for n in ('110', '112', '119', '120', '911', 'sip:112@NexusLink')))
        self.assertFalse(emergency('1202'))
        self.assertEqual(outcome(RuntimeError('SIP INVITE 失败：486 x｜此分机正在 Mate 上通话，本机暂时不能拨打'), False), 'line')


if __name__ == '__main__':
    unittest.main()
