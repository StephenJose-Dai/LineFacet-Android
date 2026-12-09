"""Basic unicast, non-multiplexed RTCP for G.711 (RFC 3550).
No SRTCP, RTCP-mux, multicast or bandwidth/session-size adaptation.
"""
from .sip_address import peer_endpoint
import secrets,socket,struct,threading,time


def packet(pt,count,body):
    if len(body)%4:raise ValueError('RTCP body alignment')
    return struct.pack('!BBH',0x80|count,pt,len(body)//4)+body


def ntp(wall):
    value=wall+2208988800;sec=int(value);frac=int((value-sec)*2**32)
    return sec&0xffffffff,frac&0xffffffff


def signed_delta(a,b,bits):
    half=1<<(bits-1);return ((a-b+half)%(half*2))-half


class Quality:
    def __init__(self,ssrc,clock_rate=8000):
        self.clock_rate=clock_rate;self.ssrc=ssrc;self.lock=threading.RLock();self.source=None;self.high=None;self.base=None;self.seen=set();self.received=0
        self.jitter=0.;self.last_arrival=None;self.last_ts=None;self.sent=0;self.octets=0;self.send_ts=0;self.send_at=None
        self.prev_expected=0;self.prev_received=0;self.last_sr=None;self.sent_sr={};self.peer=None
        self.cname=secrets.token_hex(16).encode()+b'@nexuslink'
    def on_send(self,ts,size,at=None):
        with self.lock:
            self.sent+=1;self.octets+=size;self.send_ts=ts;self.send_at=time.monotonic() if at is None else at
    def on_receive(self,m,at=None):
        at=time.monotonic() if at is None else at
        with self.lock:
            if self.source is None:self.source=m['ssrc']
            if self.source!=m['ssrc']:return
            seq=m['sequence'];ext=seq if self.high is None else self.high+signed_delta(seq,self.high&65535,16)
            if self.high is not None and (ext<self.high-2048 or ext>self.high+3000):return
            if ext in self.seen:return
            if self.base is None:self.base=ext
            if ext<self.base:return
            self.high=ext if self.high is None else max(ext,self.high);self.received+=1;self.seen.add(ext)
            if len(self.seen)>4096:self.seen={s for s in self.seen if s>=self.high-2048}
            if self.last_arrival is not None:
                d=abs((at-self.last_arrival)*self.clock_rate-signed_delta(m['timestamp'],self.last_ts,32));self.jitter+=(d-self.jitter)/16
            self.last_arrival=at;self.last_ts=m['timestamp']
    def build(self,wall=None,at=None):
        wall=time.time() if wall is None else wall;at=time.monotonic() if at is None else at
        with self.lock:
            report=b'';rc=int(self.high is not None)
            if rc:
                expected=self.high-self.base+1;lost=expected-self.received;interval=expected-self.prev_expected;lost_interval=interval-(self.received-self.prev_received)
                frac=min(255,max(0,(lost_interval*256)//interval)) if interval>0 else 0
                self.prev_expected=expected;self.prev_received=self.received
                lsr,dlsr=0,0
                if self.last_sr and self.last_sr[0]==self.source:
                    _,lsr,when=self.last_sr;dlsr=min(0xffffffff,max(0,int((at-when)*65536)))
                report=struct.pack('!6I',self.source,(frac<<24)|(max(-8388608,min(8388607,lost))&0xffffff),self.high&0xffffffff,int(self.jitter)&0xffffffff,lsr,dlsr)
            body=struct.pack('!I',self.ssrc)
            if self.sent:
                sec,frac=ntp(wall);middle=((sec&0xffff)<<16)|(frac>>16);self.sent_sr[middle]=at;self.sent_sr={k:v for k,v in self.sent_sr.items() if at-v<120}
                body+=struct.pack('!5I',sec,frac,(self.send_ts+int(max(0,at-self.send_at)*self.clock_rate))&0xffffffff,self.sent&0xffffffff,self.octets&0xffffffff)
            first=packet(200 if self.sent else 201,rc,body+report)
            desc=struct.pack('!I',self.ssrc)+bytes((1,len(self.cname)))+self.cname+b'\0';desc+=bytes((-len(desc))%4)
            return first+packet(202,1,desc)
    def ingest(self,data,at=None):
        at=time.monotonic() if at is None else at
        updates=[];offset=0
        # Parse whole datagram before updating state.
        while offset<len(data):
            if len(data)-offset<4:raise ValueError('RTCP header truncated')
            v,pt,n=struct.unpack_from('!BBH',data,offset);end=offset+4*(n+1)
            if v>>6!=2 or end>len(data):raise ValueError('RTCP length/version')
            if offset==0 and pt not in (200,201):raise ValueError('RTCP compound must start with SR/RR')
            body=data[offset+4:end]
            if v&32:
                if end!=len(data) or not body or not 1<=body[-1]<=len(body):raise ValueError('RTCP padding')
                body=body[:-body[-1]]
            rc=v&31
            if pt in (200,201):
                start=24 if pt==200 else 4
                if len(body)<start+24*rc:raise ValueError('RTCP report truncated')
                sender=struct.unpack_from('!I',body)[0]
                if pt==200:
                    sec,frac=struct.unpack_from('!II',body,4);updates.append(('sr',sender,((sec&65535)<<16)|(frac>>16)))
                for pos in range(start,start+24*rc,24):
                    target,loss,seq,jitter,lsr,dlsr=struct.unpack_from('!6I',body,pos)
                    if target==self.ssrc:updates.append(('rr',sender,loss,jitter,lsr,dlsr))
            offset=end
        if not offset:raise ValueError('empty RTCP')
        with self.lock:
            for u in updates:
                if self.source is not None and u[1]!=self.source:continue
                if u[0]=='sr':self.last_sr=(u[1],u[2],at)
                else:
                    _,sender,loss,jitter,lsr,dlsr=u;sent_at=self.sent_sr.get(lsr);rtt=None if sent_at is None else (at-sent_at-dlsr/65536)*1000
                    self.peer={'loss_percent':(loss>>24)*100/256,'lost_total':signed_delta(loss&0xffffff,0,24),'jitter_ms':jitter*1000/self.clock_rate,'rtt_ms':rtt if rtt is not None and rtt>=0 else None,'received_at':at}
    def snapshot(self):
        with self.lock:
            expected=0 if self.high is None else self.high-self.base+1
            return {'sent':self.sent,'received':self.received,'lost':max(0,expected-self.received),'jitter_ms':self.jitter*1000/self.clock_rate if self.received else None,'peer':dict(self.peer) if self.peer else None}


class RtcpSession:
    def __init__(self,quality,local_port,remote,interval=5.,secure=None,sock=None):
        self.secure=secure;self.quality=quality;self.remote=remote;self.interval=interval;self.error='';self.stop=threading.Event()
        self.sock=sock or socket.socket(socket.AF_INET6 if ":" in remote[0] else socket.AF_INET,socket.SOCK_DGRAM)
        try:
            if not self.sock.getsockname()[1]:self.sock.bind(('::' if ':' in remote[0] else '',local_port))
            elif self.sock.getsockname()[1]!=local_port:raise ValueError("预留 RTCP 端口不匹配")
            self.sock.settimeout(.2)
            if hasattr(self.sock,"prepare_peer"):self.sock.prepare_peer(self.remote)
        except Exception:self.sock.close();raise
        self.thread=threading.Thread(target=self._run,daemon=True);self.thread.start()
    @property
    def port(self):return self.sock.getsockname()[1]
    def _run(self):
        next_send=time.monotonic()
        while not self.stop.is_set():
            if time.monotonic()>=next_send:
                try:
                    data=self.quality.build()
                    if self.secure:data=self.secure.protect(data,rtcp=True)
                    self.sock.sendto(data,self.remote)
                except (OSError,ValueError,RuntimeError) as exc:self.error=str(exc)
                next_send=time.monotonic()+self.interval
            try:
                data,addr=self.sock.recvfrom(8192)
                if peer_endpoint(addr)==self.remote:self.quality.ingest(self.secure.unprotect(data,rtcp=True) if self.secure else data)
            except socket.timeout:pass
            except ValueError:pass
            except OSError:
                if not self.stop.is_set():self.error='RTCP socket disconnected'
                break
    def close(self):
        self.stop.set();self.sock.close();self.thread.join(1)
