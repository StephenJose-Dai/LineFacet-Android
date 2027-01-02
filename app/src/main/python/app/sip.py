"""SIP UDP/TCP/TLS client, bounded transactions and RTP/G.711 media.

Scope: REGISTER, INVITE, ACK, BYE and incoming calls via a configured peer.
Optional SRTP audio and limited plain RTP/JPEG LAN video.
No full RFC dialog implementation or PSTN interoperability claim.
"""
from __future__ import annotations
from .sip_address import sip_host, hostport, udp_family, peer_endpoint
import hashlib, re, secrets, socket, struct, time, threading


def _md5(value: str) -> str:
    return hashlib.md5(value.encode("utf-8")).hexdigest()


def parse_digest_challenge(value: str) -> dict:
    value = value.strip()
    if value.lower().startswith("digest "):
        value = value[7:]
    pairs = {}
    for m in re.finditer(r'([A-Za-z][A-Za-z0-9_-]*)\s*=\s*(?:"((?:\\.|[^"])*)"|([^,\s]+))', value):
        pairs[m.group(1).lower()] = (m.group(2) if m.group(2) is not None else m.group(3)).replace(r'\"', '"')
    if not pairs.get("realm") or not pairs.get("nonce"):
        raise ValueError("SIP Digest challenge 缺少 realm 或 nonce")
    return pairs


def digest_authorization(username, password, method, uri, challenge, nc="00000001", cnonce=None):
    cnonce = cnonce or secrets.token_hex(8)
    realm, nonce = challenge["realm"], challenge["nonce"]
    algorithm = challenge.get("algorithm", "MD5").upper()
    base = algorithm.removesuffix('-SESS')
    names = {'MD5':'md5', 'SHA-256':'sha256', 'SHA-512-256':'sha512_256'}
    if base not in names:
        raise ValueError(f"暂不支持 SIP Digest 算法：{algorithm}")
    def H(value): return hashlib.new(names[base], value.encode('utf-8')).hexdigest()
    ha1 = H(f"{username}:{realm}:{password}")
    if algorithm.endswith('-SESS'):
        ha1 = H(f"{ha1}:{nonce}:{cnonce}")
    ha2 = H(f"{method}:{uri}")
    qop_values = challenge.get("qop", "")
    qop = "auth" if "auth" in [x.strip() for x in qop_values.split(",")] else ""
    if qop_values and not qop: raise ValueError('不支持服务端要求的 Digest qop')
    response = H(f"{ha1}:{nonce}:{nc}:{cnonce}:{qop}:{ha2}") if qop else H(f"{ha1}:{nonce}:{ha2}")
    fields = [f'username="{username}"', f'realm="{realm}"', f'nonce="{nonce}"',
              f'uri="{uri}"', f'response="{response}"', f'algorithm={algorithm}']
    if qop:
        fields += [f"qop={qop}", f"nc={nc}", f'cnonce="{cnonce}"']
    elif algorithm.endswith('-SESS'):
        fields.append(f'cnonce="{cnonce}"')
    if challenge.get("opaque"):
        fields.append(f'opaque="{challenge["opaque"]}"')
    return "Digest " + ", ".join(fields)


def parse_sip_message(data: bytes):
    text = data.decode("utf-8", "replace")
    head, _, body = text.partition("\r\n\r\n")
    lines = head.split("\r\n")
    headers = {}
    for line in lines[1:]:
        if ":" in line:
            k, v = line.split(":", 1); k=k.strip().lower(); headers.setdefault({"v":"via","f":"from","t":"to","i":"call-id","m":"contact","l":"content-length","c":"content-type"}.get(k,k), v.strip())
    status = None
    if lines and lines[0].startswith("SIP/2.0 "):
        try: status = int(lines[0].split()[1])
        except (ValueError, IndexError): pass
    return (lines[0] if lines else ""), headers, body, status


G711_CODECS = {0: 'PCMU/8000', 8: 'PCMA/8000'}
AUDIO_CODECS = {**G711_CODECS, 9:'G722/8000', 111:'opus/48000/2'}
HD_PAYLOADS = (9,111)


def validate_payloads(payloads):
    pts=tuple(dict.fromkeys(payloads))
    if not pts or any(pt not in AUDIO_CODECS for pt in pts):
        raise ValueError('不支持的音频编码')
    return pts


def build_audio_sdp(host, port, payloads, direction="sendrecv", origin=None, version=1, *, secure_key=None, rtcp_port=None, rtcp_host=None):
    import ipaddress
    pts=validate_payloads(payloads)
    if direction not in ("sendrecv","sendonly","recvonly","inactive"):raise ValueError("无效媒体方向")
    address=ipaddress.ip_address(str(host))
    if address.is_unspecified or address.is_multicast:raise ValueError('无效本地媒体地址')
    family=f'IP{address.version}';host=str(address)
    protocol='RTP/SAVP' if secure_key is not None else 'RTP/AVP'
    crypto=''
    if secure_key is not None:
        from .secure_media import crypto_line
        crypto=crypto_line(secure_key)
    rtcp=''
    if rtcp_host is not None and rtcp_port is None:raise ValueError('RTCP 地址须同时指定端口')
    if rtcp_port is not None:
        raddr=ipaddress.ip_address(str(rtcp_host or host))
        if raddr.is_unspecified or raddr.is_multicast or raddr.is_link_local or (raddr.version==4 and int(raddr)==0xffffffff) or not 1<=int(rtcp_port)<=65535 or (str(raddr)==host and int(rtcp_port)==int(port)):raise ValueError('无效 RTCP 地址或端口')
        suffix=f' IN IP{raddr.version} {raddr}' if str(raddr)!=host else ''
        rtcp=f'a=rtcp:{int(rtcp_port)}{suffix}\r\n'
    return (f'v=0\r\no=NexusLink {int(time.time()) if origin is None else origin} {int(version)} IN {family} {host}\r\ns=NexusLink call\r\nc=IN {family} {host}\r\nt=0 0\r\n'
            f'm=audio {int(port)} {protocol} {" ".join(map(str,pts))}\r\n'
            + ''.join(f'a=rtpmap:{pt} {AUDIO_CODECS[pt]}\r\n' for pt in pts)
            + f'a=ptime:20\r\na={direction}\r\n'+rtcp+crypto)


def parse_sdp_audio(body: str, allowed_payloads=(0,8), *, allow_direction=False, secure=False) -> dict:
    """Parse the connection address and first audio media line from SDP."""
    import ipaddress
    session_host=None; media_host=None; session_connection=False; media_connection=False; media=None; codec_map={}; section=None; session_direction=None; media_direction=None; rtcp_port=None; rtcp_host=None; rtcp_unsupported=False; crypto=[]
    for raw in body.splitlines():
        line=raw.strip()
        if line.startswith('m='):
            if section=='audio': break
            section=line[2:].split()[0] if line[2:].split() else ''
            if section=='audio':
                fields=line[8:].split()
                if len(fields)<3 or not all(x.isascii() and x.isdecimal() and len(x)<=3 and int(x)<=127 for x in fields[2:]): raise ValueError('无效 SDP 音频行或负载编号')
                media={'port':int(fields[0]),'protocol':fields[1],'payloads':[int(x) for x in fields[2:]]}
        elif line.startswith('c='):
            host=None
            if line.startswith('c='):
                parts=line.split()
                if len(parts)!=3 or parts[0]!='c=IN' or parts[1] not in ('IP4','IP6'):
                    raise ValueError('无效 SDP 连接地址')
                parsed=ipaddress.ip_address(parts[2])
                if getattr(parsed,'scope_id',None) or parsed.version!=int(parts[1][-1]) or parsed.is_unspecified or parsed.is_multicast or parsed.is_link_local:
                    raise ValueError('无效 SDP 连接地址')
                host=str(parsed)
            if section is None:
                if session_connection:raise ValueError('重复 SDP 会话连接地址')
                session_host=host;session_connection=True
            elif section=='audio':
                if media_connection:raise ValueError('重复 SDP 音频连接地址')
                media_host=host;media_connection=True
        elif line in ('a=sendrecv','a=sendonly','a=recvonly','a=inactive'):
            if section is None:
                if session_direction is not None:raise ValueError('重复 SDP 会话媒体方向')
                session_direction=line[2:]
            elif section=='audio':
                if media_direction is not None:raise ValueError('重复 SDP 音频媒体方向')
                media_direction=line[2:]
        elif section=='audio' and line=='a=rtcp-mux-only':
            raise ValueError('对端要求 RTCP multiplex，本端不支持')
        elif section=='audio' and line.startswith('a=rtcp:'):
            parts=line[7:].split()
            try:
                if rtcp_port is not None:rtcp_unsupported=True
                if len(parts)==4 and parts[1:3] in (['IN','IP4'],['IN','IP6']):
                    rtcp_host=ipaddress.ip_address(parts[3])
                    if rtcp_host.version!=int(parts[2][-1]):raise ValueError('RTCP address family mismatch')
                elif len(parts)!=1:rtcp_unsupported=True
                rtcp_port=int(parts[0])
                if not 1<=rtcp_port<=65535:rtcp_unsupported=True
            except (IndexError,ValueError):rtcp_unsupported=True
        elif section=='audio' and line in ('a=rtcp-mux','a=rtcp-mux-only'):
            rtcp_unsupported=True
        elif section=='audio' and line.startswith('a=crypto:'):crypto.append(line[9:])
        elif section=='audio' and line.startswith('a=rtpmap:'):
            try:
                left,right=line[9:].split(None,1); pt=int(left)
            except (ValueError,TypeError): raise ValueError('无效 SDP 编码映射') from None
            if not 0<=pt<=127 or pt in codec_map:raise ValueError('重复或非法 SDP 编码映射')
            codec_map[pt]=right.strip()
    if not media or not 1<=media['port']<=65535: raise ValueError('无效 SDP 音频端口')
    addr=ipaddress.ip_address((media_host if media_connection else session_host) or '')
    if addr.is_unspecified or addr.is_multicast or addr.is_link_local or (addr.version==4 and int(addr)==0xffffffff): raise ValueError('无效 SDP 音频地址')
    allowed=validate_payloads(allowed_payloads)
    def matches(pt):
        expected=AUDIO_CODECS[pt].upper()
        if pt==111:return codec_map.get(pt,'').upper()==expected
        return codec_map.get(pt,expected).upper() in (expected,expected+'/1')
    negotiated=tuple(dict.fromkeys(pt for pt in media['payloads'] if pt in allowed and matches(pt)))
    if media['protocol']!=('RTP/SAVP' if secure else 'RTP/AVP') or not negotiated:
        raise ValueError('媒体加密模式或编码与配置不匹配')
    if secure:
        from .secure_media import parse_crypto
        media['remote_key']=parse_crypto(crypto)
    elif crypto:raise ValueError('普通 RTP 不接受密钥描述')
    media['direction']=media_direction or session_direction or 'sendrecv'
    if not allow_direction and media['direction']!='sendrecv':raise ValueError('初始通话仅支持双向 SDP 音频')
    if rtcp_host is not None and (rtcp_host.is_unspecified or rtcp_host.is_multicast or rtcp_host.is_link_local or (rtcp_host.version==4 and int(rtcp_host)==0xffffffff)):rtcp_unsupported=True
    if (rtcp_host is None or rtcp_host==addr) and rtcp_port==media['port']:rtcp_unsupported=True
    media['rtcp_port']=0 if rtcp_unsupported else (rtcp_port or (media['port']+1 if media['port']<65535 else 0)); media['rtcp_host']=str(rtcp_host or addr); media['host']=str(addr); media['codecs']=codec_map; media['negotiated_payloads']=negotiated; media['payload_type']=negotiated[0]
    return media


def validate_media_advertise(host='',port=0):
    """Explicit static IPv4/IPv6 media mapping. Does not open NAT rules."""
    import ipaddress
    host=str(host or '').strip();port=int(port or 0)
    if host:
        addr=ipaddress.ip_address(host)
        if getattr(addr,'scope_id',None) or addr.is_unspecified or addr.is_multicast or addr.is_loopback or addr.is_link_local or (addr.version==4 and int(addr)==0xffffffff):
            raise ValueError('媒体映射须使用有效可达单播 IPv4/IPv6 地址')
        host=str(addr)
    if not 0<=port<=65534 or (port and not host):raise ValueError('媒体映射端口须为0或1–65534，指定端口须指定地址')
    return host,port


def video_sends(direction):
    """Whether the side that wrote this SDP direction sends its picture."""
    return direction not in ('recvonly','inactive')


def video_receives(direction):
    return direction not in ('sendonly','inactive')


def video_answer_direction(peer, we_send):
    """Our video direction in an answer. Each side decides only about its own camera: we send when we want to
    and the peer receives; we receive whatever the peer sends."""
    s=bool(we_send) and video_receives(peer);r=video_sends(peer)
    return 'sendrecv' if s and r else 'sendonly' if s else 'recvonly' if r else 'inactive'



# 未读、已读与离线消息 (server V27.01.011100, docs/server/未读已读与离线消息.md)
STATUS_TYPE='application/vnd.linefacet.status+json'
def message_id(call_id,sender):
    """The id every side computes for a message: SHA-256(Call-ID + NUL + sender extension), first 32 hex digits."""
    import hashlib
    return hashlib.sha256(f'{call_id}\0{sender}'.encode('utf-8')).hexdigest()[:32]
def parse_status(body):
    """A status notice {"v":1,"state":"read","from":"1201","to":"1202","ids":[…],"at":…} or None."""
    import json as _json
    try:d=_json.loads(body.decode('utf-8'))
    except Exception:return None
    if not isinstance(d,dict) or not isinstance(d.get('state'),str) or not isinstance(d.get('ids'),list):return None
    ids=[i.lower() for i in d['ids'][:2000] if isinstance(i,str) and re.fullmatch(r'[0-9A-Fa-f]{32}',i)]
    return {'state':d['state'],'from':str(d.get('from') or ''),'to':str(d.get('to') or ''),'ids':ids,'at':d.get('at') if isinstance(d.get('at'),int) else None}
# no answer from the server (or one of these): the message stays here and is sent again with the same Call-ID
RETRY_CODES=(408,500,502,503,504)

LOCATION_TYPE='application/vnd.linefacet.location+json'
def parse_location(body):
    """{"v":1,"op":"start"|"update"|"stop","session":"…","lat":..,"lon":..,"acc":..,"time":..} (WGS-84) or None."""
    import json as _json, math
    try:d=_json.loads(body.decode('utf-8'))
    except Exception:return None
    if not isinstance(d,dict) or d.get('op') not in ('start','update','stop'):return None
    out={'op':d['op'],'session':str(d.get('session',''))[:64]}
    if d['op']!='stop':
        try:lat,lon=float(d['lat']),float(d['lon']);acc=float(d.get('acc',0) or 0)
        except (KeyError,TypeError,ValueError):return None
        if not (math.isfinite(lat) and math.isfinite(lon) and -90<=lat<=90 and -180<=lon<=180):return None
        out.update(lat=lat,lon=lon,acc=max(0.0,min(acc,100000.0)))
    try:out['time']=int(d.get('time',0) or 0)
    except (TypeError,ValueError):out['time']=0
    return out

class VideoGlare(RuntimeError):
    """491: both sides asked at the same time; try again after 1–2 seconds."""


class VideoCancelled(RuntimeError):
    """The user withdrew the video request."""


class HoldUncertain(RuntimeError):
    """The peer may have changed media state; keep audio closed until hangup."""


class CallCancelled(RuntimeError):
    def __init__(self, message, answered=False):
        super().__init__(message);self.answered=answered


class TracedSocket:
    """Shows each SIP message to the client's trace function; otherwise the socket itself."""
    def __init__(self,sock,client):self._sock=sock;self._client=client
    def __getattr__(self,name):return getattr(self._sock,name)
    def sendto(self,data,address):self._client.trace('发出',data);return self._sock.sendto(data,address)
    def recvfrom(self,size):data,peer=self._sock.recvfrom(size);self._client.trace('收到',data);return data,peer


