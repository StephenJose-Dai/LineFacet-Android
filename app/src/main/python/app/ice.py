"""Native libnice ICE transport for IPv4/IPv6 UDP SIP audio (two components).
Uses complete SDP candidate sets; Trickle ICE, TCP candidates, RTCP mux and
video ICE remain explicitly unsupported. The selected pair is managed by libnice.
"""
import ctypes as C
import ctypes.util
import ipaddress
import os
from pathlib import Path
import queue
import re
import socket
import threading
import time

P=C.c_void_p; I=C.c_int; U=C.c_uint; S=C.c_char_p
RECV=C.CFUNCTYPE(None,P,U,U,U,P,P)
GATHER=C.CFUNCTYPE(None,P,U,P)

def load(name,env):
    path=os.environ.get(env)
    if path:
        if not Path(path).is_absolute() or not Path(path).is_file():raise RuntimeError(env+' requires a trusted absolute DLL path')
    elif os.name=='nt':raise RuntimeError('Missing '+env+' (trusted libnice/GLib DLL)')
    else:path=ctypes.util.find_library(name)
    if not path:raise RuntimeError('Missing '+name)
    return C.CDLL(path)

def api(lib,name,result,*args):
    fn=getattr(lib,name);fn.restype=result;fn.argtypes=args;return fn

def _ice_attributes(body):
    """Return session/audio ICE attributes while enforcing SDP scope rules."""
    session=[];audio=[];section=None;audio_sections=0
    for raw in body.splitlines():
        line=raw.strip()
        if line.startswith('m='):
            fields=line[2:].split()
            if not fields:raise ValueError('Invalid ICE media line')
            section=fields[0].lower()
            if section=='audio':
                audio_sections+=1
                if audio_sections>1:raise ValueError('Multiple ICE audio sections')
        elif section is None:session.append(line)
        elif section=='audio':audio.append(line)
    if audio_sections!=1:raise ValueError('Exactly one ICE audio section is required')
    if any(x=='a=ice-lite' for x in audio):raise ValueError('ICE-lite must be a session-level attribute')
    if sum(x=='a=ice-lite' for x in session)>1:raise ValueError('Duplicate ICE-lite attribute')
    if any(x.lower().startswith('a=ice-options:') and 'trickle' in x.lower().split(':',1)[1].split() for x in session+audio):
        raise ValueError('Trickle ICE is not supported by this non-trickle profile')
    if any(x=='a=ice-mismatch' for x in session+audio):raise ValueError('Remote SDP reports ICE mismatch')
    return session,audio


def remote_is_ice_lite(body):
    session,audio=_ice_attributes(body)
    return 'a=ice-lite' in session


def _sdp_connection(lines):
    for line in lines:
        if line.startswith('c='):
            fields=line.split()
            if len(fields)!=3 or fields[0]!='c=IN' or fields[1] not in ('IP4','IP6'):
                raise ValueError('Invalid SDP connection address')
            address=ipaddress.ip_address(fields[2])
            if getattr(address,'scope_id',None):raise ValueError('Scoped IPv6 SDP addresses are not permitted')
            if address.version != int(fields[1][-1]):
                raise ValueError('SDP address family mismatch')
            if address.is_unspecified or address.is_multicast or address.is_link_local:
                raise ValueError('Invalid SDP connection address')
            return str(address)
    return None




def _candidate_mapping(candidates, component, preferred_family=None):
    choices=[]
    for line in candidates:
        if not line.startswith('a=candidate:'):continue
        fields=line[12:].split()
        if len(fields)<8 or int(fields[1])!=component:continue
        try:
            address=ipaddress.ip_address(fields[4]);port=int(fields[5]);priority=int(fields[3])
        except (ValueError,IndexError):continue
        if preferred_family is not None and address.version!=preferred_family:continue
        if not 1<=port<=65535:continue
        choices.append((priority,str(address),port))
    if not choices:raise ValueError(f'ICE local SDP lacks a component-{component} candidate')
    _,host,port=max(choices)
    return host,port

