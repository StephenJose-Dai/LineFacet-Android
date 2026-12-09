"""Opt-in, G.711 RTP relay for registered extensions and opt-in fixed trunks.
Supports negotiated G.711 and RFC 4733 short DTMF pass-through.
Optional SDES SRTP/SRTCP termination for explicitly authorized TLS routes.
No ICE, NAT guessing, video or transcoding. Pre-answer pool failover rotates the destination leg.
Media endpoint IP must equal the signalling peer or an explicit fixed-trunk allowlist.
"""
import ipaddress
import re
import select
import socket
import struct
import threading
from .sip import parse_sdp_audio, parse_rtp, mulaw_to_linear, alaw_to_linear
from .recorder import CallRecorder
from .core import now


def audio_description(body, peer_ip, *, telephone_events=False, allow_direction=False, media_ips=(), offer_filter=False, secure=False, address_family=4):
    text=body.decode('utf-8','strict')
    lines=[x.strip() for x in text.splitlines()]
    if len([x for x in lines if x.startswith('m=')])!=1 or not any(x.startswith('m=audio ') for x in lines):raise ValueError('single audio stream required')
    if any(x.startswith(('a=ice-','a=candidate:','a=fingerprint:','a=setup:','a=rtcp-mux','a=group:','a=key-mgmt:','k=')) for x in lines):raise ValueError('unsupported media attributes')
    if not secure and any(x.startswith('a=crypto:') for x in lines):raise ValueError('unexpected SDES key')
    if secure and sum(x.startswith('a=crypto:') for x in lines)!=1:raise ValueError('single SDES key required')
    d=parse_sdp_audio(text,(0,8),allow_direction=allow_direction,secure=secure)
    if telephone_events:
        from .rtp_dtmf import negotiate
        d['event_payload'],d['events']=negotiate(d,'\n'.join(lines))
    allowed=set(d['negotiated_payloads'])
    if d.get('event_payload') is not None:allowed.add(d['event_payload'])
    authorized={str(ipaddress.ip_address(x)) for x in (peer_ip,*media_ips)}
    if (not offer_filter and set(d['payloads'])-allowed) or (set(d['payloads']) & {0,8})-set(d['negotiated_payloads']) or not d['rtcp_port'] or any(d[k] not in authorized or ipaddress.ip_address(d[k]).version!=address_family or getattr(ipaddress.ip_address(d[k]),'ipv4_mapped',None) or getattr(ipaddress.ip_address(d[k]),'scope_id',None) for k in ('host','rtcp_host')):raise ValueError('G.711 media must match an authorized address and family')
    return d


def rewrite(body, host, rtp, rtcp, *, payloads=None, event_payload=None, events=(), secure_key=None):
    lines=[];family='IP'+str(ipaddress.ip_address(host).version)
    for raw in body.decode('utf-8').splitlines():
        line=raw.strip()
        if line.startswith('c='):line='c=IN '+family+' '+host
        elif line.startswith('o=') and len(line.split())==6:
            fields=line.split();line=' '.join(fields[:4]+[family,host])
        elif line.startswith('m=audio '):
            fields=line.split();fields[1]=str(rtp)
            if payloads is not None:fields=fields[:3]+[p for p in fields[3:] if int(p) in payloads]
            line=' '.join(fields)
        elif line.startswith(('a=rtcp:','a=crypto:')):continue
        elif event_payload is not None and re.match(r'^a=fmtp:'+str(event_payload)+r'(?:[ \t]|$)',line):continue
        elif payloads is not None:
            match=re.match(r'^a=(?:rtpmap|fmtp|rtcp-fb):(\d+)(?:[ \t]|$)',line)
            if match and int(match.group(1)) not in payloads:continue
        lines.append(line)
    if event_payload is not None:lines.append(f'a=fmtp:{event_payload} '+','.join(map(str,events)))
    if secure_key is not None:
        from .secure_media import crypto_line
        lines.append(crypto_line(secure_key).strip())
    lines.append(f'a=rtcp:{rtcp} IN {family} {host}')
    return ('\r\n'.join(lines)+'\r\n').encode()


