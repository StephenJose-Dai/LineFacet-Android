import os, time, unittest
from app import video_h264 as vh


def nal(hdr, size):
    return bytes([hdr]) + os.urandom(size - 1)


def access_unit(idr=True):
    # an IDR access unit carries SPS+PPS+IDR; a P-frame is a single slice
    if idr:
        return b'\x00\x00\x00\x01' + nal(0x67, 12) + b'\x00\x00\x00\x01' + nal(0x68, 5) + b'\x00\x00\x00\x01' + nal(0x65, 6000)
    return b'\x00\x00\x00\x01' + nal(0x41, 1800)


class H264Sdp(unittest.TestCase):
    def test_offer_and_parse(self):
        offer = vh.video_offer('192.168.1.20', 40002, rtcp_port=40003)
        self.assertIn('m=video 40002 RTP/AVP 96', offer)
        self.assertIn('a=fmtp:96 profile-level-id=42e01f;packetization-mode=1', offer)
        self.assertIn('a=rtcp-fb:96 nack pli', offer)
        self.assertIn('a=rtcp:40003', offer)
        sdp = 'v=0\r\no=- 1 1 IN IP4 10.0.0.5\r\ns=-\r\nt=0 0\r\nm=audio 40000 RTP/AVP 8\r\nc=IN IP4 10.0.0.5\r\na=rtpmap:8 PCMA/8000\r\n' + vh.video_offer('10.0.0.5', 50000)
        v = vh.parse_video(sdp)
        self.assertEqual((v['host'], v['port'], v['rtcp_port'], v['secure'], v['disabled']), ('10.0.0.5', 50000, 50001, False, False))

    def test_disabled_video_port_zero(self):
        sdp = 'v=0\r\nm=video 0 RTP/AVP 96\r\nc=IN IP4 1.2.3.4\r\na=rtpmap:96 H264/90000\r\n'
        v = vh.parse_video(sdp)
        self.assertTrue(v['disabled'])

    def test_non_h264_rejected(self):
        sdp = 'v=0\r\nm=video 5000 RTP/AVP 26\r\nc=IN IP4 1.2.3.4\r\na=rtpmap:26 JPEG/90000\r\n'
        self.assertIsNone(vh.parse_video(sdp))


class H264SessionLoopback(unittest.TestCase):
    def test_bidirectional_h264_and_keyframe(self):
        a, b = vh.VideoSession(), vh.VideoSession()
        got_a, got_b = [], []
        key_a = []
        idr, pf = access_unit(True), access_unit(False)
        frames = iter([idr] + [pf] * 200)
        def src():
            try:
                return (next(frames), None)
            except StopIteration:
                return (pf, None)
        try:
            a.start({'host': '127.0.0.1', 'port': b.port, 'rtcp_port': b.rtcp_port},
                    source=src, sink=got_b.append, keyframe_request=lambda: key_a.append(1))
            b.start({'host': '127.0.0.1', 'port': a.port, 'rtcp_port': a.rtcp_port},
                    source=src, sink=got_a.append)
            deadline = time.monotonic() + 5
            while time.monotonic() < deadline and (not got_a or not got_b):
                time.sleep(.05)
            self.assertTrue(got_a and got_b, (a.error, b.error))
            # the decoded access units are start-code framed and carry the IDR slice NAL (type 5)
            sample = got_b[0]
            self.assertTrue(sample.startswith(b'\x00\x00\x00\x01'))
            types = {n[0] & 0x1F for n in __import__('app.h264', fromlist=['x']).iter_nals(sample)}
            self.assertTrue(types & {5, 1})
            # a RTCP PLI from b reaches a's keyframe_request
            b.request_keyframe()
            deadline = time.monotonic() + 3
            while time.monotonic() < deadline and not key_a:
                time.sleep(.05)
            self.assertTrue(key_a)
        finally:
            a.close(); b.close()


if __name__ == '__main__':
    unittest.main()
