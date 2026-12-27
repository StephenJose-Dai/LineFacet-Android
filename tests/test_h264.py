import os, struct, unittest
from app import h264


def nal(hdr, size):
    return bytes([hdr]) + os.urandom(size - 1)


def annexb(nals):
    return b''.join(h264.START + n for n in nals)


class H264Rtp(unittest.TestCase):
    def test_iter_nals_both_start_codes(self):
        a = nal(0x67, 10); b = nal(0x68, 6); c = nal(0x65, 40)
        buf = h264.START + a + b'\x00\x00\x01' + b + h264.START + c
        self.assertEqual(list(h264.iter_nals(buf)), [a, b, c])

    def test_single_nal_roundtrip(self):
        au = [nal(0x41, 300)]
        pkts, seq = h264.packetize(au, 100, 9000, 0xABCD, payload_mtu=1200)
        self.assertEqual(len(pkts), 1)
        self.assertEqual(seq, 101)
        self.assertTrue(pkts[0][1] & 0x80)                 # marker on last packet
        self.assertEqual(pkts[0][1] & 0x7F, 96)            # payload type
        dep = h264.Depacketizer()
        out = dep.push(pkts[0][12:], True)
        self.assertEqual(out, annexb(au))

    def test_fu_a_fragmentation_roundtrip(self):
        big = nal(0x65, 5000)                              # one large IDR slice -> FU-A
        pkts, _ = h264.packetize([big], 0, 9000, 1, payload_mtu=1200)
        self.assertGreater(len(pkts), 1)
        for p in pkts[:-1]:
            self.assertFalse(p[1] & 0x80)                  # marker only on the last
        self.assertTrue(pkts[-1][1] & 0x80)
        # every fragment is FU-A, within the size budget, S on first, E on last
        payloads = [p[12:] for p in pkts]
        self.assertTrue(all((pl[0] & 0x1F) == h264.FU_A for pl in payloads))
        self.assertTrue(all(len(pl) <= 1200 for pl in payloads))
        self.assertTrue(payloads[0][1] & 0x80)
        self.assertTrue(payloads[-1][1] & 0x40)
        dep = h264.Depacketizer(); out = None
        for i, pl in enumerate(payloads):
            out = dep.push(pl, i == len(payloads) - 1)
        self.assertEqual(out, annexb([big]))

    def test_access_unit_sps_pps_idr(self):
        sps = nal(0x67, 12); pps = nal(0x68, 5); idr = nal(0x65, 4000)
        pkts, _ = h264.packetize([sps, pps, idr], 7, 18000, 42, payload_mtu=1000)
        # SPS+PPS aggregate into a STAP-A, IDR becomes several FU-A, marker only at the very end
        self.assertTrue((pkts[0][12] & 0x1F) == h264.STAP_A)
        self.assertEqual(sum(1 for p in pkts if p[1] & 0x80), 1)
        self.assertTrue(pkts[-1][1] & 0x80)
        dep = h264.Depacketizer(); out = None
        for i, p in enumerate(pkts):
            out = dep.push(p[12:], bool(p[1] & 0x80))
        self.assertEqual(out, annexb([sps, pps, idr]))

    def test_two_access_units_emit_on_marker(self):
        au1 = [nal(0x41, 200)]; au2 = [nal(0x41, 250)]
        p1, seq = h264.packetize(au1, 0, 3000, 9, payload_mtu=1200)
        p2, _ = h264.packetize(au2, seq, 6000, 9, payload_mtu=1200)
        dep = h264.Depacketizer()
        self.assertEqual(dep.push(p1[0][12:], True), annexb(au1))
        self.assertEqual(dep.push(p2[0][12:], True), annexb(au2))

    def test_broken_fu_is_dropped(self):
        big = nal(0x65, 4000)
        pkts, _ = h264.packetize([big], 0, 9000, 1, payload_mtu=1200)
        dep = h264.Depacketizer()
        # drop the first fragment: the run never starts, nothing is emitted even on marker
        out = None
        for i, p in enumerate(pkts[1:], start=1):
            out = dep.push(p[12:], bool(p[1] & 0x80))
        self.assertIsNone(out)


if __name__ == '__main__':
    unittest.main()
