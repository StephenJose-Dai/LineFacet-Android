"""H.264 video for LAN/relayed extension calls (Linefacet server V26.12.272800+).

SDP: m=video with H.264 Constrained Baseline (payload 96, profile-level-id=42e01f;packetization-mode=1),
b=AS:1500, rtcp-fb nack pli / ccm fir, RTCP on its own port (never rtcp-mux), optional SDES SRTP that
matches the audio stream. A video port of 0 in the answer means "audio only". Media may be relayed by
the server, so the address is not restricted to the LAN. The actual H.264 encode/decode is MediaCodec
on Android; this module only negotiates and moves RTP (see VideoSession)."""
import ipaddress, random, secrets, socket, struct, threading, time
from . import h264
from .video import media_layout

PT = 96
RTCP_PSFB = 206  # payload-specific feedback (PLI FMT=1, FIR FMT=4)


def _rtcp_pli(sender_ssrc, media_ssrc):
    return struct.pack('!BBHII', 0x81, RTCP_PSFB, 2, sender_ssrc & 0xFFFFFFFF, media_ssrc & 0xFFFFFFFF)
PROFILE = 'profile-level-id=42e01f;packetization-mode=1'
DIRECTIONS = ('sendrecv', 'sendonly', 'recvonly', 'inactive')


def _conn(lines):
    return next((x[9:] for x in lines if x.startswith('c=IN IP4 ')), None)


def _direction(lines):
    return next((x[2:] for x in lines if x in ('a=sendrecv', 'a=sendonly', 'a=recvonly', 'a=inactive')), None)


def _rtcp_port(lines):
    for x in lines:
        if x.startswith('a=rtcp:'):
            tok = x[7:].split()
            if tok and tok[0].isdigit():
                return int(tok[0])
    return None


def video_offer(host, port, *, secure_key=None, rtcp_port=None, direction='sendrecv'):
    """Build an H.264 m=video section. secure_key (30 bytes) switches to RTP/SAVP with an SDES crypto line."""
    if direction not in DIRECTIONS:
        raise ValueError('无效视频方向')
    host = str(ipaddress.IPv4Address(host))
    port = int(port)
    if not 0 <= port <= 65535:
        raise ValueError('视频 RTP 端口无效')
    proto = 'RTP/SAVP' if secure_key is not None else 'RTP/AVP'
    lines = [f'm=video {port} {proto} {PT}', f'c=IN IP4 {host}', 'b=AS:1500',
             f'a=rtpmap:{PT} H264/90000', f'a=fmtp:{PT} {PROFILE}',
             f'a=rtcp-fb:{PT} nack pli', f'a=rtcp-fb:{PT} ccm fir']
    if rtcp_port:
        lines.append(f'a=rtcp:{int(rtcp_port)}')
    if secure_key is not None:
        from .secure_media import crypto_line
        lines.append(crypto_line(secure_key).strip())
    lines.append(f'a={direction}')
    return '\r\n'.join(lines) + '\r\n'


def disabled_video(offer_fields):
    """A rejected video section, keeping the m-line but with port 0 (spec: do not drop the line)."""
    return 'm=video 0 ' + offer_fields[2] + ' ' + ' '.join(offer_fields[3:]) + '\r\n'


def answer_layout(audio_sdp, offer_sdp, video=None):
    """Build an answer that keeps the offer's m-line order. The video section becomes our H.264 reply
    when `video` is given (dict: local_host, local_port, rtcp_port, secure_key), otherwise m=video 0
    (declined, line kept per spec). Unknown media are rejected with port 0."""
    _, sections = media_layout(offer_sdp)
    start, sep, body = audio_sdp.partition('m=audio ')
    if not sep:
        raise ValueError('缺少本地音频描述')
    audio = sep + body
    out = [start]; selected = False
    for i, (fields, lines) in enumerate(sections):
        if fields[0] == 'audio' and not selected:
            out.append(audio); selected = True
        elif video and i == video['index']:
            out.append(video_offer(video['local_host'], video['local_port'],
                                   secure_key=video.get('secure_key'), rtcp_port=video.get('rtcp_port'),
                                   direction=video.get('direction', 'sendrecv')))
        elif fields[0] == 'video':
            out.append(disabled_video(fields))
        else:
            out.append('m=' + fields[0] + ' 0 ' + fields[2] + ' ' + ' '.join(fields[3:]) + '\r\n')
    if not selected:
        raise ValueError('对端未提供音频')
    return ''.join(out)