def audio_ice(body):
    """Strictly accept complete, non-trickle IPv4/IPv6 UDP audio candidate lists."""
    session,audio=_ice_attributes(body)
    def credential(prefix,minimum):
        scoped=[]
        for lines in (session,audio):
            values=[x[len(prefix):] for x in lines if x.startswith(prefix)]
            if len(values)>1:raise ValueError('Duplicate ICE credential')
            scoped.append(values)
        values=scoped[1] or scoped[0]
        if len(values)!=1 or not re.fullmatch(r'[A-Za-z0-9+/]{%d,256}'%minimum,values[0]):raise ValueError('Missing or invalid ICE credentials')
        return values[0]
    uf=credential('a=ice-ufrag:',4);pw=credential('a=ice-pwd:',22)
    candidates=[];components=set();seen=set()
    for line in audio:
        if not line.startswith('a=candidate:'):continue
        if len(line)>1024 or len(candidates)>=64:raise ValueError('ICE candidate limit exceeded')
        fields=line[12:].split()
        if len(fields)<8 or fields[2].upper()!='UDP' or fields[6].lower()!='typ':raise ValueError('Malformed or unsupported ICE candidate')
        if not re.fullmatch(r'[A-Za-z0-9+/]{1,32}',fields[0]):raise ValueError('Invalid ICE candidate foundation')
        try:
            comp=int(fields[1]);priority=int(fields[3]);addr=ipaddress.ip_address(fields[4]);port=int(fields[5])
            if getattr(addr,'scope_id',None):raise ValueError('Scoped IPv6 ICE candidates are not permitted')
        except ValueError as exc:raise ValueError('Invalid IPv4/IPv6 UDP ICE candidate') from exc
        if comp not in (1,2) or not 0<priority<2**32 or not 1<=port<=65535 or addr.is_unspecified or addr.is_multicast or addr.is_link_local or (addr.version==4 and int(addr)==0xffffffff) or fields[7].lower() not in ('host','srflx','prflx','relay'):
            raise ValueError('Invalid ICE candidate fields')
        extras=fields[8:]
        if len(extras)%2:raise ValueError('Invalid ICE candidate extension attributes')
        extensions={}
        for offset in range(0,len(extras),2):
            name,value=extras[offset].lower(),extras[offset+1]
            if not re.fullmatch(r'[A-Za-z][A-Za-z0-9-]{0,31}',name) or name in extensions:
                raise ValueError('Invalid or duplicate ICE candidate extension')
            extensions[name]=value
        if ('raddr' in extensions)!=('rport' in extensions):raise ValueError('ICE related address and port must appear together')
        if 'raddr' in extensions:
            try:
                related=ipaddress.ip_address(extensions['raddr'])
                if getattr(related,'scope_id',None):raise ValueError('Scoped IPv6 related addresses are not permitted')
                related_port=int(extensions['rport'])
                if related.is_unspecified or related.is_multicast or related.is_link_local or not 1<=related_port<=65535:raise ValueError('Invalid ICE related address or port')
            except ValueError as exc:raise ValueError('Invalid ICE related address or port') from exc
        key=(fields[0],comp,fields[4],port)
        if key in seen:raise ValueError('Duplicate ICE candidate')
        seen.add(key);components.add(comp);candidates.append(line)
    if components!={1,2}:raise ValueError('ICE requires UDP candidates for RTP and RTCP')
    return uf,pw,tuple(candidates)

