"""Opt-in, host-candidate IPv4/IPv6 ICE recording relay, with two independent ICE legs.

No direct fallback, trickle, TURN, DTLS, re-INVITE or ICE restart. Only authorized
candidate addresses may be contacted. Uses libnice and, when authorized over
dual TLS signaling, the existing SDES SRTP/SRTCP termination in Relay.
"""
import ipaddress
import queue
import socket
import time
from .ice import IceReservation, audio_ice, api, I, P, U
from .sip_media_relay import Relay, audio_description, rewrite
from .secure_media import new_key


def strip_ice(body):
    return ('\r\n'.join(x for x in body.decode('utf-8','strict').splitlines()
                         if not x.strip().lower().startswith(('a=ice-', 'a=candidate:', 'a=end-of-candidates')))+'\r\n').encode()


def ice_description(body, peer_ip, *, media_ips=(), offer_filter=False, secure=False, address_family=4):
    text=body.decode('utf-8','strict')
    if any(x.strip().lower().startswith(('a=remote-candidates:', 'a=ice-pacing:')) for x in text.splitlines()):
        raise ValueError('Unsupported ICE candidate extensions')
    credentials=audio_ice(text)
    d=audio_description(strip_ice(body),peer_ip,telephone_events=True,media_ips=media_ips,offer_filter=offer_filter,secure=secure,address_family=address_family)
    allowed={str(ipaddress.ip_address(x)) for x in (peer_ip,*media_ips)}
    for line in credentials[2]:
        fields=line[12:].split()
        addr=ipaddress.ip_address(fields[4])
        if fields[7].lower()!='host' or addr.version!=address_family or str(addr) not in allowed or len(fields)!=8 or getattr(addr,'ipv4_mapped',None):
            raise ValueError('ICE relay requires authorized same-family host candidates')
    for component, host, port in ((1,d['host'],d['port']),(2,d['rtcp_host'],d['rtcp_port'])):
        if not any(int(f[1])==component and str(ipaddress.ip_address(f[4]))==host and int(f[5])==port for f in (x[12:].split() for x in credentials[2])):
            raise ValueError('ICE default address must be an authorized candidate')
    d['ice_credentials']=credentials
    return d


def validate_ipv6_media_ips(values):
    if not isinstance(values,(tuple,list)) or len(values)>32:raise ValueError('Invalid IPv6 media allowlist')
    result=[]
    for value in values:
        if not isinstance(value,str):raise ValueError('Invalid IPv6 media address')
        addr=ipaddress.IPv6Address(value.strip())
        if addr.is_unspecified or addr.is_multicast or addr.is_link_local or addr.ipv4_mapped or addr.scope_id:
            raise ValueError('IPv6 media address must be explicit unicast')
        if str(addr) not in result:result.append(str(addr))
    return result


def reserve(host, controlling):
    # Reserve a consecutive pair; libnice binds them itself. Retry a lost race.
    family=socket.AF_INET6 if ipaddress.ip_address(host).version==6 else socket.AF_INET
    for _ in range(3):
        with socket.socket(family,socket.SOCK_DGRAM) as first, socket.socket(family,socket.SOCK_DGRAM) as second:
            if family==socket.AF_INET6:
                for sock in (first,second):sock.setsockopt(socket.IPPROTO_IPV6,socket.IPV6_V6ONLY,1)
            first.bind((host,0));port=first.getsockname()[1]
            if port>=65535:continue
            try:second.bind((host,port+1))
            except OSError:continue
        try:return IceReservation(host,port,controlling,timeout=2)
        except (OSError,RuntimeError,TimeoutError):continue
    raise RuntimeError('ICE relay ports unavailable')