class SipClient:
    """Synchronous SIP client using one configured proxy connection."""
    def __init__(self, server, port, username, password, domain=None, transport="UDP", timeout=5, sock=None, tls_ca=None, payloads=(0,8), secure_media=False, media_advertise_host="", media_advertise_port=0, stun_host="", stun_port=3478, turn_host="", turn_port=3478, turn_user="", turn_password="", ice_enabled=False, ice_bind_host=''):
        self.ice_enabled=bool(ice_enabled);self.ice_agent=None
        self.ice_bind_host=str(ice_bind_host or '').strip()
        if self.ice_bind_host:
            if not self.ice_enabled:raise ValueError('指定 ICE 本地地址前必须启用 ICE')
            import ipaddress
            bind_addr=ipaddress.ip_address(self.ice_bind_host)
            if getattr(bind_addr,'scope_id',None) or bind_addr.is_unspecified or bind_addr.is_multicast or bind_addr.is_link_local:raise ValueError('ICE 本地地址必须是明确的可路由单播地址（不含接口作用域或链路本地地址）')
            self.ice_bind_host=str(bind_addr)
        if self.ice_enabled and (media_advertise_host or media_advertise_port):raise ValueError("ICE 与静态映射不能同时启用")
        self.turn_host=str(turn_host or "").strip();self.turn_port=int(turn_port);self.turn_user=turn_user;self.turn_password=turn_password
        if self.turn_host and ((stun_host and not self.ice_enabled) or media_advertise_host or media_advertise_port):raise ValueError("TURN 与 STUN/手工映射不能同时启用")
        if self.turn_host and (not turn_user or not turn_password or not 1<=self.turn_port<=65535):raise ValueError("TURN 配置不完整")
        self.stun_host=str(stun_host or "").strip();self.stun_port=int(stun_port);self.discovered_media=None;self.discovered_rtcp_port=None;self.discovered_rtcp_host=None
        if self.stun_host and (media_advertise_host or media_advertise_port):raise ValueError("STUN 与手工映射不能同时启用")
        if not 1<=self.stun_port<=65535:raise ValueError("STUN 端口无效")
        self.media_advertise_host,self.media_advertise_port=validate_media_advertise(media_advertise_host,media_advertise_port)
        self.transport = transport.upper()
        if self.transport not in ("UDP", "TCP", "TLS"):
            raise ValueError("SIP 传输协议无效")
        self.secure_media=bool(secure_media)
        if self.secure_media:
            if self.transport!='TLS':raise ValueError('SRTP 必须使用 TLS 信令')
            from .secure_media import library
            library()
        self.tls_ca = tls_ca
        self.payloads=validate_payloads(payloads)
        if any(pt in HD_PAYLOADS for pt in self.payloads):
            if len(self.payloads)!=1:raise ValueError("高清编码暂需单独选择")
            from .hd_codecs import check_available
            check_available(self.payloads[0])
        self.registration_wanted=False;self.retry_at=0;self.retry_delay=2;self.last_heard=0;self.device='';self.seen_host='';self.place='';self.network='';self.location='';self.trace=None
        self.cancel_requested = threading.Event()
        self.dialing = False
        self.server, self.port = server, int(port)
        self.username, self.password = username, password
        self.domain = sip_host(domain or server); self.timeout = float(timeout); self.sock = sock
        self.pending_incoming = None; self.incoming_finals = {}; self.refresh_due_at = float("inf"); self.registered_until = 0; self.registered = False; self.expires = 300; self.call_id = secrets.token_hex(12)
        self.local_host = "0.0.0.0"; self.local_port = 0; self.cseq = 1
        self.communication_archive=None;self.message_finals={};self.last_invite_id=None
        self.settings_version=0;self.settings_rev=None;self.sync_heads=None
        # other devices of this extension (server doc 多设备登录): who is in a call (None = nobody), the newest
        # in-call notice number, a sign-out from the server, a ringing call taken elsewhere, seen messages
        self.other_call=None;self.other_call_n=0;self.signed_out='';self.elsewhere=None;self.seen_messages=[];self.login_id=''
        self.file_service='';self.groups_caps=None;self.file_msg_seen=[]  # X-LineFacet-Files header (V26.12.273000+) and dedup of file-message ids
        # Server-mixed conferences (V26.12.300600+): None = not offered; roster = latest member list (full list each time).
        self.conference_caps=None;self.conference_roster=None;self.conference_seq=0

    def media_address(self,local_host,local_port):
        if (self.ice_enabled or self.turn_host or self.stun_host) and not self.discovered_media:raise ValueError("请先预留实际媒体端口并完成 NAT 地址发现")
        return self.discovered_media or (self.media_advertise_host or self.seen_host or local_host,self.media_advertise_port or int(local_port))

    def reserve_media(self,port):
        import ipaddress
        from .stun import MediaReservation
        self.discovered_media=None;self.discovered_rtcp_port=None;self.discovered_rtcp_host=None
        if self.ice_agent:
            self.ice_agent.close()
            self.ice_agent=None
        if self.ice_enabled:
            from .ice import IceReservation
            if self.ice_bind_host:
                host=self.ice_bind_host
            else:
                with socket.socket(udp_family(self.server,self.port),socket.SOCK_DGRAM) as probe:
                    probe.connect((self.server,self.port));host=probe.getsockname()[0]
            reservation=IceReservation(host,port,not bool(self.pending_incoming),stun_host=self.stun_host,stun_port=self.stun_port,turn_host=self.turn_host,turn_port=self.turn_port,turn_user=self.turn_user,turn_password=self.turn_password)
            try:
                self.ice_agent=reservation.agent
                self.discovered_media,rtcp=self.ice_agent.mappings;self.discovered_rtcp_host,self.discovered_rtcp_port=rtcp
                if self.pending_incoming:
                    self.ice_agent.set_remote(self.pending_incoming['request'].body.decode('utf-8'),self.pending_incoming['media'])
                return reservation
            except BaseException:reservation.close();self.ice_agent=None;raise
        if self.turn_host:
            from .turn import TurnReservation
            reservation=TurnReservation(port,self.turn_host,self.turn_port,self.turn_user,self.turn_password)
            self.discovered_media,rtcp=reservation.relay_mappings()
            self.discovered_rtcp_host,self.discovered_rtcp_port=rtcp
            return reservation
        media_family=(socket.AF_INET6 if ipaddress.ip_address(self.media_advertise_host).version==6 else socket.AF_INET) if self.media_advertise_host else (socket.AF_INET if self.stun_host else self._signal_family())
        reservation=MediaReservation(port,family=media_family)
        try:
            if self.stun_host:
                self.discovered_media,rtcp=reservation.mappings(self.stun_host,self.stun_port)
                self.discovered_rtcp_host,self.discovered_rtcp_port=rtcp
            return reservation
        except BaseException:
            reservation.close();raise

    def _signal_family(self):
        if self.sock is not None:
            return socket.AF_INET6 if ":" in self.sock.getsockname()[0] else socket.AF_INET
        return udp_family(self.server,self.port)

    def _socket(self):
        if self.sock is None and self.trace:self.sock=TracedSocket(self._open(),self)
        return self._open()
    def _open(self):
        if self.sock is None:
            if self.transport == "UDP":
                family=udp_family(self.server,self.port)
                self.sock = socket.socket(family, socket.SOCK_DGRAM)
                if family==socket.AF_INET6:self.sock.setsockopt(socket.IPPROTO_IPV6,socket.IPV6_V6ONLY,1)
                self.sock.settimeout(self.timeout); self.sock.bind(("::" if family==socket.AF_INET6 else "", 0))
            else:
                from .sip_transport import SipStream
                self.sock = SipStream(self.server, self.port, self.timeout, self.transport == "TLS", self.tls_ca)
        return self.sock

    def _match_response(self, data, peer, request):
        from .sip_server import parse, branch, tag
        if not self._trusted_peer(peer): return None
        try:
            msg=parse(data)
            status=int(msg.start.split()[1]) if msg.start.startswith('SIP/2.0 ') else 0
            if not 100<=status<=699: return None
            if (msg.get('call-id')!=request.get('call-id') or msg.get('cseq')!=request.get('cseq')
                or not branch(request) or branch(msg)!=branch(request) or tag(msg.get('from'))!=tag(request.get('from'))): return None
            return parse_sip_message(data)
        except (ValueError, IndexError, UnicodeError): return None

    def _transaction(self, packet, deadline, invite=False, cancelable=True, provisional_callback=None):
        """One transaction owner; UDP retransmits, TCP/TLS does not."""
        from .sip_server import parse, Message
        request=parse(packet); s=self._socket(); destination=(self.server,self.port)
        try:s.sendto(packet,destination)
        except OSError:
            if self.transport!='UDP':self.close()
            raise
        interval=.5; next_send=time.monotonic()+interval
        provisional=False; cancel=None; cancel_packet=None; cancel_done=False; cancel_next=0; cancel_interval=.5
        while time.monotonic()<deadline:
            now=time.monotonic()
            if invite and cancelable and self.cancel_requested.is_set() and provisional and cancel is None:
                headers=[(k,v) for k,v in request.headers if k in ('via','from','to','call-id','route','max-forwards')]
                headers.append(('cseq',request.get('cseq').split()[0]+' CANCEL'))
                cancel=Message('CANCEL '+request.start.split()[1]+' SIP/2.0',headers)
                cancel_packet=cancel.wire();s.sendto(cancel_packet,destination)
                cancel_next=now+.5
                # Cancellation should not wait the original 45-second dialing timeout.
                deadline=now+5
            wait=deadline-now
            if self.transport == 'UDP' and not (invite and provisional):
                if now>=next_send:
                    s.sendto(packet,destination); interval=min(4,interval*2); next_send=now+interval
                wait=min(wait,max(.001,next_send-now))
            if cancel and not cancel_done and self.transport=='UDP':
                if now>=cancel_next:
                    s.sendto(cancel_packet,destination);cancel_interval=min(4,cancel_interval*2);cancel_next=now+cancel_interval
                wait=min(wait,max(.001,cancel_next-now))
            if invite:wait=min(wait,.1)
            s.settimeout(max(.001,wait))
            try: data,peer=s.recvfrom(65535)
            except socket.timeout:continue
            except (OSError, ValueError):
                if self.transport!='UDP':self.close()
                raise
            if cancel:
                cancelled=self._match_response(data,peer,cancel)
                if cancelled is not None:
                    if cancelled[3]>=200:cancel_done=True
                    continue
            result=self._match_response(data,peer,request)
            if result is None:
                if data.startswith(b'MESSAGE '):self._handle_incoming_request(data,peer)
                continue
            if provisional_callback is not None and invite and result[3]<200:
                provisional_callback(result[3],result[1],result[2],peer)
            if result[3]<200:
                provisional=True
                if not invite:interval=4;next_send=time.monotonic()+interval
                continue
            return (*result,peer)
        raise TimeoutError('SIP '+request.get('cseq')+' 等待响应超时，远端状态未确认')

    def send_probe(self):
        """Ask the server for any sign of life without waiting; poll_incoming() records the answer in last_heard."""
        from .sip_server import Message
        target=f'sip:{self.domain}'
        headers=[('via',f'SIP/2.0/{self.transport} {hostport(self.local_host,self.local_port)};branch=z9hG4bK{secrets.token_hex(10)};rport'),('max-forwards','70'),('from',f'<sip:{self.username}@{self.domain}>;tag={secrets.token_hex(8)}'),('to',f'<{target}>'),('call-id',secrets.token_hex(16)),('cseq','1 OPTIONS')]
        self.sock.sendto(Message(f'OPTIONS {target} SIP/2.0',headers).wire(),(self.server,self.port))

    def request_cancel(self):
        """Thread-safe: only the INVITE worker writes to the signaling socket."""
        if not self.dialing:return False
        self.cancel_requested.set();return True

    def _request(self, method, expires=None, authorization=None):
        s = self._socket()
        self.local_host, self.local_port = s.getsockname()[:2]
        probe = None
        try:
            if self.transport == "UDP":
                probe = socket.socket(self._signal_family(), socket.SOCK_DGRAM)
                probe.connect((self.server, self.port)); self.local_host = probe.getsockname()[0]
        except OSError:
            pass
        finally:
            if probe: probe.close()
        uri = f"sip:{self.domain}"; branch = "z9hG4bK" + secrets.token_hex(8); tag = secrets.token_hex(6)
        lines = [f"{method} {uri} SIP/2.0",
            f"Via: SIP/2.0/{self.transport} {hostport(self.local_host,self.local_port)};branch={branch};rport",
            "Max-Forwards: 70", f"From: <sip:{self.username}@{self.domain}>;tag={tag}",
            f"To: <sip:{self.username}@{self.domain}>", f"Call-ID: {self.call_id}",
            f"CSeq: {self.cseq} {method}",
            f"Contact: <sip:{self.username}@{hostport(self.local_host,self.local_port)};transport={self.transport.lower()}>",
            f"Expires: {int(expires if expires is not None else self.expires)}", "User-Agent: NexusLink",*([f"X-LineFacet-Device: {self.device}"] if self.device and method=='REGISTER' and re.fullmatch(r'[A-Za-z0-9=;%._~-]{1,600}',self.device) else []),
            *([f'X-Device-Info: {self._device_info()}'] if method=='REGISTER' and re.fullmatch(r'[^\r\n\x00-\x1f]{1,400}',self._device_info()) else []),
            *(['X-LineFacet-Sent: 1','X-LineFacet-Groups: 1','X-LineFacet-Status: 1','X-LineFacet-Settings: 1','X-LineFacet-Sync: 1'] if method=='REGISTER' else []),   # Settings/Sync: docs/server/设置同步.md, 联系人通话记录短信同步.md   # Status: 未读/已读 and offline messages (every renewal too)
            *([f'X-LineFacet-Location: {self.location}'] if method=='REGISTER' and re.fullmatch(r'[A-Za-z0-9=;%:._~-]{1,700}',self.location) else []),
        ]
        if authorization:
            lines.append(("Proxy-Authorization: " if getattr(self, "proxy_auth", False) else "Authorization: ") + authorization)
        lines += ["Content-Length: 0", "", ""]
        result=self._transaction("\r\n".join(lines).encode(),time.monotonic()+self.timeout)
        self.cseq+=1
        return result[:4]

    def register(self, expires=300):
        self.expires = int(expires)
        if not 0 <= self.expires <= 86400: raise ValueError("Expires 范围无效")
        start, headers, _, status = self._request("REGISTER", self.expires)
        if status == 200:
            return self._registered_result(status,headers)
        self._check_upgrade(status,headers)
        if status not in (401, 407): raise RuntimeError(f"SIP REGISTER 失败：{status} {start}")
        header = "www-authenticate" if status == 401 else "proxy-authenticate"
        challenge = parse_digest_challenge(headers.get(header, ""))
        auth = digest_authorization(self.username, self.password, "REGISTER", f"sip:{self.domain}", challenge)
        self.proxy_auth = status == 407
        try: start, headers, _, status = self._request("REGISTER", self.expires, auth)
        finally: self.proxy_auth = False
        self._check_upgrade(status,headers)
        if status != 200: raise RuntimeError(f"SIP Digest 注册失败：{status} {start}")
        return self._registered_result(status,headers)

    def _device_info(self):
        """X-Device-Info with this installation's random id first (made at first install; never IMEI, MAC,
        advertising id or phone number), so the server tells the devices of one extension apart."""
        net=re.sub(r'(?:^|;\s*)id=[^;]*','',self.network or '').strip('; ')
        lid=self.login_id if re.fullmatch(r'[A-Za-z0-9]{16,64}',self.login_id or '') else ''
        return '; '.join(x for x in (f'id={lid}' if lid else '',net) if x)

    def _check_upgrade(self,status,headers):
        """403 + X-LineFacet-Upgrade: this version is below the server's minimum. Not a password problem.
        403 + X-LineFacet-Devices: too many devices are signed in to this extension."""
        if status!=403:return
        from .conference import parse_upgrade, UpgradeRequired, device_limit
        info=parse_upgrade(headers.get('x-linefacet-upgrade',''))
        if info:
            self.registered=False;self.registration_wanted=False   # stop automatic re-login until the user retries
            raise UpgradeRequired(info)
        limit=device_limit(headers.get('x-linefacet-devices',''))
        if limit:
            # replaced / signed out / refused: never retried by itself; the next login uses a new Call-ID
            self.registered=False;self.registration_wanted=False;self.signed_out=limit
            raise RuntimeError(limit)

    def _target(self,target):
        from .sip_server import user
        if not self.registered:raise RuntimeError('SIP not registered')
        target=str(target).strip()
        if not target.startswith('sip:'):target=f'sip:{target}@{self.domain}'
        if any(c.isspace() or c in '<>;' for c in target):raise ValueError('Invalid SIP target')
        user(target);return target

    def _deliver(self,target,ctype,body,cid,extra=()):
        """One MESSAGE with its Digest retry (same Call-ID). Returns (status, headers, body); (0, {}, b'') when the
        server did not answer at all."""
        from .sip_server import Message
        tag=secrets.token_hex(8);auth=None
        for seq in (1,2):
            hs=[('via',f'SIP/2.0/{self.transport} {hostport(self.local_host,self.local_port)};branch=z9hG4bK{secrets.token_hex(10)};rport'),('max-forwards','70'),('from',f'<sip:{self.username}@{self.domain}>;tag={tag}'),('to',f'<{target}>'),('call-id',cid),('cseq',f'{seq} MESSAGE'),('content-type',ctype)]+list(extra)
            if auth:hs.append(auth)
            try:result=self._transaction(Message(f'MESSAGE {target} SIP/2.0',hs,body).wire(),time.monotonic()+self.timeout)
            except (TimeoutError,OSError):return 0,{},b''
            status=result[3]
            if seq==1 and status in (401,407):
                challenge=parse_digest_challenge(result[1].get('proxy-authenticate' if status==407 else 'www-authenticate',''))
                auth=('proxy-authorization' if status==407 else 'authorization',digest_authorization(self.username,self.password,'MESSAGE',target,challenge));continue
            return status,result[1],result[2]
        return 401,{},b''

    def _sent(self,archive,aid,status,headers):
        """Record the server's answer on the message row (docs/server/未读已读与离线消息.md §3–4)."""
        if not (archive and aid):return
        if status==0 or status in RETRY_CODES:
            # kept here and sent again (same Call-ID) after login / every minute, also after a restart
            archive.update(aid,queued=True,retry_at=time.time()+60,state='暂时连不上服务端，恢复后自动发送');return
        data={'queued':False}
        st=(headers.get('x-linefacet-state') or '').strip().lower()
        if 200<=status<300 and st:
            data.update(sstate=st,receipt=(headers.get('x-linefacet-receipt') or '').strip()=='1')
            if st=='read':data['read']=True
        archive.response(aid,status)
        row=archive.get(aid) if hasattr(archive,'get') else None
        if row and row.get('read'):data.pop('sstate',None);data['read']=True   # a status notice came first: never back to 未读
        archive.update(aid,**data)

    def send_message(self,target,text,*,call_id=None,archive_id=None):
        """SIP MESSAGE, not a guarantee of mobile SMS delivery. `call_id`/`archive_id`: sending the same message again."""
        target=self._target(target)
        body=text.encode('utf-8')
        if not body or len(body)>16000:raise ValueError('Invalid MESSAGE length')
        cid=call_id or secrets.token_hex(16);archive=self.communication_archive
        aid=archive_id or (archive.begin('MESSAGE',cid,self.username,self.username,target,route=f'{self.server}:{self.port}',body=body,content_type='text/plain; charset=utf-8',direction='呼出') if archive else None)
        # queued until the server answers: a restart in between sends it again with the same Call-ID
        if archive and aid:archive.update(aid,mid=message_id(cid,self.username),queued=True,retry_at=time.time()+90)
        try:status,headers,_=self._deliver(target,'text/plain; charset=utf-8',body,cid,[('x-linefacet-status','1')])
        except Exception:
            if archive:archive.finish(aid,'transaction_error',False)
            raise
        self._sent(archive,aid,status,headers)
        return status

    def send_status(self,op):
        """An op for the server's message status service (read / cancel / state). (status, answer dict)."""
        import json as _json
        target=self._target(f'sip:messages@{self.domain}')
        status,_,body=self._deliver(target,STATUS_TYPE,_json.dumps(op,separators=(',',':')).encode('utf-8'),secrets.token_hex(16))
        try:answer=_json.loads(body.decode('utf-8')) if body else {}
        except Exception:answer={}
        return status,answer if isinstance(answer,dict) else {}

    def _send_json(self,user,ctype,data):
        import json as _json
        target=self._target(f'sip:{user}@{self.domain}')
        status,_,body=self._deliver(target,ctype,_json.dumps(data,ensure_ascii=False,separators=(',',':')).encode('utf-8'),secrets.token_hex(16))
        try:answer=_json.loads(body.decode('utf-8')) if body else {}
        except Exception:answer={}
        return status,answer if isinstance(answer,dict) else {}
    def send_settings(self,data):
        """{"action":"get"|"set",…} to sip:settings@server; results come back as MESSAGE (settings_sink)."""
        return self._send_json('settings','application/vnd.linefacet.settings+json',data)
    def send_sync(self,data):
        """{"op":"get"|"set","kind":…} to sip:sync@server; (status, the 200's JSON body)."""
        return self._send_json('sync','application/vnd.linefacet.sync+json',data)

    def _send_typed(self,target,ctype,body,extra=()):
        target=self._target(target)
        status,_,answer=self._deliver(target,ctype,body,secrets.token_hex(16),extra)
        return (status or 408),answer

    def send_live_location(self,target,data):
        """Live location sharing (application/vnd.linefacet.location+json, docs/server/实时位置共享.md): one
        start / update / stop. Nothing is archived on the phone; returns the SIP status."""
        from .sip_server import Message, user
        import json as _json
        if not self.registered:raise RuntimeError('SIP not registered')
        target=str(target).strip()
        if not target.startswith('sip:'):target=f'sip:{target}@{self.domain}'
        if any(c.isspace() or c in '<>;' for c in target):raise ValueError('Invalid SIP target')
        user(target)
        body=_json.dumps(data,separators=(',',':')).encode('utf-8')
        cid=secrets.token_hex(16);tag=secrets.token_hex(8)
        for seq in (1,2):
            hs=[('via',f'SIP/2.0/{self.transport} {hostport(self.local_host,self.local_port)};branch=z9hG4bK{secrets.token_hex(10)};rport'),('max-forwards','70'),('from',f'<sip:{self.username}@{self.domain}>;tag={tag}'),('to',f'<{target}>'),('call-id',cid),('cseq',f'{seq} MESSAGE'),('content-type',LOCATION_TYPE)]
            if seq==2:hs.append((auth_name,auth))
            result=self._transaction(Message(f'MESSAGE {target} SIP/2.0',hs,body).wire(),time.monotonic()+self.timeout)
            status=result[3]
            if seq==1 and status in (401,407):
                auth_name='proxy-authorization' if status==407 else 'authorization'
                challenge=parse_digest_challenge(result[1].get('proxy-authenticate' if status==407 else 'www-authenticate',''))
                auth=digest_authorization(self.username,self.password,'MESSAGE',target,challenge);continue
            return status

    def _conference_from(self,header):
        from .conference import parse_header
        conf=parse_header(header);early=getattr(self,'_early_roster',None);self._early_roster=None
        if conf:
            if early and early['id']==conf['id']:conf.update(early)
            self.conference_roster=dict(conf);self.conference_seq+=1
        return conf

    def conference_action(self,conference_id,payload):
        """Conference control (invite/mute/remove/end) as MESSAGE to sip:<id>@server, authenticated like SMS.
        Allowed during the call. Returns (status, user-facing failure text or '')."""
        from .sip_server import Message
        from .conference import ROSTER_TYPE, failure
        import json as _json
        if not self.registered:raise RuntimeError('SIP not registered')
        if not re.fullmatch(r'[A-Za-z0-9._-]{1,64}',str(conference_id or '')):raise ValueError('会议编号无效')
        target=f'sip:{conference_id}@{self.domain}';body=_json.dumps(payload,ensure_ascii=False).encode('utf-8')
        cid=secrets.token_hex(16);tag=secrets.token_hex(8);auth_name=auth=None
        for seq in (1,2):
            hs=[('via',f'SIP/2.0/{self.transport} {hostport(self.local_host,self.local_port)};branch=z9hG4bK{secrets.token_hex(10)};rport'),('max-forwards','70'),('from',f'<sip:{self.username}@{self.domain}>;tag={tag}'),('to',f'<{target}>'),('call-id',cid),('cseq',f'{seq} MESSAGE'),('content-type',ROSTER_TYPE)]
            if seq==2:hs.append((auth_name,auth))
            start,h,_,status=self._transaction(Message(f'MESSAGE {target} SIP/2.0',hs,body).wire(),time.monotonic()+self.timeout)[:4]
            if seq==1 and status in (401,407):
                auth_name='proxy-authorization' if status==407 else 'authorization'
                challenge=parse_digest_challenge(h.get('proxy-authenticate' if status==407 else 'www-authenticate',''))
                auth=digest_authorization(self.username,self.password,'MESSAGE',target,challenge);continue
            reason=start.split(' ',2)[2] if start.count(' ')>=2 else ''
            return status,('' if 200<=status<300 else failure(status,reason) or f'会议操作失败（SIP {status}）')
        return status,f'会议操作失败（SIP {status}）'

    def group_request(self,body,timeout=None):
        """One group action (server doc 群组短信 §3): MESSAGE to sip:groups@server. Returns (status, answer body)."""
        from .sip_server import Message
        from .groups import TYPE
        if not self.registered:raise RuntimeError('SIP not registered')
        if not body or len(body)>16000:raise ValueError('Invalid MESSAGE length')
        target=f'sip:groups@{self.domain}'
        cid=secrets.token_hex(16);tag=secrets.token_hex(8);auth_name=auth=None
        for seq in (1,2):
            hs=[('via',f'SIP/2.0/{self.transport} {hostport(self.local_host,self.local_port)};branch=z9hG4bK{secrets.token_hex(10)};rport'),('max-forwards','70'),('from',f'<sip:{self.username}@{self.domain}>;tag={tag}'),('to',f'<{target}>'),('call-id',cid),('cseq',f'{seq} MESSAGE'),('content-type',TYPE)]
            if seq==2:hs.append((auth_name,auth))
            result=self._transaction(Message(f'MESSAGE {target} SIP/2.0',hs,body).wire(),time.monotonic()+(timeout or self.timeout))
            status=result[3]
            if seq==1 and status in (401,407):
                auth_name='proxy-authorization' if status==407 else 'authorization'
                challenge=parse_digest_challenge(result[1].get('proxy-authenticate' if status==407 else 'www-authenticate',''))
                auth=digest_authorization(self.username,self.password,'MESSAGE',target,challenge);continue
            return status,result[2]
        return 401,b''

    def send_file(self,target,file_id,meta=None,*,voice=False,archive_id=None,call_id=None):
        """Send a file message (SIP MESSAGE, Content-Type application/vnd.linefacet.file+json, body {"id":..}).
        The file must already be uploaded to the file service; the server keeps the audit copy.
        `meta` (dict or JSON string of name/kind/size/…) is only used for the local sent bubble, not the wire.
        `call_id`: sending the same message again (no answer before), same Call-ID."""
        import json as _json
        # messages work during calls too (other devices of the extension may be in one)
        if not re.fullmatch(r'[0-9a-fA-F]{32}',str(file_id or '')):raise ValueError('Invalid file id')
        target=self._target(target)
        ctype='application/vnd.linefacet.file+json'
        body=_json.dumps({'id':file_id,'voice':True} if voice else {'id':file_id}).encode('utf-8')   # {"id":..} (+ "voice": true)
        disp=meta if isinstance(meta,dict) else {}
        if not disp and isinstance(meta,str) and meta:
            try:disp=_json.loads(meta)
            except Exception:disp={}
        disp=dict(disp) if isinstance(disp,dict) else {};disp['id']=file_id
        if voice:disp['voice']=True
        archive_body=_json.dumps(disp).encode('utf-8')
        cid=call_id or secrets.token_hex(16);archive=self.communication_archive
        if archive and archive_id:
            # the bubble shown while uploading becomes this message
            d={k:disp[k] for k in ('id','name','kind','mime','size','duration','state','width','height','voice','sha256') if k in disp}
            archive.update(archive_id,call_id=cid,file=d,state='等待应答',text='[语音]' if voice else '[文件] '+str(d.get('name') or '文件'));aid=archive_id
        else:aid=archive.begin('MESSAGE',cid,self.username,self.username,target,route=f'{self.server}:{self.port}',body=archive_body,content_type=ctype,direction='呼出') if archive else None
        if archive and aid:archive.update(aid,mid=message_id(cid,self.username),queued=True,retry_at=time.time()+90)
        try:status,headers,_=self._deliver(target,ctype,body,cid,[('x-linefacet-status','1')])
        except Exception:
            if archive:archive.finish(aid,'transaction_error',False)
            raise
        self._sent(archive,aid,status,headers)
        return status

    def _seen_as(self,headers):
        """Address the server sees this phone under. Behind a router it differs from the phone's own, and the server
        refuses calls (488) whose voice address is not the one the call comes from."""
        import ipaddress
        self.seen_host='';m=re.search(r';received=\[?([0-9A-Fa-f:.]+)',headers.get('via',''))
        try:
            seen,own=ipaddress.ip_address(m[1]),ipaddress.ip_address(self.local_host)
            if seen!=own and seen.version==own.version and not (seen.is_loopback or seen.is_unspecified or seen.is_multicast):self.seen_host=str(seen)
        except (TypeError,ValueError):pass
    def _registered_result(self,status,headers):
        self._seen_as(headers)
        # File-SMS service advertised by the server (e.g. "http;port=8769;max=104857600"); empty = disabled.
        self.file_service=headers.get('x-linefacet-files','').strip()
        self.status_ok=headers.get('x-linefacet-status','').strip()=='1'   # the server keeps offline messages and reports 未读/已读
        from .groups import caps as group_caps
        self.groups_caps=group_caps(headers.get('x-linefacet-groups','').strip())   # None: the server has no groups
        from .datasync import parse_heads,parse_settings_rev
        # the server's settings version and heads of contacts/calls/messages; None: that sync is not offered
        self.settings_rev=parse_settings_rev(headers.get('x-linefacet-settings',''))
        self.sync_heads=parse_heads(headers.get('x-linefacet-sync','').strip())
        sink=getattr(self,'register_sink',None)
        if sink:
            try:sink(self.settings_rev,self.sync_heads)
            except Exception:pass
        from .conference import in_call
        self.other_call=in_call(headers.get('x-linefacet-devices',''))   # updated by every registration answer
        from .conference import parse_caps
        self.conference_caps=parse_caps(headers.get('x-linefacet-conference'))
        expires=self.expires
        try:expires=max(0,min(expires,int(headers.get('expires',expires))))
        except (ValueError,TypeError):pass
        self.registered=expires>0
        self.registration_wanted=self.registered;self.retry_at=0;self.retry_delay=2
        self.registered_until=time.monotonic()+expires
        self.refresh_due_at=time.monotonic()+max(1,expires*.8) if self.registered else float('inf')
        return {'status':status,'registered':self.registered}


    def _video_allowed(self):
        # H.264 video may be server-relayed and may use SRTP (matching audio); only ICE/STUN/TURN video is unsupported.
        return self._signal_family()==socket.AF_INET and not (self.ice_enabled or self.stun_host or self.turn_host)

    def invite(self, target, local_rtp_port, timeout=30, *, video_port=None, provisional_callback=None, call_id_callback=None, conference=False):
        if self.dialing:raise RuntimeError('已有 SIP 呼叫事务')
        self.cancel_requested.clear();self.dialing=True
        try:return self._invite(target,local_rtp_port,timeout,video_port=video_port,provisional_callback=provisional_callback,call_id_callback=call_id_callback,conference=conference)
        except OSError:
            if self.transport!='UDP':self.close()
            raise
        finally:self.dialing=False

    def _invite(self, target, local_rtp_port, timeout=30, *, video_port=None, provisional_callback=None, call_id_callback=None, conference=False):
        """Place an authenticated UDP SIP INVITE with a PCMU SDP offer.

        Returns dialog metadata after a 200 response and ACK. Provisional
        responses (100/180/183) can be passed to a receive-only playback callback.
        """
        import ipaddress
        target=str(target).strip()
        if not target or any(c.isspace() or c in '<>\r\n' for c in target): raise ValueError('SIP 被叫格式无效')
        if getattr(self,'dialog',None) or self.pending_incoming: raise RuntimeError('已有 SIP 通话或待接来电')
        if target.lower().startswith('sips:'): raise ValueError('当前尚不支持 SIPS 端到端路由；请选择 TLS 信令及 sip: 目标')
        if not target.lower().startswith('sip:'): target=f'sip:{target}@{self.domain}'
        if not 1 <= int(local_rtp_port) <= 65535: raise ValueError('本地 RTP 端口无效')
        if video_port is not None and (not self._video_allowed() or not 1<=int(video_port)<=65535 or int(video_port) in (int(local_rtp_port),int(local_rtp_port)+1)):
            raise ValueError('视频仅支持独立端口的局域网普通 RTP；不与 SRTP 或 NAT 模式混用')
        s=self._socket(); self.local_host,self.local_port=s.getsockname()[:2]; local_ip=self.local_host
        if local_ip in ('0.0.0.0','::',''):
            probe=socket.socket(self._signal_family(),socket.SOCK_DGRAM)
            try: probe.connect((self.server,self.port)); local_ip=probe.getsockname()[0]
            finally: probe.close()
        self.local_host=local_ip
        try: ipaddress.ip_address(local_ip)
        except ValueError: raise RuntimeError('无法确定本机 SIP 媒体地址')
        call_id=secrets.token_hex(16); self.last_invite_id=call_id; local_tag=secrets.token_hex(8); cseq=1
        if call_id_callback is not None:call_id_callback(call_id)
        branch='z9hG4bK'+secrets.token_hex(10); uri=target
        origin=int(time.time());local_key=None
        if self.secure_media:
            from .secure_media import new_key
            local_key=new_key()
        media_ip,media_port=self.media_address(local_ip,local_rtp_port)
        sdp=build_audio_sdp(media_ip,media_port,self.payloads,origin=origin,secure_key=local_key,rtcp_port=self.discovered_rtcp_port,rtcp_host=self.discovered_rtcp_host)
        if self.ice_enabled:sdp+=self.ice_agent.attributes()
        video_key=None
        if video_port is not None:
            from .video_h264 import video_offer
            if self.secure_media:
                from .secure_media import new_key
                video_key=new_key()
            sdp+=video_offer(media_ip,video_port,secure_key=video_key,rtcp_port=int(video_port)+1)
        from_header=f'<sip:{self.username}@{self.domain}>;tag={local_tag}' 
        auth_header=None; deadline=time.monotonic()+float(timeout)
        while True:
            headers=[f'INVITE {uri} SIP/2.0',f'Via: SIP/2.0/{self.transport} {hostport(local_ip,self.local_port)};branch={branch};rport',
                'Max-Forwards: 70',f'From: {from_header}',f'To: <{target}>',f'Call-ID: {call_id}',
                f'CSeq: {cseq} INVITE',f'Contact: <sip:{self.username}@{hostport(local_ip,self.local_port)};transport={self.transport.lower()}>',
                'Content-Type: application/sdp',f'Content-Length: {len(sdp.encode())}']
            if re.fullmatch(r'geo:[-0-9.,]{3,40}(;u=[0-9]{1,6})?',self.place):headers.append(f'Geolocation: <{self.place}>') # RFC 6442
            brief=self.location.split(';addr=')[0] # without the address the call still fits into one packet
            if re.fullmatch(r'[A-Za-z0-9=;%:._~-]{1,200}',brief):headers.append(f'X-LineFacet-Location: {brief}')
            if conference:headers.append('X-LineFacet-Conference: 1')   # ask for the member list
            if auth_header: headers.append(auth_header)
            packet=('\r\n'.join(headers)+'\r\n\r\n'+sdp).encode()
            start,rh,body,status,peer=self._transaction(packet,deadline,invite=True,**({"provisional_callback":provisional_callback} if provisional_callback is not None else {}))
            if status>=300:
                # Non-2xx ACK belongs to the original INVITE transaction.
                ack=(f'ACK {uri} SIP/2.0\r\nVia: SIP/2.0/{self.transport} {hostport(local_ip,self.local_port)};branch={branch};rport\r\n'
                     f'Max-Forwards: 70\r\nFrom: {from_header}\r\nTo: {rh.get("to",f"<{target}>")}\r\nCall-ID: {call_id}\r\n'
                     f'CSeq: {cseq} ACK\r\nContent-Length: 0\r\n\r\n').encode()
                s.sendto(ack,(self.server,self.port))
                if provisional_callback is not None:provisional_callback(status,rh,body,peer)
            if self.cancel_requested.is_set() and status>=300:
                raise CallCancelled('SIP 呼叫已结束（%s）'%status)
            if status in (401,407) and auth_header is None:
                challenge=parse_digest_challenge(rh.get('www-authenticate' if status==401 else 'proxy-authenticate',''))
                value=digest_authorization(self.username,self.password,'INVITE',uri,challenge)
                auth_header=('Proxy-Authorization: ' if status==407 else 'Authorization: ')+value
                cseq+=1;branch='z9hG4bK'+secrets.token_hex(10)
                continue
            break
        if status!=200:
            from .conference import failure
            why=failure(status,start.split(' ',2)[2] if start.count(' ')>=2 else '',rh.get('warning','')) if conference or 'conference' in start.lower() else ''
            if status==486:
                from .conference import in_call
                other=in_call(rh.get('x-linefacet-devices',''))
                if other is not None:
                    # our own extension is in a call on another device (a 486 without the header: callee busy)
                    self.other_call=other;why=f"此分机正在 {other or '其他设备'} 上通话，本机暂时不能拨打"
            raise RuntimeError(f'SIP INVITE 失败：{status} {start}'+(f'｜{why}' if why else ''))
        to_header=rh.get('to','')
        m=re.search(r';tag=([^;>]+)',to_header); remote_tag=m.group(1) if m else ''
        contact=rh.get('contact','').strip()
        remote_target=contact[1:contact.find('>')] if '<' in contact and '>' in contact else target
        # ACK every 2xx response before validating its SDP body.
        ack_branch='z9hG4bK'+secrets.token_hex(10)
        ack=(f'ACK {remote_target} SIP/2.0\r\nVia: SIP/2.0/{self.transport} {hostport(local_ip,self.local_port)};branch={ack_branch};rport\r\n'
             f'Max-Forwards: 70\r\nFrom: {from_header}\r\nTo: {to_header}\r\nCall-ID: {call_id}\r\n'
             f'CSeq: {cseq} ACK\r\nContent-Length: 0\r\n\r\n').encode()
        s.sendto(ack,(self.server,self.port))
        self.dialog={'call_id':call_id,'local_tag':local_tag,'remote_tag':remote_tag,'from':from_header,
            'to':to_header,'target':remote_target,'cseq':cseq,'local_ip':local_ip,'media':None,'conference':self._conference_from(rh.get('x-linefacet-conference','')),'state':'confirmed','peer':peer,'ack_packet':ack,'invite_packet':packet,'rtp_port':int(local_rtp_port),'advertised_media_ip':media_ip,'advertised_media_port':media_port,'advertised_rtcp_port':self.discovered_rtcp_port,'advertised_rtcp_host':self.discovered_rtcp_host,'sdp_template':sdp,'video':None,'sdp_origin':origin,'sdp_version':1,'local_held':False,'media_direction':'sendrecv','remote_seq':-1,'hold_acks':{}}
        if provisional_callback is not None:provisional_callback(status,rh,body,peer)
        if self.cancel_requested.is_set():
            # A 2xx racing with CANCEL still establishes a dialog: ACK then BYE.
            self.hangup(timeout=5)
            raise CallCancelled('SIP 呼叫取消（对端已应答，已挂断）',answered=True)
        try:
            media=parse_sdp_audio(body,self.payloads,secure=self.secure_media)
            if self.secure_media:
                if media['remote_key']==local_key:raise ValueError('SRTP 对端密钥重复')
                media['local_key']=local_key
            from .video import media_layout
            from .video_h264 import parse_video
            _,sections=media_layout(body)
            expected=2 if video_port is not None else 1
            if len(sections)!=expected or sections[0][0][0]!='audio':raise ValueError('SIP 应答媒体数量或顺序与邀约不一致')
            if video_port is not None:
                if sections[1][0][0]!='video':raise ValueError('SIP 视频应答顺序异常')
                video=parse_video(body)
                if int(sections[1][0][1]) and video is None:raise ValueError('对端视频编码或加密模式不受支持')
                if video and video.get('disabled'):video=None           # peer answered m=video 0 -> audio only
                if video and video.get('direction')=='inactive':video=None
                self.dialog['video']=video
                self.dialog['video_local_key']=video_key
                # the callee answered with voice only (recvonly): it sees us, we do not see it
                self.dialog['video_port']=int(video_port) if video else None
                self.dialog['video_send']=bool(video and video_receives(video.get('direction','sendrecv')))
                self.dialog['remote_video_send']=bool(video and video_sends(video.get('direction','sendrecv')))
            if self.ice_enabled:
                self.ice_agent.set_remote(body,media);self.ice_agent.wait_ready()
            self.dialog['media']=media
        except Exception:
            try: self.hangup(timeout=2)
            except Exception: self.dialog=None
            raise
        return dict(self.dialog)

    def _trusted_peer(self, peer):
        # Only accept requests from the configured registrar/proxy endpoint.
        if self.transport != "UDP":
            return bool(self.sock and peer == self.sock.address)
        if not hasattr(self, '_registrar_ips'):
            self._registrar_ips = {x[4][0] for x in socket.getaddrinfo(self.server, self.port, self._signal_family(), socket.SOCK_DGRAM)}
        return peer[0] in self._registrar_ips and peer[1] == self.port

    def _incoming_response(self, request, peer, code, reason, tag, body=b'', extra=()):
        from .sip_server import Message
        headers = [(k,v) for k,v in request.headers if k in ('via','from','call-id','cseq','record-route')]
        to = request.get('to')
        if tag and not re.search(r';tag=', to, re.I): to += ';tag='+tag
        headers.append(('to',to))
        if body:
            headers.extend([('contact',f'<sip:{self.username}@{hostport(self.local_host,self.local_port)};transport={self.transport.lower()}>'),('content-type','application/sdp')])
        headers.extend(extra)
        packet = Message(f'SIP/2.0 {code} {reason}',headers,body).wire()
        self.sock.sendto(packet,peer)
        return packet

    def _incoming_key(self, request, peer):
        from .sip_server import tag, branch
        return (peer,request.get('call-id'),request.get('cseq').split()[0],tag(request.get('from')),branch(request))

    def _finish_invite(self, code, reason, body=b'', extra=()):
        p = self.pending_incoming
        if not p: raise RuntimeError('没有等待接听的 SIP 来电')
        packet = self._incoming_response(p['request'],p['peer'],code,reason,p['tag'],body,extra)
        if len(self.incoming_finals)>=128:self.incoming_finals.pop(next(iter(self.incoming_finals)))
        self.incoming_finals[p['key']] = (time.monotonic()+64,packet)
        self.pending_incoming = None
        return packet

    def _handle_incoming_request(self, data, peer):
        from .sip_server import parse, tag, uri, user
        if not self._trusted_peer(peer): return None
        try:
            req = parse(data); method, target, version = req.start.split()
            seq, seq_method = req.get('cseq').split()
            if version != 'SIP/2.0' or not seq.isdigit() or seq_method != method: return None
            key = self._incoming_key(req,peer)
        except (ValueError, IndexError): return None
        p = self.pending_incoming
        if method=='MESSAGE':
            try:valid=user(target)==self.username;sender=user(req.get('from'))
            except ValueError:valid=False
            if not valid:
                self._incoming_response(req,peer,403,'Forbidden','');return None
            now=time.monotonic();self.message_finals={k:v for k,v in self.message_finals.items() if v[0]>now}
            if key in self.message_finals:
                self.sock.sendto(self.message_finals[key][1],peer);return None
            if len(self.message_finals)>=1024:
                self._incoming_response(req,peer,503,'Service Unavailable','');return None
            from .conference import ROSTER_TYPE, parse_roster, SESSION_TYPE, session_event
            if (req.get('content-type') or '').split(';')[0].strip().lower()==SESSION_TYPE:
                # about this sign-in, from sip:session@server: 200 first, never a text message
                packet=self._incoming_response(req,peer,200,'OK','');self.message_finals[key]=(now+64,packet)
                ev=session_event(req.body)
                if ev and ev[0]=='signed-out':
                    self.signed_out=ev[1];self.registration_wanted=False   # stop renewing; a call goes on
                    if not getattr(self,'dialog',None):self.registered=False
                    return {'event':'signed-out','text':ev[1]}
                if ev and ev[0]=='in-call':
                    if ev[3] and ev[3]<self.other_call_n:return None   # older than what we know
                    self.other_call_n=ev[3];self.other_call=ev[2] if ev[1] else None
                    return {'event':'in-call','device':self.other_call}
                return None
            if (req.get('content-type') or '').split(';')[0].strip().lower()==STATUS_TYPE:
                # 未读/已读 from the server (read, expired, unsupported, cancelled): 200, silent, never a text message
                packet=self._incoming_response(req,peer,200,'OK','');self.message_finals[key]=(now+64,packet)
                data=parse_status(req.body);sink=getattr(self,'status_sink',None)
                if data and sink:
                    try:sink(data)
                    except Exception:pass
                return {'event':'status'} if data else None
            if (req.get('content-type') or '').split(';')[0].strip().lower()==LOCATION_TYPE:
                # live location sharing: a position every few seconds, never a text message or an archive row
                packet=self._incoming_response(req,peer,200,'OK','');self.message_finals[key]=(now+64,packet)
                data=parse_location(req.body);sink=getattr(self,'location_sink',None)
                if data and sink:
                    try:sink(sender,data)
                    except Exception:pass
                return {'event':'location'} if data else None
            from .groups import TYPE as GROUP_TYPE
            if (req.get('content-type') or '').split(';')[0].strip().lower()==GROUP_TYPE:
                # a group message from sip:group-<id>@server (server doc 群组短信 §4): 200 at once
                from .groups import parse_incoming
                packet=self._incoming_response(req,peer,200,'OK','');self.message_finals[key]=(now+64,packet)
                data=parse_incoming(req.body)
                sink=getattr(self,'group_sink',None)
                if data and sink:
                    try:sink(data)
                    except Exception:pass   # the sink logs its own problems
                return {'event':'group'} if data else None
            if (req.get('content-type') or '').split(';')[0].strip().lower() in ('application/vnd.linefacet.settings+json','application/vnd.linefacet.sync+json'):
                # settings results / data changes from sip:settings@ and sip:sync@: 200, silent, never a text message
                packet=self._incoming_response(req,peer,200,'OK','');self.message_finals[key]=(now+64,packet)
                settings='settings+json' in req.get('content-type').lower()
                try:data=__import__('json').loads(req.body.decode('utf-8'))
                except (ValueError,UnicodeError):data=None
                sink=getattr(self,'settings_sink' if settings else 'sync_sink',None)
                if isinstance(data,dict) and sink:
                    try:sink(data)
                    except Exception:pass
                return {'event':'settings' if settings else 'sync'}
            if (req.get('content-type') or '').split(';')[0].strip().lower()==ROSTER_TYPE:
                packet=self._incoming_response(req,peer,200,'OK','');self.message_finals[key]=(now+64,packet)
                try:roster=parse_roster(req.body)
                except (ValueError,UnicodeError):return None
                d=getattr(self,'dialog',None);conf=d.get('conference') if d else (p.get('conference') if p else None)
                # Only for the conference this phone is in (a stale list after leaving is dropped).
                if conf and conf.get('id')==roster['id']:
                    conf.update(roster);self.conference_roster=roster;self.conference_seq+=1
                elif self.dialing:
                    self._early_roster=roster   # arrived before our 200/ACK was processed; applied by _conference_from
                return {'event':'conference','roster':roster}
            archive=self.communication_archive
            if archive is None:
                self._incoming_response(req,peer,501,'Not Implemented','');return None
            # Voicemail ids from the server's missed-call notice (X-LineFacet-Missed, one per missed call).
            vms=[m.group(1) for k,v in req.headers if k=='x-linefacet-missed' for m in [re.search(r'voicemail=([0-9a-f]{32})',v)] if m]
            # File messages (application/vnd.linefacet.file+json) are de-duplicated by their server message id,
            # because the server resends (with a fresh Call-ID) until acknowledged.
            mid=''
            if (req.get('content-type') or '').split(';')[0].strip().lower()=='application/vnd.linefacet.file+json':
                import json as _json
                try:mid=str(_json.loads(req.body.decode('utf-8')).get('message',''))
                except Exception:mid=''
                if mid:
                    if mid in self.file_msg_seen:
                        packet=self._incoming_response(req,peer,200,'OK','');self.message_finals[key]=(now+64,packet);return None
                    self.file_msg_seen.append(mid)
                    del self.file_msg_seen[:-512]
            # every device of the extension gets each message; late or repeated deliveries keep From + Call-ID
            seen=f"{sender}|{req.get('call-id')}"
            if seen in self.seen_messages:
                packet=self._incoming_response(req,peer,200,'OK','');self.message_finals[key]=(now+64,packet);return None
            self.seen_messages.append(seen);del self.seen_messages[:-1024]
            at=None
            try:
                t=int((req.get('x-linefacet-time') or '').strip())
                if 1500000000<t<4000000000:at=__import__('datetime').datetime.fromtimestamp(t).astimezone().isoformat(timespec='seconds')
            except ValueError:pass
            extra={'time':at} if at else {}
            try:
                # a copy of what this extension sent from another of its devices: X-LineFacet-Sent: to=1203
                sent=re.search(r'(?:^|;)\s*to=([^;\s]+)',req.get('x-linefacet-sent') or '')
                if sent:
                    aid=archive.begin('MESSAGE',req.get('call-id'),self.username,self.username,sent.group(1),peer=str(peer[0]),route=f'{self.server}:{self.port}',body=req.body,content_type=req.get('content-type'),sequence=req.get('cseq'),direction='呼出',**extra)
                else:
                    aid=archive.begin('MESSAGE',req.get('call-id'),self.username,sender,self.username,peer=str(peer[0]),route=f'{self.server}:{self.port}',body=req.body,content_type=req.get('content-type'),sequence=req.get('cseq'),direction='呼入',voicemails=vms,**extra)
                archive.response(aid,200)
                if aid:
                    # the message id (§2): a file message names it; otherwise SHA-256 of Call-ID and sender
                    if sent:
                        st=(req.get('x-linefacet-state') or '').strip().lower()
                        d={'mid':message_id(req.get('call-id'),self.username)}
                        if st:d.update(sstate=st,receipt=(req.get('x-linefacet-receipt') or '').strip()=='1',read=st=='read')
                        archive.update(aid,**d)
                    else:archive.update(aid,rid=(mid or message_id(req.get('call-id'),sender)).lower())
            except Exception:
                self._incoming_response(req,peer,500,'Archive Unavailable','');return None
            packet=self._incoming_response(req,peer,200,'OK','');self.message_finals[key]=(now+64,packet)
            return {'event':'message','archive_id':aid}
        if method=='INVITE':
            cached=self.incoming_finals.get(key)
            if cached and cached[0]>time.monotonic():
                self.sock.sendto(cached[1],peer);return None
            if p and key==p['key']:
                self.sock.sendto(p['ringing'],peer);return None
            d=getattr(self,'dialog',None)
            if d and req.get('call-id')==d['call_id']:
                return self._handle_reinvite(req,peer,key,int(seq),d)
            if p or d:
                self._incoming_response(req,peer,486,'Busy Here',secrets.token_hex(8),extra=[('x-linefacet-reason','busy')]);return None
            try:
                if user(target)!=self.username:raise ValueError('被叫不匹配')
                if tag(req.get('to')) or not tag(req.get('from')):raise ValueError('对话标识无效')
                caller=uri(req.get('from'));contact=uri(req.get('contact'))
                if req.get('content-type').split(';')[0].strip().lower()!='application/sdp':raise ValueError('仅支持 SDP 来电')
                media=parse_sdp_audio(req.body.decode('utf-8'),self.payloads,secure=self.secure_media)
                if self.ice_enabled:
                    from .ice import audio_ice
                    audio_ice(req.body.decode('utf-8'))
                    if not media['rtcp_port']:raise ValueError('ICE requires separate RTCP')
                from .video_h264 import parse_video
                offered_video=parse_video(req.body.decode('utf-8')) if self._video_allowed() else None
                if offered_video and offered_video.get('disabled'):offered_video=None
                if self.secure_media:
                    from .secure_media import new_key
                    media['local_key']=new_key()
                # Answer exactly one codec; the media engine follows that choice.
                media['negotiated_payloads']=(media['payload_type'],)
                import ipaddress
                addr=ipaddress.ip_address(media['host'])
                if addr.is_unspecified or addr.is_multicast or not 1<=media['port']<=65535 or media['protocol']!=('RTP/SAVP' if self.secure_media else 'RTP/AVP'):raise ValueError('不支持的媒体协商')
            except (ValueError,UnicodeError):
                self._incoming_response(req,peer,488,'Not Acceptable Here',secrets.token_hex(8));return None
            local_tag=secrets.token_hex(8)
            ringing=self._incoming_response(req,peer,180,'Ringing',local_tag)
            conf=self._conference_from(req.get('x-linefacet-conference'))
            self.pending_incoming={'key':key,'request':req,'peer':peer,'tag':local_tag,'caller':caller,'contact':contact,'media':media,'video':offered_video,'ringing':ringing,'deadline':time.monotonic()+45,'conference':conf}
            return {'event':'incoming','caller':caller,'video':offered_video,'conference':conf,'media':{k:v for k,v in media.items() if k not in ('remote_key','local_key')}}
        if method=='CANCEL':
            d=getattr(self,'dialog',None);ask=d.get('video_offer') if d else None
            if ask and ask['key']==key:
                # the peer withdrew its video request: 200 for the CANCEL, 487 for the re-INVITE
                self._incoming_response(req,peer,200,'OK','');d.pop('video_offer',None)
                self._incoming_response(ask['req'],ask['peer'],487,'Request Terminated','')
                return {'event':'video_cancelled'}
            if p and key==p['key']:
                self._incoming_response(req,peer,200,'OK',p['tag']);self._finish_invite(487,'Request Terminated')
                # RFC 3326 Reason: answered (cause=200) or declined (cause=603) on another device of this extension
                from .conference import elsewhere
                where=elsewhere(req.get('reason'),req.get('x-linefacet-device'))
                return {'event':'cancelled','elsewhere':where}
            self._incoming_response(req,peer,481,'Call/Transaction Does Not Exist',secrets.token_hex(8));return None
        if method=='ACK':
            d=getattr(self,'dialog',None)
            if d and d.get('incoming') and req.get('call-id')==d['call_id'] and peer==d['peer'] and tag(req.get('from'))==d['remote_tag'] and tag(req.get('to'))==d['local_tag'] and int(seq)==d['invite_seq']:
                d['await_ack']=False
            if d and d.get('reinvite_ack')==int(seq) and req.get('call-id')==d['call_id'] and peer==d['peer'] and tag(req.get('from'))==d['remote_tag'] and tag(req.get('to'))==d['local_tag']:
                d.pop('reinvite_ack',None)
            return None
        if method=='OPTIONS':self._incoming_response(req,peer,200,'OK',secrets.token_hex(8))
        return None

    def _hold_media(self, body, d):
        # Direction-only re-negotiation: never silently move a running RTP socket
        # or change its codec. Those require a separate media restart transaction.
        media=parse_sdp_audio(body,(d['media']['payload_type'],),allow_direction=True,secure=self.secure_media)
        if self.secure_media and media['remote_key']!=d['media']['remote_key']:raise ValueError('保持/恢复暂不支持重新协商 SRTP 密钥')
        if (media['host'],media['port'],media['rtcp_port'],media.get('rtcp_host',media['host']))!=(d['media']['host'],d['media']['port'],d['media']['rtcp_port'],d['media'].get('rtcp_host',d['media']['host'])):
            raise ValueError('保持/恢复不支持更换媒体地址或端口')
        if self.ice_enabled:
            from .ice import audio_ice
            if audio_ice(body)!=self.ice_agent.remote_credentials:raise ValueError('ICE restart or candidate change unsupported')
        return media

    @staticmethod
    def _call_secure(d):
        """Whether this call's voice is encrypted (SRTP): its video goes the same way."""
        m=d.get('media') or {}
        return bool(m.get('local_key') or m.get('remote_key'))

    def _answer_added_video(self, req, peer, key, seq, d, offered, port, direction='sendrecv'):
        """Accept a peer's mid-call add-video re-INVITE: 200 OK with audio unchanged + our H.264 video section."""
        from .video_h264 import answer_layout
        video_key=new_key() if offered.get('secure') else None
        media_ip=d.get('advertised_media_ip',d['local_ip'])
        d['sdp_version']+=1
        audio=build_audio_sdp(media_ip,d.get('advertised_media_port',d['rtp_port']),(d['media']['payload_type'],),'sendrecv',d['sdp_origin'],d['sdp_version'],secure_key=d['media'].get('local_key'),rtcp_port=d.get('advertised_rtcp_port'),rtcp_host=d.get('advertised_rtcp_host'))
        video={'index':offered['index'],'local_host':media_ip,'local_port':int(port),'rtcp_port':int(port)+1,'secure_key':video_key,'direction':direction}
        try:
            answer=answer_layout(audio,req.body.decode('utf-8','replace'),video=video).encode()
        except (ValueError,KeyError,UnicodeError):
            self._incoming_response(req,peer,488,'Not Acceptable Here','');return None
        d['video']=offered;d['video_local_key']=video_key;d['media_direction']='sendrecv';d['sdp_template']=req.body.decode('utf-8','replace')
        d['video_port']=int(port);d['video_send']=video_sends(direction);d['remote_video_send']=video_sends(offered.get('direction','sendrecv'))
        packet=self._incoming_response(req,peer,200,'OK','',answer)
        if len(self.incoming_finals)>=128:self.incoming_finals.pop(next(iter(self.incoming_finals)))
        self.incoming_finals[key]=(time.monotonic()+64,packet)
        d['reinvite_ack']=seq;d['reinvite_deadline']=time.monotonic()+32;d['reinvite_next']=time.monotonic()+.5;d['reinvite_interval']=.5;d['reinvite_answer']=packet
        return {'event':'video_added'}

    def _handle_reinvite(self, req, peer, key, seq, d):
        from .sip_server import tag
        if peer!=d['peer'] or tag(req.get('from'))!=d['remote_tag'] or tag(req.get('to'))!=d['local_tag']:
            self._incoming_response(req,peer,481,'Dialog Does Not Exist','');return None
        ask=d.get('video_offer')
        if ask and ask['key']==key:
            self.sock.sendto(ask['trying'],peer);return None   # retransmission while the user decides
        if ask or d.get('await_ack') or d.get('reinvite_ack') is not None or d.get('ice_restart_pending'):
            self._incoming_response(req,peer,491,'Request Pending','');return None
        if seq<=d.get('remote_seq',-1):
            self._incoming_response(req,peer,500,'CSeq Out Of Order','');return None
        d['remote_seq']=seq
        if d.get('video'):return self._video_change(req,peer,key,seq,d)
        # Mid-call add-video: the peer offered an active video section and we have none. If the app provides a
        # video port (camera available), accept it; otherwise fall through and answer audio-only below.
        try:
            from .video_h264 import parse_video
            offered=parse_video(req.body.decode('utf-8','replace'))
        except Exception:
            offered=None
        if offered and not offered.get('disabled') and not self._video_allowed():
            # asked for video, but this phone's network mode (ICE / STUN / TURN) carries no video: say so,
            # instead of a silent m=video 0 that the other side would read as "not agreed"
            self._incoming_response(req,peer,488,'Not Acceptable Here','',extra=[('warning','399 linefacet "video unsupported in this network mode"')])
            return None
        # The video follows the call's own mode (SRTP or not, as the voice was set up), not this phone's
        # setting: the two phones may have different settings, the call has one.
        if offered and not offered.get('disabled'):
            # The peer asks to turn the call into a video call (server doc 分机视频通话 §4): 180 Ringing at once,
            # then the user accepts or declines on screen; no choice within VIDEO_ASK seconds = declined.
            trying=self._incoming_response(req,peer,180,'Ringing','')
            d['video_offer']={'req':req,'peer':peer,'key':key,'seq':seq,'offered':offered,'trying':trying,'deadline':time.monotonic()+self.VIDEO_ASK}
            return {'event':'video_request'}
        return self._answer_reinvite_audio(req,peer,key,seq,d)

    VIDEO_ASK=45   # seconds (server doc: the asking side waits at least 45 s after 180)

    def video_request_pending(self):
        d=getattr(self,'dialog',None);return bool(d and d.get('video_offer'))

    def answer_video_request(self, accept, port=None):
        """The user's answer to the other side's video request. Accept: our camera opens too (sendrecv).
        Decline: our camera stays closed, but the other side's picture still comes (recvonly) when we have a
        video port. Returns True when a video stream now runs (either way)."""
        d=getattr(self,'dialog',None);ask=d.pop('video_offer',None) if d else None
        if not ask:return False
        if port:
            direction=video_answer_direction(ask['offered'].get('direction','sendrecv'),accept)
            if direction!='inactive' and self._answer_added_video(ask['req'],ask['peer'],ask['key'],ask['seq'],d,ask['offered'],int(port),direction) is not None:
                d['video_send']=bool(accept) and video_receives(ask['offered'].get('direction','sendrecv'))
                return True
            if direction!='inactive':return False
        self._answer_reinvite_audio(ask['req'],ask['peer'],ask['key'],ask['seq'],d);return False

    def _video_change(self, req, peer, key, seq, d):
        """A re-INVITE while video runs: the other side opened or closed its own camera, or held the call.
        Answered at once: our camera stays as it is. When nobody would send a picture, the video goes."""
        from .video_h264 import parse_video
        try:offered=parse_video(req.body.decode('utf-8','replace'))
        except Exception:offered=None
        cur=d['video']
        if offered and not offered.get('disabled'):
            same=(offered['host'],offered['port'])==(cur['host'],cur['port']) and bool(offered.get('secure'))==bool(cur.get('secure')) and (not offered.get('secure') or offered.get('remote_key')==cur.get('remote_key'))
            if not same:
                self._incoming_response(req,peer,488,'Video Renegotiation Unsupported','');return None
            pdir=offered.get('direction','sendrecv')
            held=pdir=='inactive'   # hold: the picture pauses, nothing changes about the cameras
            direction='inactive' if held else video_answer_direction(pdir,d.get('video_send'))
            if held or direction!='inactive':
                media_ip=d.get('advertised_media_ip',d['local_ip']);vp=int(d.get('video_port') or 0)
                video={'index':offered['index'],'local_host':media_ip,'local_port':vp,'rtcp_port':vp+1,'secure_key':d.get('video_local_key'),'direction':direction}
                res=self._answer_reinvite_audio(req,peer,key,seq,d,video=video)
                if res is None:return None
                d['video']=offered
                if not held:
                    d['remote_video_send']=video_sends(pdir)   # our own camera stays as it is
                return {'event':'video_changed'}
        # the video section goes (port 0), or nobody would send a picture any more
        res=self._answer_reinvite_audio(req,peer,key,seq,d)
        if res is None:return None
        d['video']=None;d['video_send']=False;d['remote_video_send']=False;d['video_port']=None
        return {'event':'video_removed'}

    def _answer_reinvite_audio(self, req, peer, key, seq, d, video=None):
        ice_restart=False
        try:
            if req.get('content-type').split(';')[0].strip().lower()!='application/sdp':raise ValueError('SDP required')
            offer_body=req.body.decode('utf-8')
            offer=parse_sdp_audio(offer_body,(d['media']['payload_type'],),allow_direction=True,secure=self.secure_media)
            if self.secure_media and offer['remote_key']!=d['media']['remote_key']:raise ValueError('ICE restart 暂不支持同时轮换 SRTP 密钥')
            if self.ice_enabled:
                from .ice import audio_ice
                remote_ice=audio_ice(offer_body)
                current=self.ice_agent.remote_credentials
                if current is None:raise ValueError('ICE 当前状态不可用')
                if remote_ice[:2]!=current[:2]:
                    if d.get('local_held') or d.get('hold_uncertain') or offer['direction']!='sendrecv':
                        raise ValueError('ICE restart 不能与保持/单向媒体协商同时进行')
                    self.ice_agent.restart_remote(offer_body,offer)
                    ice_restart=True
                elif remote_ice!=current:
                    raise ValueError('ICE 候选变化必须同时更新 ufrag 和 password')
            else:
                offer=self._hold_media(offer_body,d)
            # Incoming sendonly can supply hold music; never enable the microphone
            # in response to a peer's recvonly offer.
            direction='inactive'
            if not d.get('local_held') and not d.get('hold_uncertain'):
                if offer['direction']=='sendrecv':direction='sendrecv'
                elif offer['direction']=='sendonly':direction='recvonly'
            d['sdp_version']+=1
            if ice_restart:
                if self.secure_media:offer['local_key']=d['media'].get('local_key')
                d['advertised_media_ip'],d['advertised_media_port']=self.ice_agent.mappings[0]
                d['advertised_rtcp_host'],d['advertised_rtcp_port']=self.ice_agent.mappings[1]
            from .video_h264 import answer_layout
            answer=build_audio_sdp(d.get('advertised_media_ip',d['local_ip']),d.get('advertised_media_port',d['rtp_port']),(d['media']['payload_type'],),direction,d['sdp_origin'],d['sdp_version'],secure_key=d['media'].get('local_key'),rtcp_port=d.get('advertised_rtcp_port'),rtcp_host=d.get('advertised_rtcp_host'))
            if self.ice_enabled:answer+=self.ice_agent.attributes()
            answer=answer_layout(answer,req.body.decode('utf-8'),video=video).encode()
        except (ValueError,UnicodeError,KeyError,RuntimeError,OSError,TimeoutError) as exc:
            if self.ice_enabled and self.ice_agent and not self.ice_agent.enabled:
                d['hold_uncertain']=True;d['media_direction']='inactive';d['ice_restart_error']=str(exc)
            self._incoming_response(req,peer,488,'Not Acceptable Here','');return None
        d['media_direction']='inactive' if ice_restart else direction;d['sdp_template']=offer_body
        if ice_restart:
            d['media']=offer;d['ice_restart_pending']=True;d['ice_generation']=self.ice_agent.generation;d.pop('ice_restart_error',None)
        packet=self._incoming_response(req,peer,200,'OK','',answer)
        if len(self.incoming_finals)>=128:self.incoming_finals.pop(next(iter(self.incoming_finals)))
        self.incoming_finals[key]=(time.monotonic()+64,packet)
        d['reinvite_ack']=seq;d['reinvite_deadline']=time.monotonic()+32;d['reinvite_next']=time.monotonic()+.5;d['reinvite_interval']=.5;d['reinvite_answer']=packet
        if ice_restart:
            def finish_ice_restart():
                try:
                    self.ice_agent.wait_ready();d['media_direction']='sendrecv'
                except Exception as exc:
                    d['ice_restart_error']=str(exc);d['hold_uncertain']=True;d['media_direction']='inactive'
                finally:d['ice_restart_pending']=False
            threading.Thread(target=finish_ice_restart,daemon=True,name='NexusICE-Reinvite').start()
        return {'event':'media_direction','direction':direction}

    def restart_ice(self, timeout=8):
        """Perform a SIP re-INVITE ICE restart without downgrading media.

        A failed or ambiguous restart leaves the media path closed and marks the
        dialog uncertain; the caller must hang up rather than resume old RTP.
        """
        from .sip_server import Message, tag
        d=getattr(self,'dialog',None)
        if not self.ice_enabled or not self.ice_agent:raise RuntimeError('当前 SIP 账户未启用 ICE')
        if not d or d.get('state')!='confirmed':raise RuntimeError('当前没有已建立的 SIP 通话')
        if not self.sock:raise RuntimeError('SIP 信令连接已关闭')
        if d.get('video'):raise ValueError('当前视频通话不支持 ICE restart')
        if d.get('local_held') or d.get('hold_uncertain') or d.get('media_direction')!='sendrecv':raise RuntimeError('请先恢复为正常双向通话再重启 ICE')
        if d.get('await_ack') or d.get('reinvite_ack') is not None or d.get('ice_restart_pending'):raise RuntimeError('上一项 SIP/ICE 协商尚未完成')
        old_media=d['media'];old_key=old_media.get('remote_key')
        d['ice_restart_pending']=True;d.pop('ice_restart_error',None)
        try:
            attributes=self.ice_agent.restart_local()
            d['advertised_media_ip'],d['advertised_media_port']=self.ice_agent.mappings[0]
            d['advertised_rtcp_host'],d['advertised_rtcp_port']=self.ice_agent.mappings[1]
            d['cseq']+=1;seq=d['cseq'];d['sdp_version']+=1
            body=build_audio_sdp(d['advertised_media_ip'],d['advertised_media_port'],(old_media['payload_type'],),'sendrecv',d['sdp_origin'],d['sdp_version'],secure_key=old_media.get('local_key'),rtcp_port=d['advertised_rtcp_port'],rtcp_host=d['advertised_rtcp_host'])+attributes
            branch='z9hG4bK'+secrets.token_hex(10);auth_header=None;deadline=time.monotonic()+float(timeout)
            while True:
                via=f'SIP/2.0/{self.transport} {hostport(d["local_ip"],self.local_port)};branch={branch};rport'
                headers=[('via',via),('max-forwards','70'),('from',d['from']),('to',d['to']),('call-id',d['call_id']),('cseq',f'{seq} INVITE'),('contact',f"<sip:{self.username}@{hostport(d['local_ip'],self.local_port)};transport={self.transport.lower()}>"),('content-type','application/sdp')]
                if auth_header:headers.append(('authorization' if not auth_header.startswith('Proxy-Authorization:') else 'proxy-authorization',auth_header.split(':',1)[1].strip()))
                packet=Message(f"INVITE {d['target']} SIP/2.0",headers,body.encode()).wire()
                start,rh,response,status,peer=self._transaction(packet,deadline,invite=True,cancelable=False)
                if status>=300:
                    ack=Message(f"ACK {d['target']} SIP/2.0",[('via',via),('max-forwards','70'),('from',d['from']),('to',rh.get('to',d['to'])),('call-id',d['call_id']),('cseq',f'{seq} ACK')]).wire()
                    self.sock.sendto(ack,(self.server,self.port))
                    if len(d['hold_acks'])>=16:d['hold_acks'].pop(next(iter(d['hold_acks'])))
                    d['hold_acks'][f'{seq} INVITE']=(packet,ack,status)
                if status in (401,407) and auth_header is None:
                    challenge=parse_digest_challenge(rh.get('www-authenticate' if status==401 else 'proxy-authenticate',''))
                    auth_header=('Proxy-Authorization: ' if status==407 else 'Authorization: ')+digest_authorization(self.username,self.password,'INVITE',d['target'],challenge)
                    seq+=1;d['cseq']=seq;branch='z9hG4bK'+secrets.token_hex(10);continue
                if status!=200:raise RuntimeError(f'ICE restart 被拒绝：{status} {start}')
                to_header=rh.get('to',d['to'])
                if tag(to_header)!=d['remote_tag']:raise ValueError('ICE restart 应答对话标识不匹配')
                ack_via=f'SIP/2.0/{self.transport} {hostport(d["local_ip"],self.local_port)};branch=z9hG4bK{secrets.token_hex(10)};rport'
                ack=Message(f"ACK {d['target']} SIP/2.0",[('via',ack_via),('max-forwards','70'),('from',d['from']),('to',to_header),('call-id',d['call_id']),('cseq',f'{seq} ACK')]).wire()
                self.sock.sendto(ack,(self.server,self.port))
                if len(d['hold_acks'])>=16:d['hold_acks'].pop(next(iter(d['hold_acks'])))
                d['hold_acks'][f'{seq} INVITE']=(packet,ack,status)
                break
            media=parse_sdp_audio(response,(old_media['payload_type'],),secure=self.secure_media)
            if self.secure_media:
                if media['remote_key']!=old_key:raise ValueError('ICE restart 不允许隐式更换 SRTP 密钥')
                media['local_key']=old_media['local_key']
            self.ice_agent.set_remote(response,media);self.ice_agent.wait_ready()
            d['media']=media;d['sdp_template']=body;d['media_direction']='sendrecv';d['hold_uncertain']=False;d['ice_generation']=self.ice_agent.generation
            return {'generation':self.ice_agent.generation,'media':media}
        except Exception as exc:
            d['ice_restart_error']=str(exc);d['hold_uncertain']=True;d['media_direction']='inactive'
            raise HoldUncertain('ICE restart 未能确认，媒体已关闭，请结束通话') from exc
        finally:
            d['ice_restart_pending']=False

    def set_hold(self, held, timeout=5, *, music=False):
        """Change media direction in the established dialog, not a new call."""
        from .sip_server import parse, tag, Message
        d=getattr(self,'dialog',None)
        if not d or d.get('state')!='confirmed':raise RuntimeError('当前没有已建立的 SIP 通话')
        if d.get('await_ack') or d.get('reinvite_ack') is not None or d.get('ice_restart_pending'):raise RuntimeError('等待上一项 SIP 应答确认')
        if d.get('video'):raise ValueError('视频通话暂不支持保持及恢复，请先挂断')
        if d.get('hold_uncertain'):raise HoldUncertain('保持状态未确认，请结束通话')
        held=bool(held); direction=('sendonly' if music else 'inactive') if held else 'sendrecv'
        if held==d.get('local_held',False):return d['media_direction']
        d['cseq']+=1;seq=d['cseq'];d['sdp_version']+=1
        via=f"SIP/2.0/{self.transport} {hostport(d['local_ip'],self.local_port)};branch=z9hG4bK{secrets.token_hex(10)};rport"
        headers=[('via',via),('max-forwards','70'),('from',d['from']),('to',d['to']),('call-id',d['call_id']),('cseq',f'{seq} INVITE'),('contact',f"<sip:{self.username}@{hostport(d['local_ip'],self.local_port)};transport={self.transport.lower()}>"),('content-type','application/sdp')]
        body=build_audio_sdp(d.get('advertised_media_ip',d['local_ip']),d.get('advertised_media_port',d['rtp_port']),(d['media']['payload_type'],),direction,d['sdp_origin'],d['sdp_version'],secure_key=d['media'].get('local_key'),rtcp_port=d.get('advertised_rtcp_port'),rtcp_host=d.get('advertised_rtcp_host'))
        from .video_h264 import answer_layout
        if self.ice_enabled:body+=self.ice_agent.attributes()
        body=answer_layout(body,d.get('sdp_template') or body).encode()
        packet=Message(f"INVITE {d['target']} SIP/2.0",headers,body).wire()
        try:
            start,h,body,status,peer=self._transaction(packet,time.monotonic()+float(timeout),invite=True,cancelable=False)
            ack_headers=[(k,v) for k,v in headers if k not in ('contact','content-type','cseq','to','via')]
            ack_headers.extend([('via',via if status>=300 else via.split(';branch=')[0]+';branch=z9hG4bK'+secrets.token_hex(10)+';rport'),('to',h.get('to',d['to'])),('cseq',f'{seq} ACK')])
            ack=Message(f"ACK {d['target']} SIP/2.0",ack_headers).wire();self.sock.sendto(ack,(self.server,self.port))
            if len(d['hold_acks'])>=16:d['hold_acks'].pop(next(iter(d['hold_acks'])))
            d['hold_acks'][f'{seq} INVITE']=(packet,ack,status)
            if status>=300:raise RuntimeError(f'保持/恢复被拒绝：{status} {start}')
            if status!=200 or tag(h.get('to',''))!=d['remote_tag']:raise ValueError('保持应答对话不匹配')
            answer=self._hold_media(body,d)
            if held and answer['direction'] not in (('recvonly','inactive') if music else ('inactive',)):raise ValueError('对端未接受保持方向')
            d['local_held']=held
            d['media_direction']='sendonly' if held and music and answer['direction']=='recvonly' else 'sendrecv' if not held and answer['direction']=='sendrecv' else 'recvonly' if not held and answer['direction']=='sendonly' else 'inactive'
            return d['media_direction']
        except (OSError,ValueError,TimeoutError) as exc:
            d['hold_uncertain']=True;d['media_direction']='inactive';raise HoldUncertain('保持/恢复结果未确认，请结束通话') from exc

    def _video_reinvite(self, vp, video_key, direction, timeout, cancelable=False, waiting=None):
        """In-dialog re-INVITE: audio unchanged (sendrecv), our video section on port vp with `direction`
        (vp 0 = remove video). Returns (status, start, headers, answer text)."""
        from .sip_server import Message
        from .video_h264 import video_offer
        d=self.dialog
        d['cseq']+=1;seq=d['cseq'];d['sdp_version']+=1
        media_ip=d.get('advertised_media_ip',d['local_ip'])
        via=f"SIP/2.0/{self.transport} {hostport(d['local_ip'],self.local_port)};branch=z9hG4bK{secrets.token_hex(10)};rport"
        headers=[('via',via),('max-forwards','70'),('from',d['from']),('to',d['to']),('call-id',d['call_id']),('cseq',f'{seq} INVITE'),('contact',f"<sip:{self.username}@{hostport(d['local_ip'],self.local_port)};transport={self.transport.lower()}>"),('content-type','application/sdp')]
        body=build_audio_sdp(media_ip,d.get('advertised_media_port',d['rtp_port']),(d['media']['payload_type'],),'sendrecv',d['sdp_origin'],d['sdp_version'],secure_key=d['media'].get('local_key'),rtcp_port=d.get('advertised_rtcp_port'),rtcp_host=d.get('advertised_rtcp_host'))
        body+=video_offer(media_ip,vp,secure_key=video_key,rtcp_port=vp+1,direction=direction) if vp else video_offer(media_ip,0,direction='inactive')
        packet=Message(f"INVITE {d['target']} SIP/2.0",headers,body.encode()).wire()
        if cancelable:self.cancel_requested.clear()
        start,h,rbody,status,peer=self._transaction(packet,time.monotonic()+float(timeout),invite=True,cancelable=cancelable,provisional_callback=(lambda *a:waiting()) if waiting else None)
        ack_headers=[(k,v) for k,v in headers if k not in ('contact','content-type','cseq','to','via')]
        ack_headers.extend([('via',via.split(';branch=')[0]+';branch=z9hG4bK'+secrets.token_hex(10)+';rport'),('to',h.get('to',d['to'])),('cseq',f'{seq} ACK')])
        self.sock.sendto(Message(f"ACK {d['target']} SIP/2.0",ack_headers).wire(),(self.server,self.port))
        d['sdp_template']=body
        text=rbody.decode('utf-8','replace') if isinstance(rbody,(bytes,bytearray)) else (rbody or '')
        return status,start,h,text

    def add_video(self, video_port, timeout=60, waiting=None):
        """Open our camera: a voice call becomes a video call, or (while we only receive the other side's
        picture) we start sending ours. The other side is asked to open its own camera too; if it does not,
        it still sees us and we do not see it (answer recvonly). Returns True when a video stream runs.
        A failure leaves the call as it was."""
        from .sip_server import tag
        from .video_h264 import parse_video
        d=getattr(self,'dialog',None)
        if not d or d.get('state')!='confirmed':raise RuntimeError('当前没有已建立的 SIP 通话')
        if d.get('await_ack') or d.get('reinvite_ack') is not None or d.get('ice_restart_pending'):raise RuntimeError('等待上一项 SIP 应答确认')
        if d.get('video') and d.get('video_send'):raise ValueError('已在视频通话中')
        if d.get('local_held') or d.get('hold_uncertain'):raise RuntimeError('通话保持中不能开启视频')
        if not self._video_allowed():raise ValueError('当前通话不支持视频')
        had=d.get('video')
        vp=int(d.get('video_port') or 0) if had else int(video_port)
        if not 1<=vp<=65535 or vp in (int(d['rtp_port']),int(d['rtp_port'])+1):raise ValueError('视频端口无效')
        video_key=d.get('video_local_key') if had else (new_key() if self._call_secure(d) else None)
        # 180 = the other side is being asked: wait (at least 45 s), the user may cancel (CANCEL)
        status,start,h,text=self._video_reinvite(vp,video_key,'sendrecv',timeout,cancelable=True,waiting=waiting)
        if status==491:raise VideoGlare('对方也在请求')
        if status==487:raise VideoCancelled('已取消视频请求')
        if status!=200:
            warning=h.get('warning','')
            raise RuntimeError(f'对端未接受视频：{status} {start}'+(f'（{warning}）' if warning else ''))
        if tag(h.get('to',''))!=d['remote_tag']:raise ValueError('视频应答对话不匹配')
        video=parse_video(text)
        if not video or video.get('disabled') or video.get('direction')=='inactive':
            d['video']=None;d['video_send']=False;d['remote_video_send']=False;d['video_port']=None;return False   # m=video 0
        d['video']=video;d['video_local_key']=video_key;d['video_port']=vp
        d['video_send']=video_receives(video.get('direction','sendrecv'));d['remote_video_send']=video_sends(video.get('direction','sendrecv'))
        return True

    def drop_video(self, timeout=30):
        """Close our camera. While the other side still shows its picture we keep receiving it (recvonly);
        otherwise the video section goes (port 0) and the call is voice only. Returns True when the other side
        confirmed. Our camera stops regardless of the answer."""
        from .video_h264 import parse_video
        d=getattr(self,'dialog',None)
        if not d or d.get('state')!='confirmed':raise RuntimeError('当前没有已建立的 SIP 通话')
        if d.get('await_ack') or d.get('reinvite_ack') is not None or d.get('ice_restart_pending'):raise RuntimeError('等待上一项 SIP 应答确认')
        if not d.get('video'):return True   # already audio only
        keep=bool(d.get('remote_video_send'))
        d['video_send']=False
        if not keep:d['video']=None;d['remote_video_send']=False   # we stop video locally no matter how the peer answers
        vp=int(d.get('video_port') or 0) if keep else 0
        key=d.get('video_local_key')
        if not keep:d['video_local_key']=None;d['video_port']=None
        try:
            status,start,h,text=self._video_reinvite(vp,key,'recvonly',timeout)
            if status==200 and keep:
                video=parse_video(text)
                if not video or video.get('disabled') or not video_sends(video.get('direction','sendrecv')):
                    d['video']=None;d['remote_video_send']=False;d['video_local_key']=None;d['video_port']=None
                else:d['video']=video
            return status==200
        except (OSError,ValueError,TimeoutError):
            return False

    def _poll_packet(self):
        import select
        if self.transport != "UDP":
            try:return self.sock.poll()
            except (OSError, ValueError):
                self.registered=False;self.close();raise
        if not select.select([self.sock],[],[],0)[0]:return None
        return self.sock.recvfrom(65535)

    def poll_incoming(self):
        """Nonblocking idle/ringing receive; caller serializes access with other transactions."""
        import select
        if not self.registered or not self.sock:return None
        now=time.monotonic()
        self.incoming_finals={k:v for k,v in self.incoming_finals.items() if v[0]>now}
        if self.pending_incoming and now>=self.pending_incoming['deadline']:
            self._finish_invite(480,'Temporarily Unavailable');return {'event':'timeout'}
        packet=self._poll_packet()
        if not packet:return None
        data,peer=packet
        if self._trusted_peer(peer):self.last_heard=time.monotonic()
        return self._handle_incoming_request(data,peer)

    def reject_incoming(self, code=486, reason='Busy Here', note=''):
        """note -> X-LineFacet-Reason, so the server's missed-call message can tell rejected from blacklist etc."""
        self._finish_invite(code, reason, extra=[('x-linefacet-reason', note)] if note else ())

    def answer_incoming(self, local_rtp_port, *, video_port=None, send_video=True):
        """send_video: our camera opens (answered as a video call). False with a video_port: answered with voice,
        the caller's picture still comes (it chose to show it; we did not agree to show ours)."""
        from .sip_server import tag
        p=self.pending_incoming
        if not p:raise RuntimeError('来电已结束')
        if not 1<=int(local_rtp_port)<=65535:raise ValueError('本地 RTP 端口无效')
        req=p['request'];local_ip,self.local_port=self.sock.getsockname()[:2]
        if local_ip in ('0.0.0.0','::'):
            with socket.socket(self._signal_family(),socket.SOCK_DGRAM) as probe:
                probe.connect(p['peer']);local_ip=probe.getsockname()[0]
        self.local_host=local_ip
        origin=int(time.time());media_ip,media_port=self.media_address(local_ip,local_rtp_port)
        sdp=build_audio_sdp(media_ip,media_port,p['media']['negotiated_payloads'],origin=origin,secure_key=p['media'].get('local_key'),rtcp_port=self.discovered_rtcp_port,rtcp_host=self.discovered_rtcp_host)
        from .video_h264 import answer_layout
        video=None;video_key=None
        if video_port is not None:
            if not p.get('video') or not self._video_allowed() or int(video_port) in (int(local_rtp_port),int(local_rtp_port)+1):raise ValueError('对端未提供可用视频或端口冲突')
            if self.secure_media:
                from .secure_media import new_key
                video_key=new_key()
            video={**p['video'],'local_host':media_ip,'local_port':int(video_port),'rtcp_port':int(video_port)+1,'secure_key':video_key,'direction':video_answer_direction(p['video'].get('direction','sendrecv'),send_video)}
            if video['direction']=='inactive':video=None;video_key=None
        template=req.body.decode('utf-8')
        if self.ice_enabled:sdp+=self.ice_agent.attributes()
        sdp=answer_layout(sdp,template,video).encode()
        packet=self._finish_invite(200,'OK',sdp,[('x-linefacet-conference','1')] if p.get('conference') else ())
        self.dialog={'conference':p.get('conference'),'call_id':req.get('call-id'),'local_tag':p['tag'],'remote_tag':tag(req.get('from')),'from':req.get('to')+';tag='+p['tag'],'to':req.get('from'),'target':p['contact'],'cseq':0,'local_ip':local_ip,'media':p['media'],'state':'confirmed','peer':p['peer'],'incoming':True,'await_ack':True,'invite_seq':int(req.get('cseq').split()[0]),'ack_deadline':time.monotonic()+32,'next_200':time.monotonic()+.5,'interval':.5,'answer_packet':packet,'rtp_port':int(local_rtp_port),'advertised_media_ip':media_ip,'advertised_media_port':media_port,'advertised_rtcp_port':self.discovered_rtcp_port,'advertised_rtcp_host':self.discovered_rtcp_host,'sdp_template':template,'video':p.get('video') if video else None,'video_local_key':video_key,'video_port':int(video_port) if video else None,'video_send':bool(video and send_video),'remote_video_send':bool(video and video_sends(p['video'].get('direction','sendrecv'))),'sdp_origin':origin,'sdp_version':1,'local_held':False,'media_direction':'sendrecv','remote_seq':int(req.get('cseq').split()[0]),'hold_acks':{}}
        if self.ice_enabled:self.ice_agent.wait_ready()
        return dict(self.dialog)

    def poll_remote_bye(self):
        """Nonblocking receive for a confirmed outgoing UDP dialog.

        Called only while no other SIP transaction owns the socket.
        """
        import select
        d=getattr(self,'dialog',None)
        if not d or not self.sock:return False
        if d.get('await_ack'):
            now=time.monotonic()
            if now>=d['ack_deadline']:
                self.dialog=None;return True
            if self.transport=="UDP" and now>=d['next_200']:
                self.sock.sendto(d['answer_packet'],d['peer']);d['interval']=min(4,d['interval']*2);d['next_200']=now+d['interval']
        if d.get('reinvite_ack') is not None:
            now=time.monotonic()
            if now>=d['reinvite_deadline']:
                d['hold_uncertain']=True;d['media_direction']='inactive';d.pop('reinvite_ack',None)
            elif self.transport=='UDP' and now>=d['reinvite_next']:
                self.sock.sendto(d['reinvite_answer'],d['peer']);d['reinvite_interval']=min(4,d['reinvite_interval']*2);d['reinvite_next']=now+d['reinvite_interval']
        packet=self._poll_packet()
        if not packet:return False
        data,peer=packet
        start,h,_,status=parse_sip_message(data)
        if status is not None:
            from .sip_server import parse
            cached=d.get('hold_acks',{}).get(h.get('cseq'))
            if cached and status==cached[2] and self._match_response(data,peer,parse(cached[0])) and h.get('to')==d['to']:
                self.sock.sendto(cached[1],peer);return False
            if d.get('ack_packet') and status==200 and self._match_response(data,peer,parse(d['invite_packet'])) and h.get('to')==d['to']:
                self.sock.sendto(d['ack_packet'],peer)
            return False
        if not start.startswith('BYE '):
            self._handle_incoming_request(data,peer);return False
        if peer!=d.get('peer') or h.get('call-id')!=d['call_id']:return False
        def tag(value):
            match=re.search(r';tag=([^;>\s]+)',value)
            return match.group(1) if match else ''
        if not d.get('remote_tag') or tag(h.get('from',''))!=d['remote_tag'] or tag(h.get('to',''))!=d['local_tag']:return False
        if not re.fullmatch(r'[0-9]+ BYE',h.get('cseq','')) or not h.get('via'):return False
        from .sip_server import parse
        try:request=parse(data)
        except ValueError:return False
        self._incoming_response(request,peer,200,'OK','');self.dialog=None
        # answered at the same moment on two devices: the later one gets ACK, then a BYE with Reason
        from .conference import elsewhere
        self.elsewhere=elsewhere(request.get('reason'),request.get('x-linefacet-device'))
        return True

    def send_dtmf(self, digit, timeout=5):
        """Send one in-dialog SIP INFO digit. 202 means queued, not modem delivery."""
        from .sip_server import Message, tag
        d=getattr(self,'dialog',None)
        if not d or d.get('state')!='confirmed' or d.get('await_ack') or d.get('local_held') or d.get('media_direction','sendrecv')!='sendrecv' or d.get('hold_uncertain'):
            raise RuntimeError('No active SIP audio dialog')
        if not isinstance(digit,str) or len(digit)!=1 or digit not in '0123456789*#':raise ValueError('Invalid DTMF digit')
        d['cseq']+=1
        headers=[('via',f"SIP/2.0/{self.transport} {hostport(d['local_ip'],self.local_port)};branch=z9hG4bK{secrets.token_hex(10)};rport"),('max-forwards','70'),('from',d['from']),('to',d['to']),('call-id',d['call_id']),('cseq',f"{d['cseq']} INFO"),('content-type','application/dtmf-relay')]
        packet=Message(f"INFO {d['target']} SIP/2.0",headers,f'Signal={digit}\r\nDuration=160\r\n'.encode()).wire()
        start,h,body,status,_=self._transaction(packet,time.monotonic()+float(timeout))
        if status not in (200,202) or tag(h.get('to',''))!=tag(d['to']):raise RuntimeError(f'SIP INFO rejected: {status}')
        return {'status':status,'queued':status==202}

    def send_location(self, timeout=2):
        """Position found or improved during a call, as SIP INFO; the body equals X-LineFacet-Location. Returns the status."""
        from .sip_server import Message
        d=getattr(self,'dialog',None)
        if not d or d.get('state')!='confirmed' or d.get('await_ack') or d.get('hold_uncertain') or not re.fullmatch(r'[A-Za-z0-9=;%:._~-]{1,700}',self.location):return None
        d['cseq']+=1
        headers=[('via',f"SIP/2.0/{self.transport} {hostport(d['local_ip'],self.local_port)};branch=z9hG4bK{secrets.token_hex(10)};rport"),('max-forwards','70'),('from',d['from']),('to',d['to']),('call-id',d['call_id']),('cseq',f"{d['cseq']} INFO"),('content-type','application/x-linefacet-location')]
        return self._transaction(Message(f"INFO {d['target']} SIP/2.0",headers,self.location.encode()).wire(),time.monotonic()+float(timeout))[3]

    def hangup(self, timeout=5):
        """Send BYE for an established outgoing dialog and await final response."""
        if not getattr(self,'dialog',None) or self.dialog.get('state')!='confirmed':
            raise RuntimeError('当前没有已建立的 SIP 通话')
        d=self.dialog; s=self._socket(); cseq=int(d['cseq'])+1; branch='z9hG4bK'+secrets.token_hex(10)
        packet=(f"BYE {d['target']} SIP/2.0\r\nVia: SIP/2.0/{self.transport} {hostport(d['local_ip'],self.local_port)};branch={branch};rport\r\n"
            f"Max-Forwards: 70\r\nFrom: {d['from']}\r\nTo: {d['to']}\r\nCall-ID: {d['call_id']}\r\n"
            f"CSeq: {cseq} BYE\r\nContent-Length: 0\r\n\r\n").encode()
        start,headers,body,status,_=self._transaction(packet,time.monotonic()+float(timeout))
        if status not in (200,481): raise RuntimeError(f'SIP BYE 失败：{status} {start}')
        d['state']='terminated'; self.dialog=None
        return {'status':status,'state':'terminated'}

    def unregister(self):
        self.registration_wanted=False
        result = self.register(expires=0); self.registered = False; return result

    def registration_due(self, now=None):
        """Only retry a previously successful registration, never a call."""
        now=time.monotonic() if now is None else now
        if not self.registration_wanted or self.dialing or self.pending_incoming or getattr(self,'dialog',None):return False
        return now >= (self.refresh_due_at if self.registered and now<self.registered_until else self.retry_at)

    def maintain_registration(self):
        """Called by the single signaling owner, while idle."""
        if not self.registration_due():return None
        try:
            if not self.registered or time.monotonic()>=self.registered_until:
                self.close()
                # Re-resolve registrar after a network change.
                self.__dict__.pop('_registrar_ips',None)
            result=self.register(self.expires)
            if not result['registered']:raise RuntimeError('注册已失效')
            return result
        except Exception as e:
            from .conference import UpgradeRequired
            if isinstance(e,UpgradeRequired):
                self.close();self.registration_wanted=False;raise   # no automatic retry until the user acts
            self.close();self.registration_wanted=True
            self.retry_at=time.monotonic()+self.retry_delay
            self.retry_delay=min(15,self.retry_delay*2)
            raise

    def close(self):
        if self.sock:
            try: self.sock.close()
            finally: self.sock = None
        if self.ice_agent:
            try:self.ice_agent.close()
            finally:self.ice_agent=None
        self.registered=False
        self.__dict__.pop("_registrar_ips",None)
        self.pending_incoming=None


