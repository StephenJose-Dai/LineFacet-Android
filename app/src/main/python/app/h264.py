"""H.264 over RTP, RFC 6184 (packetization-mode=1): single NAL units, FU-A fragmentation and
STAP-A aggregation. Payload type and timestamps are set by the caller; one access unit shares a
timestamp and the last packet of it carries the RTP marker bit. The engine never encodes or decodes
H.264 itself: Android's MediaCodec produces and consumes the Annex B access units handled here.
"""
import struct

FU_A = 28
STAP_A = 24
START = b'\x00\x00\x00\x01'


def iter_nals(annexb):
    """Yield NAL units (each including its 1-byte header, without the start code) from an Annex B buffer."""
    data = bytes(annexb)
    i, n = 0, len(data)
    # find first start code
    starts = []
    j = 0
    while j + 3 <= n:
        if data[j] == 0 and data[j + 1] == 0:
            if data[j + 2] == 1:
                starts.append((j, 3)); j += 3; continue
            if j + 4 <= n and data[j + 2] == 0 and data[j + 3] == 1:
                starts.append((j, 4)); j += 4; continue
        j += 1
    for k, (pos, sclen) in enumerate(starts):
        begin = pos + sclen
        end = starts[k + 1][0] if k + 1 < len(starts) else n
        nal = data[begin:end]
        if nal:
            yield nal


def nal_type(nal):
    return nal[0] & 0x1F


def _rtp(marker, pt, seq, ts, ssrc, payload):
    return struct.pack('!BBHII', 0x80, (pt & 0x7F) | (0x80 if marker else 0), seq & 0xFFFF, ts & 0xFFFFFFFF, ssrc & 0xFFFFFFFF) + payload


def stap_a(nals):
    """Aggregate small NAL units (typically SPS+PPS) into one STAP-A payload."""
    f_nri = 0
    body = bytearray()
    for nal in nals:
        f_nri = max(f_nri, nal[0] & 0xE0)
        body += struct.pack('!H', len(nal)) + nal
    return bytes([f_nri | STAP_A]) + bytes(body)


def packetize(nals, seq, ts, ssrc, pt=96, payload_mtu=1200, aggregate=True):
    """Packetise one access unit (a list of NAL units, each with its header byte) into RTP packets.

    Small SPS/PPS are aggregated into one STAP-A when aggregate is set; large NAL units use FU-A.
    Returns (packets, next_seq). The last packet of the access unit has the marker bit set.
    """
    units = []
    if aggregate:
        pending = []
        for nal in nals:
            t = nal_type(nal)
            if t in (7, 8) and len(nal) <= payload_mtu - 3:  # parameter sets -> try to aggregate
                pending.append(nal); continue
            if len(pending) >= 2:
                units.append(('stap', pending)); pending = []
            elif pending:
                units.append(('nal', pending.pop()))
            units.append(('nal', nal))
        if len(pending) >= 2:
            units.append(('stap', pending))
        elif pending:
            units.append(('nal', pending[0]))
    else:
        units = [('nal', nal) for nal in nals]

    packets = []
    for idx, (kind, item) in enumerate(units):
        last_unit = idx == len(units) - 1
        if kind == 'stap':
            payload = stap_a(item)
            packets.append(_rtp(last_unit, pt, seq, ts, ssrc, payload)); seq = (seq + 1) & 0xFFFF
            continue
        nal = item
        if len(nal) <= payload_mtu:
            packets.append(_rtp(last_unit, pt, seq, ts, ssrc, nal)); seq = (seq + 1) & 0xFFFF
        else:
            nri = nal[0] & 0xE0
            typ = nal[0] & 0x1F
            body = nal[1:]
            step = payload_mtu - 2
            offs = list(range(0, len(body), step))
            for j, off in enumerate(offs):
                s = 1 if j == 0 else 0
                e = 1 if j == len(offs) - 1 else 0
                fu = bytes([nri | FU_A, (s << 7) | (e << 6) | typ]) + body[off:off + step]
                packets.append(_rtp(last_unit and e == 1, pt, seq, ts, ssrc, fu)); seq = (seq + 1) & 0xFFFF
    return packets, seq


class Depacketizer:
    """Reassembles RTP payloads into Annex B access units. Feed push(payload, marker); it returns a
    complete access unit (start-code framed, ready for MediaCodec) when the marker ends one, else None.
    Tolerates loss: a broken FU-A run is dropped and a keyframe can be requested separately via RTCP."""
    def __init__(self):
        self._nals = []          # completed NAL units of the current access unit
        self._fu = None          # (nal_header_byte, bytearray body) while a FU-A is in progress

    def reset(self):
        self._nals = []; self._fu = None

    def push(self, payload, marker):
        if not payload:
            return self._flush(marker)
        t = payload[0] & 0x1F
        if t == FU_A:
            if len(payload) < 2:
                self._fu = None
            else:
                start = (payload[1] & 0x80) != 0
                end = (payload[1] & 0x40) != 0
                if start:
                    hdr = (payload[0] & 0xE0) | (payload[1] & 0x1F)
                    self._fu = (hdr, bytearray(payload[2:]))
                elif self._fu is not None:
                    self._fu[1].extend(payload[2:])
                if end and self._fu is not None:
                    self._nals.append(bytes([self._fu[0]]) + bytes(self._fu[1])); self._fu = None
        elif t == STAP_A:
            i = 1
            while i + 2 <= len(payload):
                size = (payload[i] << 8) | payload[i + 1]; i += 2
                if size == 0 or i + size > len(payload):
                    break
                self._nals.append(payload[i:i + size]); i += size
        elif 1 <= t <= 23:
            self._nals.append(bytes(payload)); self._fu = None
        return self._flush(marker)

    def _flush(self, marker):
        if not marker or not self._nals:
            return None
        au = b''.join(START + nal for nal in self._nals)
        self._nals = []; self._fu = None
        return au