def parse_video(sdp):
    """Return the peer's video description, or None if there is no usable H.264 video.
    A port of 0 returns {'disabled': True, 'index': i} so the answer can keep the m-line order."""
    session, sections = media_layout(sdp)
    for i, (fields, lines) in enumerate(sections):
        if fields[0] != 'video':
            continue
        if not fields[1].isdigit():
            return None
        port = int(fields[1])
        if port == 0:
            return {'disabled': True, 'index': i}
        proto = fields[2]
        if proto not in ('RTP/AVP', 'RTP/SAVP') or str(PT) not in fields[3:]:
            return None
        if not any(x.upper().startswith((f'A=RTPMAP:{PT} H264/90000')) for x in lines):
            return None
        direction = _direction(lines) or _direction(session) or 'sendrecv'
        try:
            addr = ipaddress.IPv4Address(_conn(lines) or _conn(session) or '')
        except ValueError:
            return None
        secure = proto == 'RTP/SAVP'
        key = None
        if secure:
            from .secure_media import parse_crypto
            key = parse_crypto([x[9:] for x in lines if x.lower().startswith('a=crypto:')])
        rtcp = _rtcp_port(lines)
        return {'host': str(addr), 'port': port, 'rtcp_port': rtcp if rtcp else port + 1,
                'secure': secure, 'remote_key': key, 'direction': direction, 'index': i, 'disabled': False}
    return None