def rtp_packet(payload: bytes, sequence: int, timestamp: int, ssrc: int, marker=False, payload_type=0):
    validate_payloads((payload_type,))
    return struct.pack("!BBHII", 0x80, (0x80 if marker else 0) | payload_type, sequence & 0xffff,
                       timestamp & 0xffffffff, ssrc & 0xffffffff) + payload


def parse_rtp(packet: bytes, allowed_payloads=(0,), *, event_payload=None):
    if len(packet) < 12: raise ValueError("RTP 包长度不足")
    b0, b1, seq, ts, ssrc = struct.unpack("!BBHII", packet[:12])
    if b0 >> 6 != 2: raise ValueError("RTP 版本不是 2")
    offset = 12 + 4 * (b0 & 0x0f)
    if len(packet) < offset: raise ValueError("RTP CSRC 列表不完整")
    if b0 & 0x10:
        if len(packet) < offset + 4: raise ValueError("RTP 扩展头不完整")
        words = struct.unpack("!H", packet[offset+2:offset+4])[0]; offset += 4 + words * 4
    if len(packet) < offset: raise ValueError("RTP 扩展长度无效")
    pt=b1 & 0x7f
    if pt not in validate_payloads(allowed_payloads) and pt!=event_payload: raise ValueError('RTP payload type 未协商')
    end=len(packet)
    if b0 & 0x20:
        padding=packet[-1]
        if not 1<=padding<=end-offset:raise ValueError('RTP padding 无效')
        end-=padding
    if end<=offset:raise ValueError('RTP 音频为空')
    return {"sequence": seq, "timestamp": ts, "ssrc": ssrc, "marker": bool(b1 & 0x80), "payload_type":pt,"payload": packet[offset:end]}


