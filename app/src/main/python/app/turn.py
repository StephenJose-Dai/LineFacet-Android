"""Opt-in IPv4 TURN/UDP relay transport for legacy SIP SDP.
Uses long-term credentials (MD5 key, HMAC-SHA1 MESSAGE-INTEGRITY), separate
RTP/RTCP allocations and Send/Data indications. Not ICE or TURN/TLS.
"""
import hashlib
import hmac
import ipaddress
import queue
import secrets
import socket
import struct
import threading
import time
from .stun import COOKIE, MediaReservation

ALLOCATE, REFRESH, PERMISSION = 0x003, 0x004, 0x008
USERNAME, INTEGRITY, ERROR, REALM, NONCE = 6, 8, 9, 0x14, 0x15
RELAY, LIFETIME, PEER, DATA, TRANSPORT = 0x16, 0x0d, 0x12, 0x13, 0x19
SEND, INDICATION = 0x0016, 0x0017

def attr(kind, data):
    return struct.pack('!HH',kind,len(data))+data+bytes(-len(data)%4)

def header(kind, tx, length):
    return struct.pack('!HHI12s',kind,length,COOKIE,tx)

def packet(kind, tx, attrs, key=None):
    body=b''.join(attr(k,v) for k,v in attrs)
    if key is not None:
        prefix=header(kind,tx,len(body)+24)+body
        return prefix+attr(INTEGRITY,hmac.digest(key,prefix,'sha1'))
    return header(kind,tx,len(body))+body

def parse(raw):
    if len(raw)<20:raise ValueError('TURN header truncated')
    kind,size,cookie,tx=struct.unpack_from('!HHI12s',raw)
    if kind&0xc000 or cookie!=COOKIE or size%4 or size!=len(raw)-20:raise ValueError('Invalid TURN packet')
    values={}; positions={}; pos=20
    while pos<len(raw):
        if pos+4>len(raw):raise ValueError('TURN attribute truncated')
        k,n=struct.unpack_from('!HH',raw,pos); end=pos+4+n; padded=end+(-n%4)
        if padded>len(raw) or k in values:raise ValueError('Invalid or duplicate TURN attribute')
        values[k]=raw[pos+4:end];positions[k]=pos;pos=padded
    return kind,tx,values,positions

def authenticated(raw,key,positions,values):
    pos=positions.get(INTEGRITY)
    if pos is None or len(values[INTEGRITY])!=20:return False
    # No unauthenticated attributes other than FINGERPRINT after integrity.
    if any(p>pos and k!=0x8028 for k,p in positions.items()):return False
    prefix=raw[:2]+struct.pack('!H',pos+24-20)+raw[4:pos]
    return hmac.compare_digest(hmac.digest(key,prefix,'sha1'),values[INTEGRITY])

def encode_address(addr):
    ip,port=addr;ip=ipaddress.IPv4Address(ip)
    if ip.is_unspecified or ip.is_multicast or int(ip)==0xffffffff or not 1<=int(port)<=65535:raise ValueError('Invalid TURN address')
    return struct.pack('!BBHI',0,1,int(port)^(COOKIE>>16),int(ip)^COOKIE)

def decode_address(data):
    if len(data)!=8 or data[:2]!=b'\0\1':raise ValueError('TURN requires IPv4')
    port,ip=struct.unpack_from('!HI',data,2);addr=(str(ipaddress.IPv4Address(ip^COOKIE)),port^(COOKIE>>16));encode_address(addr);return addr