class Relay:
    address_versions=(4,6)
    def __init__(self, archive, ident, bind, advertise, offer, source_ip, *, source_media_ips=(), answer_media_ips=(), secure=False, destination_transport=None):
        self.archive=archive;self.ident=ident;self.secure=bool(secure);self.crypto={};self.keys={};self.host=str(ipaddress.ip_address(advertise));self.bind=bind
        addr=ipaddress.ip_address(self.host)
        if addr.version not in self.address_versions or addr.is_unspecified or addr.is_multicast or addr.is_link_local or getattr(addr,'scope_id',None) or getattr(addr,'ipv4_mapped',None):raise ValueError('invalid relay address')
        self.destination_transport=self.validate_transport(destination_transport or (bind,self.host))
        if getattr(self,"ice",False) and self.destination_transport != (bind,self.host):raise ValueError("mixed ICE relay unsupported")
        self.a=self.parse_description(offer,source_ip,media_ips=source_media_ips,offer_filter=True);self.answer_media_ips=tuple(answer_media_ips);self.b=None;self.sockets={};self.retired_sockets=[];self.retired_keys=set();self.lock=threading.Lock();self.stop=threading.Event();self.stats={'uplink':0,'downlink':0,'forward_errors':0,'sequence_gaps':0,'duplicates_or_reordered':0,'event_packets':0,'invalid_event_packets':0,'ssrc_changes':0};self.last={};self.audio_ssrc={};self.rec=CallRecorder(archive.store.root/'recordings',key=archive.store.key)
        self.line='SIP-SERVER:'+ident;self.folder=None;self.thread=None
        try:
            if self.secure:
                from .secure_media import Pair,new_key
                self.keys={side:new_key() for side in ('a','b')}
                if len({*self.keys.values(),self.a['remote_key']})!=3:raise ValueError('SRTP key collision')
                self.crypto['a']=Pair(self.keys['a'],self.a['remote_key'])
                self.stats['srtp_auth_errors']=0
            self.open_transport(offer)
            row=archive.store.get('sip_communication',ident)
            self.folder=self.rec.start_pcm(self.line,{'id':ident,'number':row['destination'],'direction':row.get('direction','呼出'),'media_source':'SIP server relayed G.711 SRTP' if self.secure else 'SIP server relayed G.711 RTP'},8000)
            archive.store.put('recordings',{'call_id':ident,'line':self.line,'directory':str(self.folder),'started':now(),'status':'录音中'},ident)
            archive.change(ident,recording='recording',recording_id=ident,media_mode='lan_g711_srtp_relay' if self.secure else 'lan_g711_relay')
            self.thread=threading.Thread(target=self.run,daemon=True);self.thread.start()
        except BaseException:
            self.close();raise

    def parse_description(self, body, peer_ip, *, media_ips=(), offer_filter=False):
        return audio_description(body,peer_ip,telephone_events=True,media_ips=media_ips,offer_filter=offer_filter,secure=self.secure,address_family=ipaddress.ip_address(self.host).version)

    @staticmethod
    def validate_transport(transport):
        bind,host=map(ipaddress.ip_address,transport)
        if bind.version!=host.version or host.is_unspecified or host.is_multicast or host.is_link_local or getattr(host,'scope_id',None) or getattr(host,'ipv4_mapped',None):raise ValueError('invalid relay transport')
        return str(bind),str(host)

    def new_socket(self, side='a', transport=None):
        bind,host=transport or (self.destination_transport if side=='b' else (self.bind,self.host))
        family=socket.AF_INET6 if ipaddress.ip_address(host).version==6 else socket.AF_INET
        sock=socket.socket(family,socket.SOCK_DGRAM)
        try:
            if family==socket.AF_INET6:sock.setsockopt(socket.IPPROTO_IPV6,socket.IPV6_V6ONLY,1)
            sock.bind((bind,0));sock.setblocking(False);return sock
        except BaseException:
            sock.close();raise

    def open_transport(self, offer):
        for side in ('a','b'):
            for mode in ('rtp','rtcp'):
                self.sockets[side,mode]=self.new_socket(side)

    def packets(self):
        with self.lock:lookup={sock:key for key,sock in self.sockets.items()}
        ready,_,_=select.select(list(lookup),[],[],.1)
        for sock in ready:
            try:packet,source=sock.recvfrom(4096)
            except OSError:continue
            yield lookup[sock],sock,packet,source

    def rotate_destination(self, media_ips=(), destination_transport=None):
        """Before any answer, isolate the next pool leg with new ports and key.

        Retain old sockets until close so their port numbers cannot be recycled
        into this call. The source leg and its recording stay unchanged.
        """
        with self.lock:
            if self.b is not None or any(self.stats.get(k) for k in ('recording_failure','transport_failure','unsupported_answer','ice_failure')) or self.stop.is_set() or len(self.retired_sockets)>=62:
                raise ValueError('destination rotation unavailable')
            transport=self.validate_transport(destination_transport or self.destination_transport)
            fresh={}
            try:
                for mode in ('rtp','rtcp'):
                    fresh[mode]=self.new_socket("b",transport)
                if self.secure:
                    from .secure_media import new_key
                    key=new_key()
                    if key in (*self.keys.values(),self.a['remote_key'],*self.retired_keys):raise ValueError('SRTP key collision')
                    if 'b' in self.crypto:raise ValueError('destination already negotiated')
            except Exception:
                for sock in fresh.values():sock.close()
                raise
            for mode,sock in fresh.items():
                self.retired_sockets.append(self.sockets['b',mode]);self.sockets['b',mode]=sock
            if self.secure:
                self.retired_keys.add(self.keys['b']);self.keys['b']=key
            self.destination_transport=transport
            self.answer_media_ips=tuple(media_ips)
            self.stats['pool_rotations']=self.stats.get('pool_rotations',0)+1

    def recording_healthy(self):
        return self.rec.healthy(self.line,self.ident)

    def block_recording_failure(self):
        self.stats['recording_failure']=True
        try:self.archive.change(self.ident,recording='incomplete',media_mode='relay_media_blocked',media_warning='recording_write_failed')
        except Exception:pass

    def block_transport_failure(self):
        self.stats['transport_failure']=True
        try:self.archive.change(self.ident,recording='incomplete',media_mode='relay_media_blocked',media_warning='media_transport_failed')
        except Exception:pass

    def description(self,body,side):
        payloads=None
        if side=='b':
            payloads=set(self.a['negotiated_payloads'])
            if self.a.get('event_payload') is not None:payloads.add(self.a['event_payload'])
        d=self.a if side=='b' else self.b
        return rewrite(body,self.destination_transport[1] if side=="b" else self.host,self.sockets[side,'rtp'].getsockname()[1],self.sockets[side,'rtcp'].getsockname()[1],payloads=payloads,event_payload=d.get('event_payload'),events=d.get('events',()),secure_key=self.keys.get(side))

    def rejected_answer(self):
        """An all-disabled SDP answer, with no peer address or key material."""
        pt=self.a['negotiated_payloads'][0];proto='RTP/SAVP' if self.secure else 'RTP/AVP'
        family='IP'+str(ipaddress.ip_address(self.host).version);null='::' if family=='IP6' else '0.0.0.0'
        return (f'v=0\r\no=- 0 0 IN {family} {self.host}\r\ns=-\r\nc=IN {family} {null}\r\nt=0 0\r\nm=audio 0 {proto} {pt}\r\na=inactive\r\n').encode()

    def answer(self,body,peer_ip):
        if any(self.stats.get(k) for k in ('transport_failure','unsupported_answer','ice_failure')) or self.stop.is_set():raise ValueError('relay already blocked')
        if self.stats.get('recording_failure') or not self.recording_healthy():
            self.block_recording_failure();raise ValueError('recording unavailable')
        family=ipaddress.ip_address(self.destination_transport[1]).version
        if family==ipaddress.ip_address(self.host).version:
            b=self.parse_description(body,peer_ip,media_ips=self.answer_media_ips)
        else:
            b=audio_description(body,peer_ip,telephone_events=True,media_ips=self.answer_media_ips,secure=self.secure,address_family=family)
        if not set(b['negotiated_payloads'])<=set(self.a['negotiated_payloads']):raise ValueError('unoffered codec')
        if b.get('event_payload') is not None and (b['event_payload']!=self.a.get('event_payload') or not set(b['events'])<=set(self.a['events'])):raise ValueError('unoffered telephone-event')
        with self.lock:
            if self.secure:
                from .secure_media import Pair
                key=b['remote_key']
                if key in (*self.keys.values(),self.a['remote_key'],*self.retired_keys):raise ValueError('SRTP key collision')
                if 'b' not in self.crypto:
                    self.crypto['b']=Pair(self.keys['b'],key);self.answer_key=key
                elif key!=self.answer_key:raise ValueError('SRTP rekey unsupported')
            self.b=b
        return self.description(body,'a')

    def run(self):
        try:self.run_media()
        except Exception:
            if not self.stop.is_set():self.block_transport_failure()

    def run_media(self):
        while not self.stop.is_set():
            if any(self.stats.get(k) for k in ('transport_failure','unsupported_answer','ice_failure')):break
            if not self.recording_healthy():
                if not self.stop.is_set():self.block_recording_failure()
                break
            batch=list(self.packets())
            for (side,mode),sock,packet,source in batch:
                other='b' if side=='a' else 'a'
                with self.lock:
                    if self.sockets.get((side,mode)) is not sock:continue
                    a,b=self.a,self.b
                    src=a if side=='a' else b;dst=b if side=='a' else a
                if not src or not dst:continue
                field='port' if mode=='rtp' else 'rtcp_port'
                hostfield='host' if mode=='rtp' else 'rtcp_host'
                if len(source)>2 and source[3]:continue
                if (str(ipaddress.ip_address(source[0])),source[1])!=(src[hostfield],src[field]):continue
                if self.secure:
                    try:packet=self.crypto[side].unprotect(packet,rtcp=mode=='rtcp')
                    except (ValueError,RuntimeError):self.stats['srtp_auth_errors']+=1;continue
                track='uplink' if side=='a' else 'downlink'
                event=False
                if mode=='rtp':
                    event_pt=b.get('event_payload')
                    try:p=parse_rtp(packet,tuple(b['negotiated_payloads']),event_payload=event_pt)
                    except ValueError:continue
                    event=p['payload_type']==event_pt
                    # RTP sequence numbers belong to an SSRC, not a direction.
                    # DTMF may use its own SSRC; cap source state per leg.
                    source_key=(track,p['ssrc'])
                    if source_key not in self.last and sum(k[0]==track for k in self.last)>=8:continue
                    if not event:
                        previous=self.audio_ssrc.get(track)
                        if previous is not None and previous!=p['ssrc']:self.stats['ssrc_changes']+=1
                        self.audio_ssrc[track]=p['ssrc']
                    seq=p['sequence'];last=self.last.get(source_key)
                    if last is not None:
                        delta=(seq-last)&65535
                        if delta==0 or delta>32768:self.stats['duplicates_or_reordered']+=1;continue
                        if delta>1:self.stats['sequence_gaps']+=delta-1
                    self.last[source_key]=seq
                    if event:
                        payload=p['payload']
                        if len(payload)!=4 or payload[0] not in b['events'] or payload[1]&0x40 or not int.from_bytes(payload[2:4],'big'):
                            self.stats['invalid_event_packets']+=1;continue
                if self.stop.is_set() or any(self.stats.get(k) for k in ('transport_failure','unsupported_answer','ice_failure')):return
                if not self.recording_healthy():
                    self.block_recording_failure();return
                try:
                    wire=self.crypto[other].protect(packet,rtcp=mode=='rtcp') if self.secure else packet
                    self.sockets[other,mode].sendto(wire,(dst[hostfield],dst[field]))
                except (ValueError,RuntimeError):self.stats['srtp_auth_errors']+=1;continue
                except OSError:self.stats['forward_errors']+=1;continue
                if mode=='rtp':
                    if event:
                        self.stats['event_packets']+=1;continue
                    decode=mulaw_to_linear if p['payload_type']==0 else alaw_to_linear
                    pcm=struct.pack('<'+'h'*len(p['payload']),*(decode(v) for v in p['payload']))
                    self.rec.push_pcm(self.line,self.ident,track,pcm);self.stats[track]+=len(pcm)

    def close(self):
        if self.stop.is_set():return
        self.stop.set()
        if self.thread:self.thread.join(2)
        for sock in (*self.sockets.values(),*self.retired_sockets):sock.close()
        self.retired_sockets.clear();self.retired_keys.clear()
        for pair in self.crypto.values():pair.close()
        self.crypto.clear();self.keys.clear()
        if self.secure:
            self.a.pop('remote_key',None)
            if self.b:self.b.pop('remote_key',None)
            self.answer_key=None
        if self.folder:
            try:
                self.rec.stop(self.line);detail=self.rec.last_stats
                complete=bool(self.stats['uplink'] and self.stats['downlink'] and not any(self.stats[k] for k in ('sequence_gaps','forward_errors','duplicates_or_reordered','ssrc_changes')) and not self.stats.get('recording_failure') and not self.stats.get('transport_failure') and not self.stats.get('unsupported_answer') and not self.stats.get('ice_failure') and not self.stats.get('ice_queue_drops') and not self.stats.get('srtp_auth_errors') and all(detail.get(k,{}).get('encrypted_blocks',0)>0 and not detail.get(k,{}).get('dropped_blocks',0) for k in ('uplink','downlink')) and not any(detail.get('complete',{}).get('dropped_blocks',{}).values()) and detail.get('complete',{}).get('encrypted_blocks',0)>0)
                status='录音完成' if complete else '录音不完整'
                self.archive.store.put('recordings',{'call_id':self.ident,'line':self.line,'directory':str(self.folder),'ended':now(),'status':status,'stats':detail,'relay_stats':self.stats},self.ident)
                self.archive.change(self.ident,recording='complete' if complete else 'incomplete',relay_stats=self.stats)
            except Exception:
                self.archive.store.put('recordings',{'call_id':self.ident,'line':self.line,'directory':str(self.folder),'ended':now(),'status':'录音不完整','relay_stats':self.stats},self.ident)
                self.archive.change(self.ident,recording='incomplete',relay_stats=self.stats)