def linear_to_mulaw(sample: int) -> int:
    sample = max(-32635, min(32635, int(sample))); sign = 0x80 if sample < 0 else 0
    sample = abs(sample) + 0x84; exponent = 7; mask = 0x4000
    while exponent > 0 and not sample & mask: exponent -= 1; mask >>= 1
    mantissa = (sample >> (exponent + 3)) & 0x0f
    return (~(sign | (exponent << 4) | mantissa)) & 0xff


def mulaw_to_linear(value: int) -> int:
    value = (~value) & 0xff; sign = value & 0x80; exponent = (value >> 4) & 7; mantissa = value & 0x0f
    sample = ((mantissa << 3) + 0x84) << exponent; sample -= 0x84
    return -sample if sign else sample


def linear_to_alaw(sample: int) -> int:
    sample=max(-32768,min(32767,int(sample))) >> 3
    mask=0xd5 if sample>=0 else 0x55
    if sample<0:sample=-sample-1
    segment=max(0,sample.bit_length()-5)
    if segment>=8:return 0x7f ^ mask
    quant=(sample>>1)&15 if segment<2 else (sample>>segment)&15
    return ((segment<<4)|quant)^mask


def alaw_to_linear(value: int) -> int:
    value=(value ^ 0x55)&255
    segment=(value>>4)&7
    magnitude=(value&15)<<4
    magnitude+=8 if segment==0 else 0x108
    if segment>1:magnitude <<= segment-1
    return magnitude if value&0x80 else -magnitude