class IceRelay(Relay):
    ice=True
    address_versions=(4,6)
    def __init__(self,*args,**kwargs):
        self.agents={};self.retired_credentials=set();self.deadline=None;self.ever_ready=False
        super().__init__(*args,**kwargs)

    def parse_description(self,body,peer_ip,*,media_ips=(),offer_filter=False):
        return ice_description(body,peer_ip,media_ips=media_ips,offer_filter=offer_filter,secure=self.secure,address_family=ipaddress.ip_address(self.host).version)

    def open_transport(self,offer):
        # Host-only profile: never advertise an address not actually bound.
        if self.bind not in (('0.0.0.0',self.host) if ipaddress.ip_address(self.host).version==4 else (self.host,)):raise ValueError('ICE relay must bind the advertised address')
        for side in ('a','b'):
            reservation=reserve(self.host,side=='b');self.agents[side]=reservation.agent
            rtp,rtcp=reservation.take();self.sockets[side,'rtp']=rtp;self.sockets[side,'rtcp']=rtcp
        if self.credentials_overlap(self.agents['a'].credentials,self.agents['b'].credentials,self.a['ice_credentials']):raise ValueError('ICE credential collision')
        if self.credentials_overlap(self.agents['b'].credentials,self.a['ice_credentials']):raise ValueError('ICE credential collision')
        self.agents['a'].set_remote(offer.decode(),self.a)

    @staticmethod
    def credentials_overlap(candidate,*others):
        return any(candidate[0]==x[0] or candidate[1]==x[1] for x in others)

    def description(self,body,side):
        agent=self.agents[side];r,c=agent.mappings;d=self.a if side=='b' else self.b
        payloads=set(d['negotiated_payloads'])
        if d.get('event_payload') is not None:payloads.add(d['event_payload'])
        return rewrite(strip_ice(body),self.host,r[1],c[1],payloads=payloads,event_payload=d.get('event_payload'),events=d.get('events',()),secure_key=self.keys.get(side))+agent.attributes().encode()

    def answer(self,body,peer_ip):
        b=self.parse_description(body,peer_ip,media_ips=self.answer_media_ips)
        if any(self.stats.get(k) for k in ('unsupported_answer','ice_failure','transport_failure','recording_failure')) or self.stop.is_set():raise ValueError('ICE relay already blocked')
        if self.secure and (b['remote_key'] in (*self.keys.values(),self.a['remote_key'],*self.retired_keys) or (getattr(self,'answer_key',None) is not None and b['remote_key']!=self.answer_key)):
            raise ValueError('SRTP key collision or rekey unsupported')
        agent=self.agents['b']
        if agent.remote is None:
            if self.credentials_overlap(b['ice_credentials'],self.a['ice_credentials'],self.agents['a'].credentials,agent.credentials,*self.retired_credentials):raise ValueError('ICE credentials reused')
            if not set(b['negotiated_payloads'])<=set(self.a['negotiated_payloads']):raise ValueError('unoffered codec')
            if b.get('event_payload') is not None and (b['event_payload']!=self.a.get('event_payload') or not set(b['events'])<=set(self.a['events'])):raise ValueError('unoffered telephone-event')
            agent.set_remote(body.decode(),b);self.deadline=time.monotonic()+12
        elif b['ice_credentials']!=agent.remote_credentials or agent.remote!=((b['host'],b['port']),(b['rtcp_host'],b['rtcp_port'])):
            raise ValueError('ICE renegotiation unsupported')
        return super().answer(body,peer_ip)

    def rotate_destination(self,media_ips=()):
        """Rotate only the unanswered destination leg; keep old ports reserved.

        A retired native worker stops polling immediately, but its sockets remain
        owned until the relay closes. No old ICE credentials or SRTP keys can be
        accepted by the new leg. The calling leg and recorder are not restarted.
        """
        with self.lock:
            old=self.agents['b']
            if (self.b is not None or old.remote is not None or self.ever_ready or self.deadline is not None
                    or self.stats.get('recording_failure') or self.stats.get('unsupported_answer') or self.stats.get('transport_failure')
                    or self.stats.get('ice_failure') or self.stop.is_set() or len(self.retired_sockets)>=62
                    or not self.recording_healthy()):
                raise ValueError('ICE destination rotation unavailable')
            reservation=reserve(self.host,True)
            try:
                fresh=reservation.agent
                if self.credentials_overlap(fresh.credentials,old.credentials,self.agents['a'].credentials,
                                            self.a['ice_credentials'],*self.retired_credentials):
                    raise ValueError('ICE credential collision')
                if self.secure:
                    key=new_key()
                    if 'b' in self.crypto or key in (*self.keys.values(),self.a['remote_key'],*self.retired_keys):
                        raise ValueError('SRTP key collision or destination already negotiated')
                rtp,rtcp=reservation.take()
            except BaseException:
                reservation.close();raise
            for mode,sock in (('rtp',rtp),('rtcp',rtcp)):
                self.retired_sockets.append(self.sockets['b',mode]);self.sockets['b',mode]=sock
            self.retired_credentials.add(old.credentials[:2])
            self.agents['b']=fresh;old.enabled=False;old.ready=False;old.stop.set()
            if self.secure:
                self.retired_keys.add(self.keys['b']);self.keys['b']=key
            self.answer_media_ips=tuple(media_ips)
            self.stats['pool_rotations']=self.stats.get('pool_rotations',0)+1

    def packets(self):
        if self.stats.get('ice_failure') or self.stats.get('unsupported_answer') or self.b is None:
            self.stop.wait(.02);return
        self.stats['ice_queue_drops']=sum(x.dropped_packets for x in self.agents.values())
        ready=True
        for agent in self.agents.values():
            state=api(agent.n,'nice_agent_get_component_state',I,P,U,U)
            states=[state(agent.agent,agent.stream,c) for c in (1,2)]
            if states==[4,4]:agent.ready=True;agent.enabled=True
            else:
                agent.ready=False;agent.enabled=False;ready=False
        if not ready:
            if self.ever_ready or (self.deadline is not None and time.monotonic()>self.deadline):
                self.stats['ice_failure']=True
                try:self.archive.change(self.ident,recording='incomplete',media_mode='relay_media_blocked',media_warning='ice_nomination_failed')
                except Exception:pass
            self.stop.wait(.02);return
        self.deadline=None;self.ever_ready=True
        # Poll bounded native queues without holding registrar or archive locks.
        found=False
        for key,sock in self.sockets.items():
            for _ in range(16):
                try:data=sock.owner.queues[sock.component].get_nowait()
                except queue.Empty:break
                found=True
                yield key,sock,data,sock.owner.remote[sock.component-1]
        if not found:self.stop.wait(.004)

    def close(self):
        self.stats['ice_queue_drops']=sum(x.dropped_packets for x in self.agents.values())
        super().close()
        self.retired_credentials.clear()