class IceAgent:
    def __init__(self,host,port,controlling,*,stun_host='',stun_port=3478,turn_host='',turn_port=3478,turn_user='',turn_password='',timeout=8):
        self.n=load('nice','NEXUS_NICE_DLL');self.g=load('glib-2.0','NEXUS_GLIB_DLL');self.o=load('gobject-2.0','NEXUS_GOBJECT_DLL')
        self.context=self.agent=None;self.thread=None;self.controlling=bool(controlling);self.stop=threading.Event();self.gathered=threading.Event();self.ready=False;self.remote=None;self.enabled=False;self.queues={1:queue.Queue(64),2:queue.Queue(64)};self.timeout=timeout;self.generation=0;self.dropped_packets=0
        self.context=api(self.g,'g_main_context_new',P)()
        try:
            self.agent=api(self.n,'nice_agent_new',P,P,I)(self.context,0)
            if not self.agent:raise RuntimeError('libnice init failed')
            setprop=api(self.o,'g_object_set',None,P,S)
            setprop(self.agent,b'ice-tcp',I(0),None);setprop(self.agent,b'controlling-mode',I(self.controlling),None)
            if stun_host:
                setprop(self.agent,b'stun-server',S(stun_host.encode()),None);setprop(self.agent,b'stun-server-port',U(stun_port),None)
            self.address=ipaddress.ip_address(str(host))
            if getattr(self.address,'scope_id',None):raise ValueError('Scoped IPv6 local addresses are not supported; select the explicit interface address')
            if self.address.is_unspecified or self.address.is_multicast or self.address.is_link_local:
                raise ValueError('Local ICE address must be a routable unicast address (link-local IPv6 is not supported)')
            addr=C.create_string_buffer(128)
            api(self.n,'nice_address_init',None,P)(addr)
            if not api(self.n,'nice_address_set_from_string',I,P,S)(addr,str(self.address).encode()):raise ValueError('Invalid local ICE address')
            if not api(self.n,'nice_agent_add_local_address',I,P,P)(self.agent,addr):raise RuntimeError('Unable to add ICE interface')
            self.stream=api(self.n,'nice_agent_add_stream',U,P,U)(self.agent,2)
            if not self.stream:raise RuntimeError('Unable to create ICE stream')
            api(self.n,'nice_agent_set_stream_name',I,P,U,S)(self.agent,self.stream,b'audio')
            for comp in (1,2):
                api(self.n,'nice_agent_set_port_range',None,P,U,U,U,U)(self.agent,self.stream,comp,port+comp-1,port+comp-1)
                if turn_host:
                    family=socket.AF_INET6 if self.address.version==6 else socket.AF_INET
                    relay=socket.getaddrinfo(turn_host,turn_port,family,socket.SOCK_DGRAM)[0][4][0]
                    if not api(self.n,'nice_agent_set_relay_info',I,P,U,U,S,U,S,S,I)(self.agent,self.stream,comp,relay.encode(),turn_port,turn_user.encode(),turn_password.encode(),0):raise ValueError('Invalid ICE TURN settings')
            @RECV
            def receive(agent,stream,comp,size,data,user):
                if self.enabled and self.ready and comp in self.queues and size<=65535:
                    try:self.queues[comp].put_nowait(C.string_at(data,size))
                    except queue.Full:self.dropped_packets+=1
            self.receive=receive
            @GATHER
            def gathered(agent,stream,user):self.gathered.set()
            self.gather_cb=gathered
            api(self.o,'g_signal_connect_data',C.c_ulong,P,S,P,P,P,I)(self.agent,b'candidate-gathering-done',C.cast(gathered,P),None,None,0)
            for comp in (1,2):
                if not api(self.n,'nice_agent_attach_recv',I,P,U,U,P,RECV,P)(self.agent,self.stream,comp,self.context,receive,None):raise RuntimeError('ICE receive attachment failed')
            if not api(self.n,'nice_agent_gather_candidates',I,P,U)(self.agent,self.stream):raise RuntimeError('ICE candidate gathering failed')
            self.thread=threading.Thread(target=self._loop,daemon=True,name='NexusICE');self.thread.start()
            if not self.gathered.wait(timeout):raise TimeoutError('ICE gathering timed out')
            ptr=api(self.n,'nice_agent_generate_local_sdp',P,P)(self.agent)
            if not ptr:raise RuntimeError('ICE local SDP missing')
            try:local=C.string_at(ptr).decode()
            finally:api(self.g,'g_free',None,P)(ptr)
            self.credentials=audio_ice(local)
            _,_,candidates=self.credentials
            rtp_host,rtp=_candidate_mapping(candidates,1,self.address.version)
            rtcp_host,rtcp=_candidate_mapping(candidates,2,self.address.version)
            self.mappings=((rtp_host,rtp),(rtcp_host,rtcp));self.local_port=port
        except BaseException:self.close();raise
    def _loop(self):
        iteration=api(self.g,'g_main_context_iteration',I,P,I)
        while not self.stop.is_set():
            for _ in range(32):
                if not iteration(self.context,0):break
            self.stop.wait(.004)
    def attributes(self):
        uf,pw,candidates=self.credentials
        return '\r\n'.join(('a=ice-ufrag:'+uf,'a=ice-pwd:'+pw,*candidates))+'\r\n'

    def _refresh_local_description(self):
        """Refresh cached credentials/candidates after libnice restarts a stream."""
        ptr=api(self.n,'nice_agent_generate_local_sdp',P,P)(self.agent)
        if not ptr:raise RuntimeError('ICE restart did not produce local SDP')
        try:local=C.string_at(ptr).decode('utf-8')
        finally:api(self.g,'g_free',None,P)(ptr)
        self.credentials=audio_ice(local)
        _,_,candidates=self.credentials
        rtp_host,rtp=_candidate_mapping(candidates,1,self.address.version)
        rtcp_host,rtcp=_candidate_mapping(candidates,2,self.address.version)
        self.mappings=((rtp_host,rtp),(rtcp_host,rtcp))
        return local

    def restart_local(self):
        """Start a new ICE generation while retaining the reserved media sockets.

        The caller must put the returned credentials/candidates in a new SDP
        offer, then call set_remote() with the peer's answer before media resumes.
        """
        if self.stop.is_set() or not self.agent:raise RuntimeError('ICE agent is closed')
        if self.remote is None or self.remote_credentials is None:raise RuntimeError('ICE has not completed an initial negotiation')
        old_credentials=self.credentials[:2]
        self.enabled=False;self.ready=False;self.remote=None;self.remote_credentials=None
        for pending in self.queues.values():
            while True:
                try:pending.get_nowait()
                except queue.Empty:break
        restart=api(self.n,'nice_agent_restart_stream',I,P,U)
        if not restart(self.agent,self.stream):raise RuntimeError('libnice rejected ICE stream restart')
        self._refresh_local_description();self.generation+=1
        if self.credentials[:2]==old_credentials:raise RuntimeError('libnice did not generate fresh ICE credentials')
        return self.attributes()

    def restart_remote(self,body,media):
        """Accept a peer ICE restart offer and prepare a fresh local answer."""
        new_remote=audio_ice(body)
        if self.remote_credentials is None:raise RuntimeError('ICE has not completed an initial negotiation')
        if new_remote[:2]==self.remote_credentials[:2]:
            raise ValueError('ICE restart requires new remote ufrag and password')
        self.restart_local()
        self.set_remote(body,media)
        return self.attributes()

    def set_remote(self,body,media):
        if self.remote is not None:raise RuntimeError('Remote ICE credentials already installed; use restart_remote() for a new generation')
        uf,pw,candidates=audio_ice(body)
        if remote_is_ice_lite(body) and not self.controlling:
            # A full ICE agent must take the controlling role against an ICE-lite peer.
            api(self.o,'g_object_set',None,P,S)(self.agent,b'controlling-mode',I(1),None)
            self.controlling=True
        if not media['rtcp_port']:raise ValueError('ICE requires separate RTCP')
        self.remote=((media['host'],media['port']),(media['rtcp_host'],media['rtcp_port']))
        self.remote_credentials=(uf,pw,candidates)
        # Normalize to the two-component libnice SDP dialect, retaining validated candidates.
        family=ipaddress.ip_address(media['host']).version
        sdp=f'm=audio {media["port"]} ICE/SDP\r\nc=IN IP{family} {media["host"]}\r\na=rtcp:{media["rtcp_port"]} IN IP{ipaddress.ip_address(media["rtcp_host"]).version} {media["rtcp_host"]}\r\na=ice-ufrag:{uf}\r\na=ice-pwd:{pw}\r\n'+'\r\n'.join(candidates)+'\r\n'
        result=api(self.n,'nice_agent_parse_remote_sdp',I,P,S)(self.agent,sdp.replace('\r','').encode())
        if result<2:raise ValueError('ICE remote candidate parsing failed')
    def wait_ready(self,timeout=None):
        state=api(self.n,'nice_agent_get_component_state',I,P,U,U);deadline=time.monotonic()+self.timeout
        if timeout is not None:deadline=time.monotonic()+max(.1,float(timeout))
        while time.monotonic()<deadline and not self.stop.is_set():
            states=[state(self.agent,self.stream,c) for c in (1,2)]
            if states==[4,4]:self.ready=True;self.enabled=True;return
            if 5 in states:break
            time.sleep(.02)
        raise TimeoutError('ICE candidate nomination failed; no media downgrade')
    def close(self):
        self.stop.set();self.enabled=False
        if self.thread:self.thread.join(2)
        if self.thread and self.thread.is_alive():raise RuntimeError('ICE worker failed to stop')
        if self.agent:api(self.o,'g_object_unref',None,P)(self.agent);self.agent=None
        if self.context:api(self.g,'g_main_context_unref',None,P)(self.context);self.context=None