class RelaySocket:
    """Own a bound UDP socket, with a single reader demultiplexing replies/data."""
    def __init__(self,sock,host,port,user,password,timeout=3):
        if not host or not user or not password or not 1<=int(port)<=65535:raise ValueError('TURN credentials/server required')
        self.sock=sock;self.server=socket.getaddrinfo(host,int(port),socket.AF_INET,socket.SOCK_DGRAM)[0][4]
        self.user=user.encode('utf8');self.password=password.encode('utf8');self.timeout=timeout;self.read_timeout=.2
        self.realm=self.nonce=self.key=None;self.closed=threading.Event();self.lock=threading.RLock();self.pending={};self.media=queue.Queue(64);self.permissions={};self.refresh_at=0;self.error=None
        self.sock.settimeout(.15);self.reader=threading.Thread(target=self._read,daemon=True);self.reader.start();self.maintainer=None
        try:
            result=self._request(ALLOCATE,[(TRANSPORT,b'\x11\0\0\0'),(LIFETIME,struct.pack('!I',600))]);self.relay=decode_address(result[RELAY]);self._set_lifetime(result)
            self.maintainer=threading.Thread(target=self._maintain,daemon=True);self.maintainer.start()
        except BaseException:self._shutdown();raise
    def getsockname(self):return self.sock.getsockname()
    def settimeout(self,value):self.read_timeout=value
    def _read(self):
        while not self.closed.is_set():
            try:raw,source=self.sock.recvfrom(65535)
            except socket.timeout:continue
            except OSError:break
            if source!=self.server:continue
            try:kind,tx,values,positions=parse(raw)
            except ValueError:continue
            if kind==INDICATION:
                try:peer=decode_address(values[PEER]);data=values[DATA]
                except (ValueError,KeyError):continue
                if self.permissions.get(peer[0],0)+180<=time.monotonic():continue
                if peer[0] not in self.permissions:continue
                try:self.media.put_nowait((data,peer))
                except queue.Full:pass
            else:
                waiter=self.pending.get(tx)
                if waiter:
                    try:waiter.put_nowait((raw,kind,values,positions))
                    except queue.Full:pass
    def _exchange(self,kind,attrs):
        tx=secrets.token_bytes(12);waiter=queue.Queue(8);self.pending[tx]=waiter
        key=self.key
        if key is not None:attrs=attrs+[(USERNAME,self.user),(REALM,self.realm),(NONCE,self.nonce)]
        raw=packet(kind,tx,attrs,key);deadline=time.monotonic()+self.timeout
        try:
            for interval in (.25,.5,1,2):
                if self.closed.is_set():raise OSError('TURN closed')
                self.sock.sendto(raw,self.server);until=min(deadline,time.monotonic()+interval)
                while time.monotonic()<until:
                    try:reply,typ,values,positions=waiter.get(timeout=max(.001,until-time.monotonic()))
                    except queue.Empty:break
                    if typ not in (kind|0x100,kind|0x110):continue
                    error=values.get(ERROR,b'');code=error[2]*100+error[3] if len(error)>=4 else 0
                    if key is not None and not authenticated(reply,key,positions,values):continue
                    if typ==kind|0x100:
                        if key is None:raise ValueError('Unauthenticated TURN success')
                        return values,0
                    if not code:raise ValueError("Malformed TURN error response")
                    return values,code
                if time.monotonic()>=deadline:break
            raise TimeoutError('TURN transaction timed out')
        finally:self.pending.pop(tx,None)
    def _request(self,kind,attrs):
        with self.lock:
            for _ in range(3):
                values,code=self._exchange(kind,attrs)
                if not code:return values
                if code in (401,438) and (self.key is None or code==438):
                    realm,nonce=values.get(REALM),values.get(NONCE)
                    if not realm or not nonce or len(realm)>763 or len(nonce)>763:raise ValueError('Invalid TURN authentication challenge')
                    if self.realm is not None and realm!=self.realm:raise ValueError('TURN realm changed')
                    self.realm,self.nonce=realm,nonce;self.key=hashlib.md5(self.user+b':'+realm+b':'+self.password).digest();continue
                raise OSError(f'TURN request rejected ({code})')
            raise OSError('TURN authentication failed')
    def _set_lifetime(self,values):
        lifetime=struct.unpack('!I',values[LIFETIME])[0]
        if lifetime<10:raise ValueError('TURN allocation lifetime too short')
        self.refresh_at=time.monotonic()+min(300,lifetime/2)
    def prepare_peer(self,peer):
        ip=peer[0]
        with self.lock:
            if self.closed.is_set() or self.error:raise OSError('TURN relay unavailable')
            if self.permissions.get(ip,0)>time.monotonic():return
            self._request(PERMISSION,[(PEER,encode_address(peer))]);self.permissions[ip]=time.monotonic()+120
    def _maintain(self):
        while not self.closed.wait(1):
            try:
                with self.lock:
                    if self.closed.is_set():return
                    if time.monotonic()>=self.refresh_at:self._set_lifetime(self._request(REFRESH,[(LIFETIME,struct.pack('!I',600))]))
                    for ip,expiry in list(self.permissions.items()):
                        if expiry<=time.monotonic():self.prepare_peer((ip,9))
            except Exception as exc:self.error=str(exc);return
    def sendto(self,data,peer):
        if len(data)>60000:raise ValueError('TURN media packet too large')
        self.prepare_peer(peer);raw=packet(SEND,secrets.token_bytes(12),[(PEER,encode_address(peer)),(DATA,data)]);self.sock.sendto(raw,self.server);return len(data)
    def recvfrom(self,size):
        if self.closed.is_set() or self.error:raise OSError('TURN relay unavailable')
        try:data,peer=self.media.get(timeout=self.read_timeout)
        except queue.Empty:raise socket.timeout() from None
        return data[:size],peer
    def _shutdown(self):
        self.closed.set();self.sock.close();self.reader.join(.4)
        if self.maintainer:self.maintainer.join(.4)
    def close(self):
        if self.closed.is_set():return
        # Best effort bounded deallocation, never block UI for an unavailable server.
        try:
            if self.lock.acquire(timeout=.1):
                try:
                    if self.key:self.sock.sendto(packet(REFRESH,secrets.token_bytes(12),[(LIFETIME,b'\0'*4),(USERNAME,self.user),(REALM,self.realm),(NONCE,self.nonce)],self.key),self.server)
                finally:self.lock.release()
        except OSError:pass
        finally:self._shutdown()

class TurnReservation(MediaReservation):
    def __init__(self,port,host,server_port,user,password):
        super().__init__(port)
        try:
            self.rtp=RelaySocket(self.rtp,host,server_port,user,password)
            self.rtcp=RelaySocket(self.rtcp,host,server_port,user,password)
            if self.rtp.relay==self.rtcp.relay:raise ValueError('TURN relay address conflict')
        except BaseException:self.close();raise
    def relay_mappings(self):return self.rtp.relay,self.rtcp.relay
