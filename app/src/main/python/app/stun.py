"""RFC 8489 IPv4 binding discovery on the actual media sockets.
This is not ICE: endpoint-dependent NATs and relaying need ICE/TURN.
"""
import ipaddress
import secrets
import socket
import struct
import time

COOKIE = 0x2112A442


def parse_response(data, transaction):
    if len(data) < 20:
        raise ValueError('STUN 响应过短')
    kind, size, cookie, tx = struct.unpack_from('!HHI12s', data)
    if kind != 0x0101 or cookie != COOKIE or tx != transaction or size % 4 or size != len(data)-20:
        raise ValueError('STUN 响应事务或长度无效')
    found = []
    pos = 20
    while pos < len(data):
        if pos+4 > len(data): raise ValueError('STUN 属性头截断')
        attr, n = struct.unpack_from('!HH', data, pos)
        start = pos+4
        pos = start+((n+3)//4)*4
        if pos > len(data): raise ValueError('STUN 属性截断')
        if attr == 0x0020:
            if n != 8 or data[start:start+2] != b'\x00\x01': raise ValueError('STUN 仅支持 IPv4')
            port, address = struct.unpack_from('!HI', data, start+2)
            ip = ipaddress.IPv4Address(address ^ COOKIE)
            port ^= COOKIE >> 16
            if not port or ip.is_unspecified or ip.is_multicast or ip.is_loopback or ip.is_link_local or int(ip)==0xffffffff:
                raise ValueError('STUN 映射地址无效')
            found.append((str(ip),port))
    if len(found) != 1: raise ValueError('STUN 缺少唯一 XOR-MAPPED-ADDRESS')
    return found[0]


def discover(sock, host, port=3478, timeout=3):
    if not host or not 1 <= int(port) <= 65535: raise ValueError('STUN 服务地址无效')
    peer = socket.getaddrinfo(host, int(port), socket.AF_INET, socket.SOCK_DGRAM)[0][4]
    tx = secrets.token_bytes(12)
    packet = struct.pack('!HHI12s', 1, 0, COOKIE, tx)
    previous = sock.gettimeout()
    deadline = time.monotonic()+timeout
    try:
        for wait in (.25,.5,1,1.5):
            if time.monotonic()>=deadline: break
            sock.sendto(packet, peer)
            until = min(deadline,time.monotonic()+wait)
            while time.monotonic()<until:
                sock.settimeout(max(.001,until-time.monotonic()))
                try: data, source = sock.recvfrom(4096)
                except socket.timeout: break
                if source != peer or len(data)<20 or data[8:20]!=tx: continue
                return parse_response(data,tx)
        raise TimeoutError('STUN 查询超时；请检查服务器或改用手工映射')
    finally: sock.settimeout(previous)


class MediaReservation:
    """Own two adjacent sockets until ownership is transferred to RTP/RTCP."""
    def __init__(self, port, *, family=socket.AF_INET):
        if not 1 <= int(port) <= 65534: raise ValueError('RTP 本地端口无效')
        if family not in (socket.AF_INET,socket.AF_INET6):raise ValueError('Unsupported media address family')
        self.family=family;self.rtp = self.rtcp = None
        bind_address=('',int(port)) if family==socket.AF_INET else ('::',int(port),0,0)
        rtcp_address=('',int(port)+1) if family==socket.AF_INET else ('::',int(port)+1,0,0)
        try:
            self.rtp = socket.socket(family,socket.SOCK_DGRAM)
            if family==socket.AF_INET6:self.rtp.setsockopt(socket.IPPROTO_IPV6,socket.IPV6_V6ONLY,1)
            self.rtp.bind(bind_address)
            self.rtcp = socket.socket(family,socket.SOCK_DGRAM)
            if family==socket.AF_INET6:self.rtcp.setsockopt(socket.IPPROTO_IPV6,socket.IPV6_V6ONLY,1)
            self.rtcp.bind(rtcp_address)
        except BaseException:
            self.close();raise
    def mappings(self, host, port=3478):
        if self.family!=socket.AF_INET:raise ValueError('当前 STUN 地址发现仅支持 IPv4；IPv6 请使用 ICE 或显式静态映射')
        a = discover(self.rtp,host,port);b = discover(self.rtcp,host,port)
        if a==b:
            raise ValueError('STUN 媒体映射地址及端口冲突；需 ICE/TURN')
        return a,b
    def mapping(self, host, port=3478):
        # Legacy public helper: callers expecting only RTP cannot advertise explicit RTCP.
        a,b=self.mappings(host,port)
        if b[0]!=a[0] or b[1]!=a[1]+1:raise ValueError('此调用方不支持非相邻 RTCP 映射')
        return a
    def take(self):
        if self.rtp is None or self.rtcp is None:raise RuntimeError('媒体端口已转交')
        pair=(self.rtp,self.rtcp);self.rtp=self.rtcp=None;return pair
    def close(self):
        for attr in ('rtp','rtcp'):
            sock=getattr(self,attr,None)
            if sock is not None: sock.close();setattr(self,attr,None)