class VideoSession:
    """Moves one H.264 video stream over RTP, with its own RTCP port. source() supplies encoded access
    units from MediaCodec as (annexb_bytes, pts_us) or bytes or None; sink(annexb) delivers received
    access units to the decoder; keyframe_request() fires when the peer asks for a keyframe (PLI/FIR)
    or when loss is seen locally (so the far side refreshes). SRTP is used when secure=(local,remote)."""
    def __init__(self):
        self.rtp = self.rtcp = None
        base = None
        for _ in range(60):
            p = random.randrange(20000, 60000, 2)
            rtp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            rtcp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            try:
                rtp.bind(('', p)); rtcp.bind(('', p + 1))
                rtp.settimeout(.2); rtcp.settimeout(.2)
                self.rtp, self.rtcp, base = rtp, rtcp, p; break
            except OSError:
                rtp.close(); rtcp.close(); continue
        if base is None:
            raise RuntimeError('没有可用的视频 RTP/RTCP 端口对')
        self.port = base; self.rtcp_port = base + 1
        self.stop = threading.Event(); self.threads = []; self.paused = False; self.error = ''
        # False while our camera is off: the other side's picture still comes in (each side decides for itself)
        self.send_on = True
        self.ssrc = secrets.randbits(32); self.peer_ssrc = 0; self.srtp = None

    def start(self, peer, source, sink=None, keyframe_request=None, secure=None, pt=PT):
        if self.threads or self.stop.is_set():
            raise RuntimeError('视频会话已开始或关闭')
        host = str(ipaddress.IPv4Address(peer['host'])); port = int(peer['port'])
        if not 1 <= port <= 65535:
            raise ValueError('无效视频端口')
        self.remote = (host, port); self.remote_rtcp = (host, int(peer.get('rtcp_port') or port + 1))
        mtu = 1200 if secure is None else 1150  # leave headroom for the SRTP auth tag
        if secure is not None:
            from .secure_media import Pair
            self.srtp = Pair(secure[0], secure[1])
        last_pli = [0.0]

        def send_pli():
            now = time.monotonic()
            if now - last_pli[0] < 1:
                return
            last_pli[0] = now
            pkt = _rtcp_pli(self.ssrc, self.peer_ssrc)
            try:
                if self.srtp:
                    pkt = self.srtp.protect(pkt, rtcp=True)
                self.rtcp.sendto(pkt, self.remote_rtcp)
            except Exception:
                pass

        def sender():
            seq = secrets.randbelow(65536)
            try:
                while not self.stop.is_set():
                    item = None if (self.paused or not self.send_on) else source()
                    if item:
                        au, pts = item if isinstance(item, tuple) else (item, None)
                        nals = list(h264.iter_nals(au)) if au else []
                        if nals:
                            ts = (int(pts * 9 // 100) if pts is not None else int(time.monotonic() * 90000)) & 0xFFFFFFFF
                            pkts, seq = h264.packetize(nals, seq, ts, self.ssrc, pt=pt, payload_mtu=mtu)
                            for p in pkts:
                                if self.stop.is_set():
                                    break
                                try:
                                    self.rtp.sendto(self.srtp.protect(p) if self.srtp else p, self.remote)
                                except Exception:
                                    pass
                    self.stop.wait(.005 if item else .04)
            except Exception as e:
                if not self.stop.is_set():
                    self.error = str(e); self.stop.set()

        def receiver():
            dep = h264.Depacketizer(); expect = None
            while not self.stop.is_set():
                try:
                    data, _ = self.rtp.recvfrom(1500)
                except socket.timeout:
                    continue
                except OSError:
                    break
                if self.paused:
                    continue
                try:
                    if self.srtp:
                        data = self.srtp.unprotect(data)
                except Exception:
                    continue
                cc = data[0] & 0x0F if data else 0
                hlen = 12 + 4 * cc
                if len(data) < hlen or (data[0] & 0xC0) != 0x80:
                    continue
                seq = (data[2] << 8) | data[3]; marker = bool(data[1] & 0x80)
                self.peer_ssrc = struct.unpack('!I', data[8:12])[0]
                if expect is not None and seq != expect:
                    dep.reset(); send_pli()      # a gap: drop the broken unit and ask for a fresh keyframe
                expect = (seq + 1) & 0xFFFF
                au = dep.push(data[hlen:], marker)
                if au and sink:
                    try:
                        sink(au)
                    except Exception:
                        pass

        def rtcp_reader():
            while not self.stop.is_set():
                try:
                    data, _ = self.rtcp.recvfrom(1500)
                except socket.timeout:
                    continue
                except OSError:
                    break
                try:
                    if self.srtp:
                        data = self.srtp.unprotect(data, rtcp=True)
                except Exception:
                    continue
                i = 0
                while i + 4 <= len(data):
                    pt_ = data[i + 1]; fmt = data[i] & 0x1F
                    size = (((data[i + 2] << 8) | data[i + 3]) + 1) * 4
                    if size <= 0:
                        break
                    if pt_ == RTCP_PSFB and fmt in (1, 4) and keyframe_request:  # PLI or FIR
                        try:
                            keyframe_request()
                        except Exception:
                            pass
                    i += size

        self.threads = [threading.Thread(target=fn, daemon=True) for fn in (sender, receiver, rtcp_reader)]
        for t in self.threads:
            t.start()

    def request_keyframe(self):
        """Ask the peer (via RTCP PLI) to send a keyframe, e.g. right after answering."""
        pkt = _rtcp_pli(self.ssrc, self.peer_ssrc)
        try:
            if self.srtp:
                pkt = self.srtp.protect(pkt, rtcp=True)
            self.rtcp.sendto(pkt, self.remote_rtcp)
        except Exception:
            pass

    def close(self):
        self.stop.set()
        for s in (self.rtp, self.rtcp):
            try:
                s.close()
            except Exception:
                pass
        for t in self.threads:
            if t is not threading.current_thread() and t.is_alive():
                t.join(1)
        if self.srtp:
            try:
                self.srtp.close()
            except Exception:
                pass
            self.srtp = None
