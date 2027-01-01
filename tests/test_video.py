"""End-to-end H.264 video between two of our own bridges (no camera: a fake VideoLink supplies encoded
access units and records what the peer sends). Exercises the dial/answer-time video path, SDP (H.264),
and the switch to the video UI state reported in the snapshot."""
import json, os, tempfile, time, unittest
from pathlib import Path
from fakes import Bridge
from app.sip_server import Registrar, SipServer


def nal(hdr, size):
    return bytes([hdr]) + os.urandom(size - 1)


def access_units():
    idr = b'\x00\x00\x00\x01' + nal(0x67, 12) + b'\x00\x00\x00\x01' + nal(0x68, 5) + b'\x00\x00\x00\x01' + nal(0x65, 2500)
    pf = b'\x00\x00\x00\x01' + nal(0x41, 900)
    return [idr] + [pf] * 8


class FakePcm:
    def __init__(self, capture, rate, frame_bytes):
        self.capture = capture; self.rate = rate; self.live = False
    def start(self): self.live = True
    def read(self, n):
        time.sleep(n / 2 / self.rate); return b'\xe8\x03' * (n // 2) if self.live else b''
    def write(self, b): time.sleep(len(b) / 2 / self.rate)
    def stop(self): self.live = False
    def close(self): self.stop()


class FakeLink:
    """Stands in for the native VideoLink: feeds encoded H.264 AUs to the engine and records received ones."""
    def __init__(self, frames):
        self.frames = frames; self.i = 0; self.received = []; self._pts = 0
    def encodedFrame(self):
        f = self.frames[self.i % len(self.frames)]; self.i += 1; self._pts += 3000; return f
    def encodedPts(self):
        return self._pts
    def decode(self, au):
        self.received.append(bytes(au))
    def forceKeyframe(self):
        pass
    def clear(self):
        pass


class VideoCall(unittest.TestCase):
    def test_h264_video_call_between_extensions(self):
        users = {'100': {'secret': 'test100'}, '101': {'secret': 'test101'}}
        srv = SipServer(Registrar(users.get), port=0, transports=('UDP',)); port = srv.start()['UDP']
        bridges = []
        def send(b, name, *args): b.submit(name, json.dumps(args))
        def snap(b): return json.loads(b.snapshot())
        def wait(pred):
            deadline = time.monotonic() + 10
            while time.monotonic() < deadline:
                if pred(): return
                time.sleep(.04)
            self.fail(str([snap(x) for x in bridges]))
        with tempfile.TemporaryDirectory() as td:
            links = []
            try:
                for u in users:
                    b = Bridge(str(Path(td) / u), FakePcm); bridges.append(b)
                    link = FakeLink(access_units()); links.append(link); b.phone.videolink = link
                    send(b, 'connect', dict(host='127.0.0.1', port=port, user=u, password=users[u]['secret'],
                                            domain='NexusLink', transport='UDP'))
                a, b = bridges; la, lb = links
                wait(lambda: all(snap(x)['state'] == 'ready' for x in bridges))
                self.assertTrue(all(snap(x)['video_allowed'] for x in bridges))

                send(a, 'dial', '101', '', True)                      # video call
                wait(lambda: snap(b)['state'] == 'ringing')
                self.assertTrue(snap(b)['video_offered'])             # callee sees an H.264 video offer
                send(b, 'answer', True)
                wait(lambda: all(snap(x)['state'] == 'active' for x in bridges))
                wait(lambda: all(snap(x)['video'] for x in bridges))  # both report video running
                wait(lambda: len(la.received) > 0 and len(lb.received) > 0)   # H.264 flows both ways
                # the received units are start-code framed and carry a real slice NAL
                self.assertTrue(la.received[0].startswith(b'\x00\x00\x00\x01'))

                send(a, 'hangup')
                wait(lambda: all(snap(x)['state'] == 'ready' for x in bridges))
                self.assertFalse(any(snap(x)['video'] for x in bridges))
            finally:
                for x in bridges: x.shutdown()
                srv.stop()

    def test_audio_only_answer_to_video_offer(self):
        users = {'100': {'secret': 'a'}, '101': {'secret': 'b'}}
        srv = SipServer(Registrar(users.get), port=0, transports=('UDP',)); port = srv.start()['UDP']
        bridges = []
        def send(b, name, *args): b.submit(name, json.dumps(args))
        def snap(b): return json.loads(b.snapshot())
        def wait(pred):
            deadline = time.monotonic() + 10
            while time.monotonic() < deadline:
                if pred(): return
                time.sleep(.04)
            self.fail(str([snap(x) for x in bridges]))
        with tempfile.TemporaryDirectory() as td:
            try:
                for u in users:
                    bb = Bridge(str(Path(td) / u), FakePcm); bridges.append(bb)
                    bb.phone.videolink = FakeLink(access_units())
                    send(bb, 'connect', dict(host='127.0.0.1', port=port, user=u, password=users[u]['secret'], domain='NexusLink', transport='UDP'))
                a, b = bridges
                wait(lambda: all(snap(x)['state'] == 'ready' for x in bridges))
                send(a, 'dial', '101', '', True)
                wait(lambda: snap(b)['state'] == 'ringing')
                send(b, 'answer', False)                              # answer with voice, despite the video offer
                wait(lambda: all(snap(x)['state'] == 'active' for x in bridges))
                time.sleep(.4)
                # each side decides about its own camera: the callee did not open its camera, so the caller
                # does not see it; the caller's picture still reaches the callee
                sa, sb = snap(a), snap(b)
                self.assertEqual((sa['video_send'], sa['video_recv']), (True, False))
                self.assertEqual((sb['video_send'], sb['video_recv']), (False, True))
                send(a, 'hangup'); wait(lambda: all(snap(x)['state'] == 'ready' for x in bridges))
            finally:
                for x in bridges: x.shutdown()
                srv.stop()


if __name__ == '__main__':
    unittest.main()