class RtpEndpoint:
    """UDP RTP/SRTP endpoint for the negotiated audio codec; audio I/O is caller-owned."""
    def __init__(self, remote_host, remote_port, local_port=0, sock=None, payload_type=0, allowed_payloads=None, *, secure_keys=None):
        self.payload_type=payload_type;self.allowed_payloads=validate_payloads((payload_type,) if allowed_payloads is None else allowed_payloads)
        if payload_type not in self.allowed_payloads:raise ValueError("发送编码未协商")
        self.codec=None;self.sample_rate=8000;self.clock_rate=8000
        if any(pt in HD_PAYLOADS for pt in self.allowed_payloads):
            if self.allowed_payloads!=(payload_type,):raise ValueError('高清编码不支持通话中混合切换')
            from .hd_codecs import Codec,CLOCKS,SAMPLE_RATE
            self.codec=Codec(payload_type);self.sample_rate=SAMPLE_RATE;self.clock_rate=CLOCKS[payload_type]
        self.secure=None
        if secure_keys is not None:
            from .secure_media import Pair
            try:self.secure=Pair(*secure_keys)
            except Exception:
                if self.codec:self.codec.close()
                raise
        self.event_payload=None
        self.remote = (remote_host, int(remote_port)); self.sock = sock or socket.socket(socket.AF_INET6 if ":" in remote_host else socket.AF_INET, socket.SOCK_DGRAM)
        try:
            if not self.sock.getsockname()[1]:self.sock.bind(("::" if ":" in remote_host else "", int(local_port)))
            elif local_port and self.sock.getsockname()[1]!=int(local_port):raise ValueError("预留 RTP 端口不匹配")
            self.sock.settimeout(.2)
            if hasattr(self.sock,"prepare_peer"):self.sock.prepare_peer(self.remote)
        except Exception:
            self.sock.close()
            if self.codec:self.codec.close()
            if self.secure:self.secure.close()
            raise
        self.sequence = secrets.randbelow(65536); self.timestamp = secrets.randbelow(2**32)
        self.ssrc = secrets.randbelow(2**32); self.closed = False
        from .rtcp import Quality
        self.quality=Quality(self.ssrc,clock_rate=self.clock_rate)

    @property
    def local_port(self): return self.sock.getsockname()[1]

    def send_pcm16(self, pcm: bytes):
        if len(pcm) % 2: raise ValueError("PCM16 数据长度必须为偶数")
        import array, sys
        samples = array.array("h"); samples.frombytes(pcm)
        if sys.byteorder != "little": samples.byteswap()
        encode=linear_to_mulaw if self.payload_type==0 else linear_to_alaw
        payload = self.codec.encode(pcm) if self.codec else bytes(encode(x) for x in samples)
        packet=rtp_packet(payload,self.sequence,self.timestamp,self.ssrc,payload_type=self.payload_type)
        stamp=self.timestamp
        # Consume sequence even when network send fails; never reuse an SRTP IV.
        self.sequence=(self.sequence+1)&0xffff;self.timestamp=(self.timestamp+len(samples)*self.clock_rate//self.sample_rate)&0xffffffff
        if self.secure:packet=self.secure.protect(packet)
        self.sock.sendto(packet,self.remote)
        self.quality.on_send(stamp,len(payload))
        return len(payload)

    def receive_packet(self):
        packet, peer = self.sock.recvfrom(65535)
        if self.remote[1] and peer_endpoint(peer) != self.remote:raise ValueError("RTP 来源与协商地址不符")
        if self.secure:packet=self.secure.unprotect(packet)
        parsed = parse_rtp(packet,self.allowed_payloads,event_payload=self.event_payload)
        limit=1275*6+64 if self.payload_type==111 else 1600
        if len(parsed['payload'])>limit:raise ValueError('RTP 音频包超过支持长度')
        self.quality.on_receive(parsed)
        return parsed

    def decode_packet(self,parsed):
        if self.event_payload is not None and parsed['payload_type']==self.event_payload:raise ValueError('DTMF is not audio')
        if self.codec:return self.codec.decode(parsed['payload'])
        import array, sys
        decode=mulaw_to_linear if parsed["payload_type"]==0 else alaw_to_linear
        samples = array.array("h", (decode(x) for x in parsed["payload"]))
        if sys.byteorder != "little": samples.byteswap()
        return samples.tobytes()

    def receive_pcm16(self):
        parsed=self.receive_packet()
        return self.decode_packet(parsed),parsed

    def close(self):
        if not self.closed:
            self.closed = True; self.sock.close()
            if self.codec:self.codec.close()
            if self.secure:self.secure.close()


class RtpMediaSession:
    """Bidirectional RTP/SRTP audio bridge between sounddevice and a remote RTP peer.

    Requires a negotiated remote RTP host/port and two Windows audio endpoints.
    This class does not perform SIP INVITE/SDP negotiation itself.
    """
    def __init__(self, remote_host, remote_port, input_device, output_device, sound_backend=None, local_port=0, payload_type=0, allowed_payloads=None, rtcp_port=None, *, secure_keys=None, echo_reduction=False, reservation=None, rtcp_host=None):
        import queue, threading
        if sound_backend is None:
            import sounddevice as sound_backend
        self.backend=sound_backend; self.reserved_rtcp=None
        rtp_sock=None
        if reservation is not None:rtp_sock,self.reserved_rtcp=reservation.take()
        try:self.rtp=RtpEndpoint(remote_host,remote_port,local_port,sock=rtp_sock,payload_type=payload_type,allowed_payloads=allowed_payloads,secure_keys=secure_keys)
        except BaseException:
            if rtp_sock:rtp_sock.close()
            if self.reserved_rtcp:self.reserved_rtcp.close();self.reserved_rtcp=None
            raise
        self.sample_rate=self.rtp.sample_rate;self.frame_samples=self.sample_rate//50;self.frame_bytes=self.frame_samples*2
        self.echo=None;self.echo_frames=0;self.echo_bypassed=0;self.echo_error='';self.echo_seq=0;self.echo_reference=queue.Queue(maxsize=3)
        if echo_reduction:
            from .echo_control import EchoCanceller
            try:self.echo=EchoCanceller(self.sample_rate)
            except Exception:
                self.rtp.close()
                if self.reserved_rtcp:self.reserved_rtcp.close();self.reserved_rtcp=None
                raise
        self.rtcp=None;self.rtcp_error='';self.remote_rtcp_host=rtcp_host or self.rtp.remote[0];self.remote_rtcp_port=rtcp_port if rtcp_port is not None else (remote_port+1 if 0<remote_port<65535 else 0)
        self.input_device=input_device; self.output_device=output_device; self.rx=queue.Queue(maxsize=20); self.playback_remainder=b''
        self.tx=queue.Queue(maxsize=20)
        self.stop_event=threading.Event(); self.rx_thread=None; self.tx_thread=None; self.input_stream=None; self.output_stream=None
        self.dropped_rx=0; self.dropped_tx=0; self.last_error=None
        self.mic_muted=False; self.speaker_muted=False; self.media_lock=threading.RLock(); self.tx_lock=threading.Lock(); self.gain=1.0; self.pcm_sink=None; self.media_paused=False;self.media_direction="sendrecv";self.hold_music=b"";self.music_pos=0;self.tx_epoch=0;self.bridge_mode=False;self.bridge_owner=None;self.event_sink=None

    def start(self, *, headless=False):
        import queue
        def capture(indata,frames,timing,status):
            epoch=self.tx_epoch
            if self.stop_event.is_set() or self.media_direction!="sendrecv" or self.bridge_mode: return
            reference=None
            if self.echo:
                while True:
                    try:reference=self.echo_reference.get_nowait()
                    except queue.Empty:break
                if reference and (reference[0]!=epoch or time.monotonic()-reference[2]>.08 or status):reference=None
            try:
                with self.tx_lock:
                    if not self.bridge_mode:self.tx.put_nowait((epoch,bytes(indata) if not self.mic_muted else bytes(len(indata)),reference))
            except queue.Full: self.dropped_tx += 1
        def playback(outdata,frames,timing,status):
            needed=frames*2
            if self.bridge_mode or self.media_direction not in ("sendrecv","recvonly"):outdata[:]=bytes(needed);return
            data=self.playback_remainder; self.playback_remainder=b''
            while len(data)<needed:
                try:
                    if self.bridge_mode:outdata[:]=bytes(needed);return
                    data+=self.rx.get_nowait()
                except queue.Empty:break
            self.playback_remainder=data[needed:]
            data=data[:needed]
            if self.speaker_muted:data=bytes(needed)
            elif self.gain!=1.0:
                import array
                samples=array.array('h');samples.frombytes(data[:len(data)//2*2]);data=array.array('h',(max(-32768,min(32767,int(x*self.gain))) for x in samples)).tobytes()
            outdata[:]=bytes(needed) if self.bridge_mode else data[:needed].ljust(needed,b"\x00")
            if self.echo:
                self.echo_seq+=1
                if not status:
                    ref=(self.tx_epoch,self.echo_seq,time.monotonic(),bytes(outdata))
                    try:self.echo_reference.put_nowait(ref)
                    except queue.Full:
                        try:self.echo_reference.get_nowait();self.echo_reference.put_nowait(ref)
                        except (queue.Empty,queue.Full):pass
        self._capture=capture;self._playback=playback
        try:
            if not headless:
                self.output_stream=self.backend.RawOutputStream(device=self.output_device,samplerate=self.sample_rate,channels=1,dtype="int16",blocksize=self.frame_samples,callback=playback)
                self.input_stream=self.backend.RawInputStream(device=self.input_device,samplerate=self.sample_rate,channels=1,dtype="int16",blocksize=self.frame_samples,callback=capture)
                self.output_stream.start(); self.input_stream.start()
        except Exception:
            self.stop_event.set()
            for stream in (self.input_stream,self.output_stream):
                if stream:
                    try: stream.stop()
                    except Exception: pass
                    try: stream.close()
                    except Exception: pass
            self.rtp.close()
            if self.reserved_rtcp:self.reserved_rtcp.close();self.reserved_rtcp=None
            if self.echo:self.echo.close()
            raise
        import threading
        def transmit_loop():
            next_music=time.monotonic()
            while not self.stop_event.is_set() or not self.tx.empty():
                if self.media_direction=='sendonly':
                    if self.stop_event.is_set():break
                    try:
                        with self.tx_lock:
                            if self.media_direction=='sendonly' and self.hold_music and not self.bridge_mode:
                                frame=self.hold_music[self.music_pos:self.music_pos+self.frame_bytes]
                                if len(frame)<self.frame_bytes:frame+=self.hold_music[:self.frame_bytes-len(frame)]
                                self.music_pos=(self.music_pos+self.frame_bytes)%len(self.hold_music)
                                self.rtp.send_pcm16(frame);self._record_pcm('uplink',frame)
                    except Exception as exc:self.last_error=str(exc);self.dropped_tx+=1
                    next_music=max(time.monotonic(),next_music+.02)
                    self.stop_event.wait(max(.001,next_music-time.monotonic()));continue
                next_music=time.monotonic()
                try: epoch,pcm,reference=self.tx.get(timeout=.02)
                except queue.Empty: continue
                try:
                    with self.tx_lock:
                        if self.stop_event.is_set() or self.media_direction!="sendrecv" or epoch!=self.tx_epoch or (self.bridge_mode and (not self.bridge_owner or not self.bridge_owner.valid() or getattr(self.bridge_owner,'held',False))):continue
                        sent=bytes(len(pcm)) if self.mic_muted else pcm
                        if self.echo and not self.bridge_mode:
                            if not self.mic_muted and reference and reference[0]==epoch and len(pcm)==self.frame_bytes and len(reference[3])==len(pcm):
                                try:
                                    sent=self.echo.process(reference[3],pcm,reference[1]);self.echo_frames+=1
                                except Exception as exc:
                                    self.echo_error=str(exc);self.echo.reset();self.echo_bypassed+=1
                            else:
                                if self.echo.last_seq is not None:self.echo.reset()
                                self.echo_bypassed+=1
                        self.rtp.send_pcm16(sent)
                        self._record_pcm('uplink',sent)
                except Exception as exc:
                    self.last_error=str(exc); self.dropped_tx += 1
        self.tx_thread=threading.Thread(target=transmit_loop,daemon=True); self.tx_thread.start()
        from .rtp_buffer import ReorderBuffer
        self.jitter=ReorderBuffer(gap_factory=(lambda _:b'') if self.rtp.codec else bytes);self.rtp.sock.settimeout(.02)
        def receive_loop():
            while not self.stop_event.is_set():
                try:
                    meta=self.rtp.receive_packet()
                    # An opt-in cellular early bridge is strictly network-to-extension.
                    owner=self.bridge_owner
                    if owner and (getattr(owner,'early',False) or getattr(owner,'held',False)):continue
                    if self.rtp.event_payload is not None and meta['payload_type']==self.rtp.event_payload:
                        # Consume the shared sequence number without decoding event bytes as PCM.
                        if self.media_direction in ('sendrecv','recvonly'):self.jitter.push(None,meta)
                    else:
                        pcm=meta['payload'] if self.rtp.codec else self.rtp.decode_packet(meta)
                        if self.media_direction in ('sendrecv','recvonly'):self.jitter.push(pcm,meta)
                except socket.timeout:pass
                except OSError:
                    if self.stop_event.is_set():break
                    time.sleep(.02)
                except Exception as exc:
                    self.last_error=str(exc);time.sleep(.01)
                for pcm in self.jitter.drain(self.event_sink):
                    if self.media_direction not in ("sendrecv","recvonly"):continue
                    if self.rtp.codec:
                        try:pcm=self.rtp.codec.decode(pcm) if pcm else bytes(self.frame_bytes)
                        except (ValueError,RuntimeError) as exc:self.last_error=str(exc);continue
                    if (headless or self.bridge_mode) and (not self.bridge_owner or not self.bridge_owner.valid()):continue
                    if getattr(self.bridge_owner,'early',False) or getattr(self.bridge_owner,'held',False):continue
                    self._record_pcm('downlink',pcm)
                    try:self.rx.put_nowait(pcm)
                    except queue.Full:
                        self.dropped_rx += 1
                        try:self.rx.get_nowait(); self.rx.put_nowait(pcm)
                        except (queue.Empty,queue.Full):pass
        self.rx_thread=threading.Thread(target=receive_loop,daemon=True); self.rx_thread.start()
        if self.remote_rtcp_port and self.rtp.local_port<65535:
            from .rtcp import RtcpSession
            try:self.rtcp=RtcpSession(self.rtp.quality,self.rtp.local_port+1,(self.remote_rtcp_host,self.remote_rtcp_port),secure=self.rtp.secure,sock=self.reserved_rtcp);self.reserved_rtcp=None
            except OSError as exc:self.rtcp_error='RTCP 端口不可用：'+str(exc)
        else:self.rtcp_error='对端未协商独立 RTCP 端口'
        return self.rtp.local_port

    def bridge_attach(self,owner):
        with self.media_lock,self.tx_lock:
            if self.bridge_mode or self.stop_event.is_set() or self.media_direction!='sendrecv' or not self.tx_thread or not self.rx_thread:raise RuntimeError('SIP PCM unavailable for bridge')
            self.bridge_mode=True;self.bridge_owner=owner;self.tx_epoch+=1
            self._clear_bridge_queues()
    def _clear_bridge_queues(self):
        import queue
        for q in (self.tx,self.rx):
            while True:
                try:q.get_nowait()
                except queue.Empty:break
        self.playback_remainder=b''
    def bridge_detach(self,owner):
        with self.tx_lock:
            if self.bridge_owner is owner:
                self.bridge_owner=None;self.tx_epoch+=1;self._clear_bridge_queues()
    def quality_snapshot(self):
        return {**self.rtp.quality.snapshot(),'rtcp_active':bool(self.rtcp),'rtcp_error':self.rtcp_error or (self.rtcp.error if self.rtcp else ''),'dropped_rx':self.dropped_rx,'dropped_tx':self.dropped_tx,'echo_enabled':bool(self.echo),'echo_frames':self.echo_frames,'echo_bypassed':self.echo_bypassed,'echo_error':self.echo_error}

    def _record_pcm(self,direction,pcm):
        sink=self.pcm_sink
        if sink:
            try:sink(direction,pcm)
            except Exception as exc:self.last_error='录音提交失败：'+str(exc)

    def set_hold_music(self,pcm):
        if not isinstance(pcm,bytes) or len(pcm)%2 or not 320<=len(pcm)<=8000*2*300:raise ValueError('保持音乐 PCM 无效')
        if self.sample_rate==16000:
            from .hd_codecs import upsample_music
            pcm=upsample_music(pcm)
        with self.tx_lock:self.hold_music=pcm;self.music_pos=0

    def set_media_paused(self, paused):
        self.set_media_direction('inactive' if paused else 'sendrecv')

    def set_media_direction(self,direction):
        """Only sendrecv can transmit the microphone; sendonly plays hold audio."""
        import queue
        if direction not in ('sendrecv','sendonly','recvonly','inactive'):raise ValueError('无效媒体方向')
        with self.tx_lock:
            if self.media_direction==direction:return
            self.media_direction=direction;self.media_paused=direction=='inactive';self.music_pos=0;self.tx_epoch+=1
            for q in (self.tx,self.rx):
                while True:
                    try:q.get_nowait()
                    except queue.Empty:break
            self.playback_remainder=b''
            if hasattr(self,'jitter'):
                from .rtp_buffer import ReorderBuffer
                self.jitter=ReorderBuffer(gap_factory=(lambda _:b'') if self.rtp.codec else bytes)

    def set_microphone_mute(self, muted):
        import queue
        with self.tx_lock:
            self.mic_muted=bool(muted);self.tx_epoch+=1
            while True:
                try:self.tx.get_nowait()
                except queue.Empty:break

    def set_speaker_mute(self, muted):
        self.speaker_muted=bool(muted)

    def set_volume(self, percent):
        if not 0<=percent<=100:raise ValueError('音量必须为 0–100')
        self.gain=percent/100

    def switch_device(self, direction, device):
        """Change one running stream; keep old stream if new stream cannot start."""
        if direction not in ('input','output'):raise ValueError('音频方向无效')
        if not isinstance(device,int) or device<0:raise ValueError('请选择实际音频设备')
        with self.media_lock:
            if self.stop_event.is_set() or self.bridge_mode:raise RuntimeError('通话媒体已停止或正在桥接')
            old=getattr(self,direction+'_stream')
            if old is None:raise RuntimeError('通话媒体尚未启动')
            if device==getattr(self,direction+'_device'):return
            factory=self.backend.RawInputStream if direction=='input' else self.backend.RawOutputStream
            callback=self._capture if direction=='input' else self._playback
            new=factory(device=device,samplerate=self.sample_rate,channels=1,dtype='int16',blocksize=self.frame_samples,callback=callback)
            try:
                old.stop()
                new.start()
            except Exception:
                try:new.close()
                finally:old.start()
                raise
            setattr(self,direction+'_stream',new);setattr(self,direction+'_device',device)
            with self.tx_lock:
                self.tx_epoch+=1
                if self.echo:self.echo.reset()
            old.close()

    def switch_pair(self, input_device, output_device):
        """Switch both directions with a silent transition; fail closed on rollback failure."""
        with self.media_lock:
            previous=(self.input_device,self.output_device)
            direction=self.media_direction
            self.set_media_direction('inactive')
            try:
                self.switch_device('input',input_device)
                self.switch_device('output',output_device)
            except Exception:
                try:
                    self.switch_device('input',previous[0]);self.switch_device('output',previous[1])
                except Exception:
                    self._close();raise RuntimeError('音频恢复失败，媒体已停止')
                self.set_media_direction(direction)
                raise
            self.set_media_direction(direction)

    def close(self):
        with self.media_lock:self._close()

    def _close(self):
        self.stop_event.set()
        if self.rtcp:self.rtcp.close();self.rtcp=None
        if self.reserved_rtcp:self.reserved_rtcp.close();self.reserved_rtcp=None
        for stream in (self.input_stream,self.output_stream):
            if stream:
                try:stream.stop()
                except Exception:pass
                try:stream.close()
                except Exception:pass
        if self.tx_thread:self.tx_thread.join(timeout=3)
        self.rtp.sock.close()
        if self.rx_thread:self.rx_thread.join(timeout=2)
        if any(t and t.is_alive() for t in (self.tx_thread,self.rx_thread)):
            raise RuntimeError('RTP 音频线程未能正常退出')
        if self.echo:self.echo.close()
        self.rtp.close()