class IceSocket:
    def __init__(self,owner,component):self.owner=owner;self.component=component;self.timeout=.2;self.closed=False
    def getsockname(self):return ('::',self.owner.local_port+self.component-1,0,0) if self.owner.address.version==6 else ('0.0.0.0',self.owner.local_port+self.component-1)
    def settimeout(self,t):self.timeout=t
    def prepare_peer(self,peer):pass
    def sendto(self,data,peer):
        if self.closed or self.owner.stop.is_set():raise OSError('ICE socket closed')
        if not self.owner.enabled:return len(data) # no pre-answer media
        if peer!=self.owner.remote[self.component-1]:raise ValueError('ICE peer differs from SDP')
        if api(self.owner.n,'nice_agent_get_component_state',I,P,U,U)(self.owner.agent,self.owner.stream,self.component)!=4:raise OSError('ICE component not ready')
        count=api(self.owner.n,'nice_agent_send',I,P,U,U,U,P)(self.owner.agent,self.owner.stream,self.component,len(data),data)
        if count!=len(data):raise OSError('ICE media send failed')
        return count
    def recvfrom(self,size):
        if self.closed:raise OSError('ICE socket closed')
        try:data=self.owner.queues[self.component].get(timeout=self.timeout)
        except queue.Empty:raise socket.timeout() from None
        return data[:size],self.owner.remote[self.component-1]
    def close(self):
        if self.closed:return
        self.closed=True;self.owner.closed_components.add(self.component)
        if len(self.owner.closed_components)==2:self.owner.close()

class IceReservation:
    def __init__(self,host,port,controlling,**options):
        if not 1<=int(port)<=65534:raise ValueError('Invalid ICE local port')
        self.agent=IceAgent(host,int(port),controlling,**options);self.agent.closed_components=set();self.rtp=IceSocket(self.agent,1);self.rtcp=IceSocket(self.agent,2)
    def take(self):
        if self.rtp is None:raise RuntimeError('ICE sockets already transferred')
        result=self.rtp,self.rtcp;self.rtp=self.rtcp=None;return result
    def close(self):
        for sock in (self.rtp,self.rtcp):
            if sock:sock.close()
        self.rtp=self.rtcp=None
