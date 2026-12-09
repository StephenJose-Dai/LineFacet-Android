"""Bounded SIP registrar, proxy, hunt groups and fixed outbound SIP peers.
Optional G.711 RTP/SDES SRTP relay and cellular gateway. TLS uses a user certificate.
"""
from __future__ import annotations
import hashlib, hmac, ipaddress, re, secrets, socket, socketserver, ssl, threading, time
from dataclasses import dataclass
from .sip import parse_digest_challenge, digest_authorization
from .sip_pool import Pools
from .sip_trunk import validate_trunk
from .sip_address import hostport, signal_ip, peer_endpoint

MAX_PACKET=65507
ALLOW='REGISTER, OPTIONS, INVITE, ACK, CANCEL, BYE, MESSAGE, INFO'
ALIASES={'v':'via','f':'from','t':'to','i':'call-id','m':'contact','l':'content-length','c':'content-type'}
USER=re.compile(r'[A-Za-z0-9_.+*-]{1,64}\Z')

def parse(data):
    if len(data)>MAX_PACKET:raise ValueError('消息过大')
    head,sep,body=data.partition(b'\r\n\r\n')
    if not sep:raise ValueError('消息头不完整')
    lines=head.decode('utf-8','strict').split('\r\n');headers=[]
    for line in lines[1:]:
        k,sep,v=line.partition(':')
        if not sep or not re.fullmatch(r'[\w-]+',k.strip()):raise ValueError('无效消息头')
        k=k.strip().lower();headers.append((ALIASES.get(k,k),v.strip()))
    msg=Message(lines[0],headers,body)
    lengths=msg.values('content-length')
    if len(lengths)>1 or (lengths and int(lengths[0])!=len(body)):raise ValueError('消息长度不符')
    for k in ('from','to','call-id','cseq'):
        if len(msg.values(k))!=1 or not msg.get(k):raise ValueError('缺少必要消息头')
    if not msg.get('via'):raise ValueError('缺少 Via')
    return msg

@dataclass
class Message:
    start:str; headers:list; body:bytes=b''
    def values(self,k):return [v for n,v in self.headers if n==k]
    def get(self,k,default=''):return next(iter(self.values(k)),default)
    def wire(self):
        h=[(n,v) for n,v in self.headers if n!='content-length']+[('content-length',str(len(self.body)))]
        return (self.start+'\r\n'+''.join(f'{k}: {v}\r\n' for k,v in h)+'\r\n').encode()+self.body

def uri(value):
    m=re.search(r'\b(sips?:[^\s<>;,]+)',value,re.I)
    if not m:raise ValueError('无效 SIP URI')
    return m[1]
def user(value):
    v=uri(value).split(':',1)[1].split('@')[0]
    if not USER.fullmatch(v):raise ValueError('无效分机账号')
    return v

def branch(m):
    v=re.search(r'(?:^|;)\s*branch=([^; ,]+)',m.get('via'),re.I)
    return v[1] if v else ''
def tag(v):
    match=re.search(r';tag=([^; >,]+)',v,re.I)
    return match[1] if match else ''
def tagged(v):return v if re.search(r';tag=',v,re.I) else v+';tag='+secrets.token_hex(8)
def digest(s):return hashlib.md5(s.encode()).hexdigest()

@dataclass(frozen=True)
class Peer:
    transport:str; address:tuple; send:object; token:str=''
    def __post_init__(self):
        object.__setattr__(self,"address",peer_endpoint(self.address))
    @property
    def key(self):return (self.transport,self.address,self.token)
@dataclass
class Binding:
    peer:Peer; contact:str; until:float

class Registrar:
    def __init__(self,accounts,realm='NexusLink',networks=('127.0.0.0/8',),clock=time.monotonic, billing_store=None, archive=None):
        self.voice_gateway=None;self.sms_inbound=None;self.sms_gateway=None;self.media_relay_config=None;self.media_relay_trunks=False;self.media_relay_secure=False;self.media_relay_ice=False;self.media_relay_ice_ipv6='';self.media_relays={};self.archive=archive;self.archive_requests={};self.archive_dialogs={};self.archive_errors=[];self.billing_store=billing_store;self.billing_calls={};self.billing_errors=[]
        if not re.fullmatch(r'[A-Za-z0-9_.-]{1,100}',realm):raise ValueError('域名格式无效')
        self.accounts=accounts;self.realm=realm;self.networks=tuple(ipaddress.ip_network(n,strict=False) for n in networks)
        if not self.networks:raise ValueError('至少需要一个 IP 白名单网段')
        self.clock=clock;self.lock=threading.RLock();self.trunks={};self.stream_peers={};self.registrations={};self.trunk_sender=None;self.probes={};self.health={};self.pools=Pools(self.route_account);self.bindings={};self.nonces={};self.failures={};self.rates={};self.cache={};self.transactions={};self.dialogs={};self.history=[];self.routes={};self.stats={'requests':0,'rejected':0,'registered':0,'calls':0,'messages':0}
    def archive_action(self, fn, *args, **kwargs):
        if self.archive is None:return
        try:return getattr(self.archive,fn)(*args,**kwargs)
        except Exception:
            self.archive_errors.append({'operation':fn,'time':time.time()});self.archive_errors=self.archive_errors[-100:]
    def archive_begin(self,p,m,method,account,target,key,*,direction=None):
        if self.archive is None:return
        ident=self.archive_action('begin',method,m.get('call-id'),account,user(m.get('from')),target,peer=p.address[0],body=m.body if method=='MESSAGE' else b'',content_type=m.get('content-type'),sequence=m.get('cseq'),direction=direction)
        if ident:self.archive_requests[key]=(self.clock()+300,ident)
        return ident
    def archive_response(self,key,code):
        item=self.archive_requests.get(key)
        if item:self.archive_action('response',item[1],code)
    def archive_end(self,call,confirmed,reason):
        relay=self.media_relays.pop(call,None)
        if relay:
            try:relay.close()
            except Exception:self.archive_errors.append({'operation':'relay_close','time':time.time()})
        self.archive_action('finish',self.archive_dialogs.pop(call,None),reason,confirmed)
    def billing_begin(self,call,caller,target):
        # Only explicitly billed authenticated local extensions; never bill inbound trunks.
        if self.billing_store is None:return
        line='SIP-SERVER:'+caller
        if not self.billing_store.get('billing_line',line):return
        from .billing import SipCallLedger
        if call in self.billing_calls:raise ValueError('Previous call billing unresolved')
        self.billing_calls[call]=SipCallLedger(self.billing_store,target,clock=self.clock,line=line,caller=caller)
    def billing_event(self,call,event,confirmed=True):
        bill=self.billing_calls.get(call)
        if bill is None:return
        try:
            if event=='connected':bill.connected()
            else:bill.finish(event,confirmed=confirmed);self.billing_calls.pop(call,None)
        except Exception:
            # Keep failed records/holds for startup recovery; never interrupt SIP responses.
            self.billing_errors.append({'call_id':bill.call['id'],'event':event});self.billing_errors=self.billing_errors[-100:]
    def drop_dialog(self,call,confirmed=False):
        self.billing_event(call,'已结束' if confirmed else '信令异常待核对',confirmed)
        self.archive_end(call,confirmed,'dialog_closed')
        return self.dialogs.pop(call,None)
    def route_account(self,name):
        return self.accounts(name) or self.trunks.get(name)
    def relay_destination(self,name,source_family,ice=False):
        """Select an explicitly configured ordinary RTP destination family.

        Missing preference retains the historical same-family behaviour.
        ICE is deliberately restricted to the original same-family profile.
        """
        account=self.route_account(name) or {}
        preference=account.get('rtp_family','auto')
        if preference not in ('auto','IPv4','IPv6'):raise ValueError('invalid RTP address family')
        family=source_family if preference=='auto' else int(preference[-1])
        if ice and family!=source_family:raise ValueError('mixed ICE relay unsupported')
        if family==6:
            from .sip_ice_relay import validate_ipv6_media_ips
            if not self.media_relay_ice_ipv6:raise ValueError('IPv6 media relay not configured')
            host=validate_ipv6_media_ips([self.media_relay_ice_ipv6])[0]
            ips=validate_ipv6_media_ips(account.get('ice_media_ips',()))
            if not ips:raise ValueError('IPv6 media route must have explicit endpoint addresses')
            return (host,host),ips
        if self.media_relay_config and ':' in self.media_relay_config[1]:raise ValueError('IPv4 media relay not configured')
        return self.media_relay_config,self.trunks.get(name,{}).get('media_ips',())

    def set_trunks(self,values):
        with self.lock:
            if self.dialogs:raise ValueError('存在活动通话，不能更改中继')
            result={};endpoints=set()
            for value in values:
                if len(result)>=128:raise ValueError('最多配置128个中继')
                v=validate_trunk(value,self.accounts);endpoint=(v['host'],v['port'])
                if v['name'] in result or v['name'] in self.pools.groups or endpoint in endpoints:raise ValueError('中继名称或地址重复')
                if not self.permitted(v['host']):raise ValueError('中继地址必须在 SIP 服务端白名单内')
                result[v['name']]=v;endpoints.add(endpoint)
            if any(m not in result and not self.accounts(m) for g in self.pools.groups.values() for m in g['members']):raise ValueError('仍有线路池引用被删除的中继')
            from .trunk_registration import Registration
            old=self.registrations
            self.trunks=result;self.registrations={n:(old[n] if n in old and old[n].config==v else Registration(v)) for n,v in result.items() if v.get('register_user') and v['enabled']};self.probes.clear();self.health.clear()
    def trunk_peer(self,name):
        v=self.trunks.get(name)
        if not v:return None
        mode=v.get("transport","UDP")
        if mode!="UDP":return self.stream_peers.get(name)
        if not self.trunk_sender:return None
        addr=(v["host"],v["port"])
        return Peer("UDP",addr,lambda data:self.trunk_sender(data,addr))
    def trunk_link(self,name):
        p=self.trunk_peer(name)
        if not p or p.transport not in self.routes:return None,None
        return self.routes[p.transport],lambda data,address:p.send(data)
    def is_trunk_peer(self,name,p):
        other=self.trunk_peer(name)
        # UDP fixtures may not have a live sender; compare the configured exact address.
        v=self.trunks[name]
        if v.get("transport","UDP")=="UDP":return p.transport=="UDP" and p.address==(v["host"],v["port"])
        return bool(other and other.key==p.key)
    def probe_tick(self):
        """OPTIONS on the real UDP listener, with bounded per-trunk transactions."""
        with self.lock:
            now=self.clock()
            if self.voice_gateway:self.voice_gateway.tick(self)
            if self.sms_inbound:self.sms_inbound.expire(self)
            for name,registration in self.registrations.items():
                route,sender=self.trunk_link(name)
                if route and sender:registration.tick(now,route,sender)
            for name,v in self.trunks.items():
                peer=self.trunk_peer(name)
                if not v['enabled'] or not v.get('health_probe') or not peer:continue
                state=self.health.setdefault(name,{'status':'unknown','next':now,'misses':0,'code':None})
                pending=self.probes.get(name)
                if pending:
                    if now<pending['deadline']:continue
                    self.probes.pop(name,None);state['misses']+=1;state['code']=None
                    if state['status']!='up' or state['misses']>=2:state['status']='down'
                if now<state['next']:continue
                addr=(v['host'],v['port']);target=f"sip:{v['destination']}@{hostport(*addr)}"
                nonce=secrets.token_hex(12);branch_id='z9hG4bKprobe'+nonce;call='probe-'+nonce+'@nexuslink';from_tag=nonce
                route=self.routes.get(peer.transport)
                if not route:continue
                headers=[('via',f'SIP/2.0/{peer.transport} {route};branch={branch_id};rport'),('from',f'<sip:health@{route}>;tag={from_tag}'),('to',f'<{target}>'),('call-id',call),('cseq','1 OPTIONS'),('max-forwards','1')]
                self.probes[name]={'branch':branch_id,'call':call,'tag':from_tag,'addr':addr,'peer_key':peer.key,'deadline':now+3};state['next']=now+20
                try:peer.send(Message(f'OPTIONS {target} SIP/2.0',headers).wire())
                except OSError:self.probes[name]['deadline']=now
    def probe_response(self,p,m):
        if m.get('cseq')!='1 OPTIONS':return False
        for name,probe in list(self.probes.items()):
            if branch(m)!=probe['branch']:continue
            if p.key!=probe['peer_key'] or m.get('call-id')!=probe['call'] or tag(m.get('from'))!=probe['tag'] or self.clock()>=probe['deadline']:return True
            parts=m.start.split()
            if len(parts)<2 or not parts[1].isdigit():return True
            code=int(parts[1]);state=self.health[name]
            if 200<=code<=699:
                self.probes.pop(name,None);state['code']=code
                if code in (408,503,504):state['status']='down';state['misses']=2
                else:state['status']='up';state['misses']=0
            return True
        return False
    def trunk_health_snapshot(self):
        return [(name, 'disabled' if not v['enabled'] else 'off' if not v.get('health_probe') else self.health.get(name,{}).get('status','unknown'),self.health.get(name,{}).get('code')) for name,v in self.trunks.items()]
    def set_pools(self, values):
        with self.lock:self.pools.replace(values)
    def active(self, name):
        return sum(d['state']!='failed' and name in (d['caller'] if not d.get('origin_trunk') else d['origin_trunk'],d['callee']) for d in self.dialogs.values())+(self.voice_gateway.active(name) if self.voice_gateway else 0)
    def destination(self,name,caller,transport):
        v=self.trunks.get(name)
        if v:
            peer=self.trunk_peer(name)
            if not v['enabled'] or caller not in v['callers'] or not peer or (transport=='TLS')!=(peer.transport=='TLS'):return None
            if name in self.registrations and not self.registrations[name].ready(self.clock()):return None
            if v.get('health_probe') and self.health.get(name,{}).get('status')!='up':return None
            addr=(v['host'],v['port'])
            if any(b.peer.key==peer.key for b in self.bindings.values()):return None
            scheme='sips' if peer.transport=='TLS' else 'sip'
            return Binding(peer,f"{scheme}:{v['destination']}@{hostport(v['host'],v['port'])}",float('inf'))
        binding=self.bindings.get(name)
        # Do not downgrade a TLS dialog or upgrade plain traffic to a secure URI.
        if binding and (binding.peer.transport=='TLS')!=(transport=='TLS'):return None
        return binding
    def available(self, name, caller, transport):
        acc=self.route_account(name);binding=self.destination(name,caller,transport)
        return bool(name!=caller and acc and acc.get('enabled',True) and binding and binding.until>self.clock() and (caller not in self.bindings or binding.peer.key!=self.bindings[caller].peer.key) and self.active(name)<max(1,min(100,int(acc.get('limit',1)))))
    def pool_snapshot(self):
        return [(n,g['strategy'],sum(d.get('pool')==n and d['state']!='failed' for d in self.dialogs.values()),g['limit'],','.join(m for m in g['members'] if (m in self.bindings or (m in self.trunks and self.trunk_peer(m) and (m not in self.registrations or self.registrations[m].ready(self.clock())) and (not self.trunks[m].get('health_probe') or self.health.get(m,{}).get('status')=='up'))) and self.route_account(m) and self.route_account(m).get('enabled',True))) for n,g in self.pools.groups.items()]
    def permitted(self,ip):return any(ipaddress.ip_address(ip) in n for n in self.networks)
    def cleanup(self):
        now=self.clock()
        for k,(expiry,ident) in list(self.archive_requests.items()):
            if expiry<=now:
                if ident not in self.archive_dialogs.values():self.archive_action('finish',ident,'transaction_expired',False)
                del self.archive_requests[k]
        for mapping in (self.nonces,self.cache,self.rates,self.failures):
            for k,v in list(mapping.items()):
                if v[0]<=now:del mapping[k]
        for k,v in list(self.bindings.items()):
            if v.until<=now:del self.bindings[k]
        for k,v in list(self.transactions.items()):
            if not v.get('final') and v['dest'].transport=='UDP' and v.get('next_send',float('inf'))<=now and not (v['method']=='INVITE' and v.get('response')):
                self.send(v['dest'],v['packet']);v['interval']=min(4,v['interval']*2);v['next_send']=now+v['interval']
            if v['until']<=now:
                if not v.get('final'):
                    self.reply(v['source'],v['request'],408,'Request Timeout',cache_key=v['key'])
                    if v['method']=='INVITE' and not v.get('reinvite'):self.drop_dialog(v['call'])
                del self.transactions[k]
        for k,v in list(self.dialogs.items()):
            if v['until']<=now:self.drop_dialog(k, v['state']=='failed')
    def snapshot(self):
        with self.lock:
            self.cleanup();return {'bindings':[(u,b.peer.address[0],b.peer.transport,max(0,int(b.until-self.clock()))) for u,b in self.bindings.items()], 'calls':[(k,v['caller']+(' [中继 '+v['origin_trunk']+']' if v.get('origin_trunk') else ''),v['callee'],v['state']) for k,v in self.dialogs.items()]+([(k,v['account'],v['number'],'connected' if v['code']==200 else 'ringing') for k,v in self.voice_gateway.sessions.items() if not v.get('ended')]+[(k,v['number'],v['account'],'connected' if v['phase']=='connected' else 'ringing') for k,v in self.voice_gateway.inbound.sessions.items() if not v.get('ended')] if self.voice_gateway else []), 'stats':dict(self.stats),'history':list(self.history),'pools':self.pool_snapshot(),'trunk_health':self.trunk_health_snapshot(),'billing_errors':list(self.billing_errors),'archive_errors':list(self.archive_errors),'trunk_registration':[(n,r.status,r.code) for n,r in self.registrations.items()]}
    def revoke(self,name):
        with self.lock:
            if self.sms_inbound:self.sms_inbound.expire(self,account=name)
            self.bindings.pop(name,None);self.cache.clear();self.nonces.clear()
    def disconnected(self,peer):
        with self.lock:
            if self.sms_inbound:self.sms_inbound.expire(self,peer=peer)
            for k,v in list(self.bindings.items()):
                if v.peer.key==peer.key:del self.bindings[k]
    def send(self,peer,data):
        try:peer.send(data);return True
        except OSError:return False
    def reply(self,p,m,code,reason,extra=(),cache_key=None):
        headers=[('via',v) for v in m.values('via')]+[('from',m.get('from')),('to',tagged(m.get('to'))),('call-id',m.get('call-id')),('cseq',m.get('cseq'))]+list(extra)
        # rport/received reflect actual source for NAT-friendly registration responses.
        via=headers[0][1];via=re.sub(r';rport(?=;|$)',f';rport={p.address[1]}',via,flags=re.I)
        if ';received=' not in via.lower():via+=f';received={p.address[0]}'
        headers[0]=('via',via)
        data=Message(f'SIP/2.0 {code} {reason}',headers).wire();self.send(p,data)
        if cache_key is not None:self.archive_response(cache_key,code)
        if cache_key is not None and len(self.cache)<8192:self.cache[cache_key]=(self.clock()+32,data)
    def challenge(self,p,m,proxy,key):
        if len(self.nonces)>=4096:return self.reply(p,m,503,'Service Unavailable')
        n=secrets.token_hex(24);self.nonces[n]=(self.clock()+120,p.address[0])
        self.reply(p,m,407 if proxy else 401,'Proxy Authentication Required' if proxy else 'Unauthorized',[(('proxy-authenticate' if proxy else 'www-authenticate'),f'Digest realm="{self.realm}", nonce="{n}", algorithm=MD5, qop="auth"')],key)
    def authorized(self,p,m,method,target,username,key,proxy=False):
        acc=self.accounts(username)
        if not acc or not acc.get('secret') or not acc.get('enabled',True):self.reply(p,m,403,'Forbidden',cache_key=key);return False
        header=m.get('proxy-authorization' if proxy else 'authorization')
        if not header:self.challenge(p,m,proxy,key);return False
        try:
            a=parse_digest_challenge(header);n=self.nonces.get(a['nonce']);nc=a.get('nc','')
            if not (n and n[0]>self.clock() and n[1]==p.address[0]):raise ValueError('nonce')
            if not (a['username']==username and a['realm']==self.realm and a['uri']==target and a.get('qop')=='auth' and a.get('algorithm','MD5').upper()=='MD5' and nc=='00000001' and a['cnonce']):raise ValueError('digest fields')
            expected=digest(f"{digest(username+':'+self.realm+':'+acc['secret'])}:{a['nonce']}:{nc}:{a['cnonce']}:auth:{digest(method+':'+target)}")
            if not hmac.compare_digest(expected,a['response'].lower()):raise ValueError('digest')
        except (AssertionError,KeyError,ValueError,TypeError):
            expiry,count=self.failures.get(p.address[0],(self.clock()+60,0));self.failures[p.address[0]]=(expiry,count+1);self.stats['rejected']+=1
            self.reply(p,m,403,'Forbidden',cache_key=key);return False
        del self.nonces[a['nonce']];return True
    def receive(self,p,data):
        if not self.permitted(p.address[0]):return
        with self.lock:
            self.cleanup();now=self.clock();self.stats['requests']+=1
            if len(self.rates)>=4096 and p.address[0] not in self.rates:return
            expiry,count=self.rates.get(p.address[0],(now+1,0));self.rates[p.address[0]]=(expiry,count+1)
            if count>=100:return
            try:m=parse(data)
            except (ValueError,UnicodeError):return
            if m.start.startswith('SIP/2.0 '):return self.response(p,m)
            parts=m.start.split()
            if len(parts)!=3 or parts[2]!='SIP/2.0':return
            method,target,_=parts;seq=m.get('cseq').split();b=branch(m)
            if len(seq)!=2 or not seq[0].isdigit() or seq[1]!=method or not b:return
            key=(p.key,b,m.get('call-id'),m.get('cseq'))
            if key in self.cache:return self.send(p,self.cache[key][1])
            for t in self.transactions.values():
                if t['key']==key and not t.get('suppressed'):
                    return self.send(p,t['response']) if t.get('response') else self.send(t['dest'],t['packet'])
            if self.failures.get(p.address[0],(0,0))[1]>=8:return self.reply(p,m,403,'Forbidden')
            try:self.request(p,m,method,target,key)
            except (ValueError,KeyError,TypeError,OverflowError):self.reply(p,m,400,'Bad Request',cache_key=key)
    def request(self,p,m,method,target,key):
        if method=='OPTIONS':return self.reply(p,m,200,'OK',[('allow',ALLOW)],key)
        if method not in ALLOW.split(', '):return self.reply(p,m,405,'Method Not Allowed',[('allow',ALLOW)],key)
        caller=user(m.get('from'));call=m.get('call-id');now=self.clock()
        if method!='REGISTER' and int(m.get('max-forwards','70'))<=0:return self.reply(p,m,483,'Too Many Hops',cache_key=key)
        if len(self.transactions)>=4096 and method in ('INVITE','MESSAGE'):return self.reply(p,m,503,'Service Unavailable',cache_key=key)
        if method=='REGISTER':
            if any(self.is_trunk_peer(n,p) for n in self.trunks):return self.reply(p,m,403,'Reserved Trunk Endpoint',cache_key=key)
            if caller!=user(m.get('to')):return self.reply(p,m,403,'Forbidden',cache_key=key)
            if not self.authorized(p,m,method,target,caller,key):return
            contact=m.get('contact');exp=int(m.get('expires','300'))
            match=re.search(r';expires=(\d+)',contact,re.I)
            if match:exp=int(match[1])
            if not 0<=exp<=86400 or len(m.values('contact'))>1:raise ValueError('expires')
            if not contact:
                old=self.bindings.get(caller);return self.reply(p,m,200,'OK',[('contact',f'<{old.contact}>;expires={int(old.until-now)}')] if old else [],key)
            if contact!='*' and user(contact)!=caller:raise ValueError('contact')
            if contact=='*' and exp:raise ValueError('wildcard')
            if not exp:self.bindings.pop(caller,None);return self.reply(p,m,200,'OK',[('expires','0')],key)
            if exp<60:return self.reply(p,m,423,'Interval Too Brief',[('min-expires','60')],key)
            if len(self.bindings)>=1024 and caller not in self.bindings:return self.reply(p,m,503,'Service Unavailable',cache_key=key)
            exp=min(exp,3600);self.bindings[caller]=Binding(p,uri(contact),now+exp);self.stats['registered']+=1
            return self.reply(p,m,200,'OK',[('contact',f'<{uri(contact)}>;expires={exp}'),('expires',str(exp))],key)
        if self.voice_gateway and self.voice_gateway.handle(self,p,m,method,target,key):return
        if method=='INFO':return self.reply(p,m,405,'INFO Only Supported For Cellular Gateway',cache_key=key)
        if method in ('INVITE','MESSAGE') and call not in self.dialogs:
            incoming=next((v for n,v in self.trunks.items() if self.is_trunk_peer(n,p)),None)
            callee=user(target);pool=None;candidates=[]
            if incoming:
                # Trust only a configured exact source IP/port, one explicit DID -> local extension.
                # Never accept inbound dial-through to another trunk/pool or local-account impersonation.
                if method!='INVITE' or (incoming['name'] in self.registrations and not self.registrations[incoming['name']].ready(now)) or not incoming['enabled'] or not incoming.get('inbound_did') or callee!=incoming['inbound_did'] or self.route_account(caller) or not tag(m.get('from')):
                    return self.reply(p,m,403,'Inbound Trunk Route Forbidden',cache_key=key)
                callee=incoming['inbound_extension']
                if not self.accounts(callee):return self.reply(p,m,480,'Inbound Extension Unavailable',cache_key=key)
            else:
                binding=self.bindings.get(caller)
                if not binding or binding.peer.key!=p.key:return self.reply(p,m,403,'Register First',cache_key=key)
                if not self.authorized(p,m,method,target,caller,key,True):return
            aid=self.archive_begin(p,m,method,incoming['name'] if incoming else caller,callee,key,direction='呼入' if incoming else ('内部' if self.accounts(callee) or callee in self.pools.groups else '呼出'))
            if not incoming and method=='INVITE' and callee in self.pools.groups:
                pool=callee;group=self.pools.groups[pool]
                if not group['enabled']:return self.reply(p,m,480,'Temporarily Unavailable',cache_key=key)
                if sum(d.get('pool')==pool and d['state']!='failed' for d in self.dialogs.values())>=group['limit']:return self.reply(p,m,486,'Busy Here',cache_key=key)
                candidates=self.pools.order(pool,lambda name:self.available(name,caller,p.transport) and (not self.media_relay_config or name not in self.trunks or self.media_relay_trunks),self.active)
                if not candidates:return self.reply(p,m,480,'No Available Pool Member',cache_key=key)
                callee=candidates.pop(0)
                if not group['failover']:candidates=[]
            # Explicitly provisioned gateway only; never replace local extension or trunk routing.
            if not incoming and method=='INVITE' and self.voice_gateway and not pool and not self.route_account(callee) and callee not in self.pools.groups and re.fullmatch(r'\+?[0-9]{7,15}',callee):
                return self.voice_gateway.accept(self,p,m,caller,callee,key,aid)
            if not incoming and method=='MESSAGE' and self.sms_gateway and not self.route_account(callee) and callee not in self.pools.groups and re.fullmatch(r'\+?[0-9]{7,15}',callee):
                try:code,reason=self.sms_gateway.accept(caller,callee,m,aid)
                except Exception:code,reason=503,'SMS Gateway Unavailable'
                if code==202:self.stats['messages']+=1
                return self.reply(p,m,code,reason,cache_key=key)
            dest=self.destination(callee,caller,p.transport)
            if callee in self.trunks and method!='INVITE':return self.reply(p,m,405,'Trunk Only Supports Calls',cache_key=key)
            if not dest or not (self.route_account(callee) or {}).get('enabled',False if callee in self.trunks else True) or not self.route_account(callee) or dest.until<=now:return self.reply(p,m,480,'Temporarily Unavailable',cache_key=key)
            if p.key==dest.peer.key:return self.reply(p,m,486,'Busy Here',cache_key=key)
            if caller==callee:return self.reply(p,m,486,'Busy Here',cache_key=key)
            if method=='INVITE':
                for u in (incoming['name'] if incoming else caller,callee):
                    acc=self.route_account(u) or {};limit=max(1,min(100,int(acc.get('limit',1))))
                    if self.active(u)>=limit:return self.reply(p,m,486,'Busy Here',cache_key=key)
                if len(self.dialogs)>=256:return self.reply(p,m,503,'Service Unavailable',cache_key=key)
                a_uri=f'sip:{caller}@{p.address[0]}:{p.address[1]}' if incoming else uri(m.get('contact') or m.get('from'))
                if not incoming:
                    try:self.billing_begin(call,caller,user(target))
                    except Exception:return self.reply(p,m,402,'Payment Required',cache_key=key)
                self.dialogs[call]={'caller':caller,'origin_trunk':incoming['name'] if incoming else None,'callee':callee,'a':p,'b':dest.peer,'a_uri':a_uri,'b_uri':dest.contact,'state':'ringing','until':now+180,'invite_branch':None,'invite_cseq':m.get('cseq').split()[0], 'a_tag':tag(m.get('from')), 'b_tag':'', 'seq_a':int(m.get('cseq').split()[0]),'seq_b':-1,'pool':pool,'candidates':candidates,'cancelled':False,'early':False}
                if aid:self.archive_dialogs[call]=aid;self.archive_action('change',aid,route=callee)
                # Recording-enabled pools must also anchor media. Never fall back
                # to a direct leg; fixed trunks still require explicit opt-in.
                trunk_route=bool(incoming or callee in self.trunks)
                required=bool(self.media_relay_config and (pool or not trunk_route or self.media_relay_trunks))
                if required:
                    try:
                        from .sip_media_relay import Relay, audio_description
                        bind,advertise=self.media_relay_config
                        if pool and trunk_route and not self.media_relay_trunks:raise ValueError('pool trunk recording not authorized')
                        if m.get('content-type').split(';')[0].strip().lower()!='application/sdp':raise ValueError('SDP required')
                        secure=bool(re.search(br'(?m)^m=audio [0-9]+ RTP/SAVP(?:[ \t]|\r?$)',m.body))
                        if secure and not (self.media_relay_secure and p.transport==dest.peer.transport=='TLS'):raise ValueError('authorized TLS SRTP relay required')
                        ice=bool(re.search(br'(?mi)^a=(?:ice-|candidate:|end-of-candidates)',m.body))
                        relay_class=Relay
                        source_ips=incoming.get('media_ips',()) if incoming else ()
                        from .sip_ice_relay import validate_ipv6_media_ips,strip_ice
                        from .sip import parse_sdp_audio
                        family=ipaddress.ip_address(parse_sdp_audio((strip_ice(m.body) if ice else m.body).decode(),secure=secure)['host']).version
                        if family==6:
                            if not self.media_relay_ice_ipv6:raise ValueError('IPv6 media relay not configured')
                            advertise=bind=validate_ipv6_media_ips([self.media_relay_ice_ipv6])[0]
                            source_ips=validate_ipv6_media_ips((incoming or self.accounts(caller) or {}).get('ice_media_ips',()))
                            if not source_ips:raise ValueError('IPv6 media route must have explicit endpoint addresses')
                        if family==4 and ":" in advertise:raise ValueError("IPv4 media relay not configured")
                        destination_transport,answer_ips=self.relay_destination(callee,family,ice)
                        if ice:
                            if not self.media_relay_ice:raise ValueError('authorized host ICE relay required')
                            from .sip_ice_relay import IceRelay,ice_description
                            ice_description(m.body,p.address[0],media_ips=source_ips,offer_filter=True,secure=secure,address_family=family)
                            relay_class=IceRelay
                        else:
                            audio_description(m.body,p.address[0],telephone_events=True,media_ips=source_ips,offer_filter=True,secure=secure,address_family=family)
                    except (ValueError,UnicodeError):
                        self.archive_action('change',aid,media_mode='relay_rejected',media_warning='offer_unsupported',recording='not_captured')
                        self.reply(p,m,488,'Recording Relay Requires Compatible SDP',cache_key=key);self.drop_dialog(call,True);return
                    try:
                        if not aid:raise RuntimeError('archive unavailable')
                        self.media_relays[call]=relay_class(self.archive,aid,bind,advertise,m.body,p.address[0],source_media_ips=source_ips,answer_media_ips=answer_ips,secure=secure,destination_transport=destination_transport)
                        if ice or trunk_route:self.archive_action('change',aid,media_mode=('fixed_trunk' if trunk_route else 'lan')+('_g711_ice_srtp_relay' if ice and secure else '_g711_ice_relay' if ice else '_g711_srtp_relay' if secure else '_g711_relay'))
                    except Exception:
                        self.archive_action('change',aid,media_mode='relay_rejected',media_warning='relay_unavailable',recording='not_captured')
                        self.reply(p,m,503,'Recording Relay Unavailable',cache_key=key);self.drop_dialog(call,True);return
                else:
                    self.archive_action('change',aid,media_mode='direct',media_warning='pool_not_relayed' if pool else 'relay_not_enabled',recording='not_captured')
                self.stats['calls']+=1
                if pool:self.pools.selected(pool,callee)
            else:
                self.stats['messages']+=1
                self.archive_action('change',aid,route=callee)
            return self.forward(p,dest.peer,m,method,dest.contact,key)
        d=self.dialogs.get(call)
        if not d:
            if method!='ACK':self.reply(p,m,481,'Call/Transaction Does Not Exist',cache_key=key)
            return
        if p.key==d['a'].key and caller==d['caller']:dest=d['b'];target=d['b_uri']
        elif p.key==d['b'].key and caller in (d['callee'],d.get('pool'),(self.trunks.get(d['callee']) or {}).get('destination')):dest=d['a'];target=d['a_uri']
        else:return self.reply(p,m,403,'Forbidden',cache_key=key) if method!='ACK' else None
        side='a' if p.key==d['a'].key else 'b'
        other='b' if side=='a' else 'a'
        if d.get(side+'_tag') and tag(m.get('from'))!=d[side+'_tag']:
            return self.reply(p,m,481,'Dialog Tag Mismatch',cache_key=key) if method!='ACK' else None
        if method not in ('CANCEL',) and d.get(other+'_tag') and tag(m.get('to'))!=d[other+'_tag']:
            return self.reply(p,m,481,'Dialog Tag Mismatch',cache_key=key) if method!='ACK' else None
        # CANCEL and ACK must correlate with the original INVITE transaction,
        # including direction and sequence, not just the Call-ID.
        seq=m.get('cseq').split()[0]
        related=next((t for t in self.transactions.values() if t['call']==call and t['method']=='INVITE' and not t.get('suppressed') and t['source'].key==p.key and t['request'].get('cseq').split()[0]==seq),None)
        if method=='CANCEL':
            if not related or related['final'] or branch(m)!=branch(related['request']):return self.reply(p,m,481,'Call/Transaction Does Not Exist',cache_key=key)
            if not related.get('reinvite'):d['cancelled']=True
            related['cancelled']=True
            old=parse(related['packet'])
            return self.forward(p,related['dest'],m,method,old.start.split()[1],key,branch_override=branch(old),wire_seq=int(old.get('cseq').split()[0]))
        if method=='ACK':
            if not related or not related['final']:return
            old=parse(related['packet']);failed=related.get('code',0)>=300
            return self.forward(p,related['dest'],m,method,old.start.split()[1] if failed else target,key,branch_override=branch(old) if failed else None,wire_seq=int(old.get('cseq').split()[0]))
        if method in ('INVITE','BYE','MESSAGE'):
            if d['state']!='connected':return self.reply(p,m,481,'Call/Transaction Does Not Exist',cache_key=key)
            n=int(seq);k='seq_'+side
            if n<=d[k]:return self.reply(p,m,500,'CSeq Out Of Order',cache_key=key)
            if method=='INVITE':
                if call in self.media_relays:return self.reply(p,m,488,'Relay Renegotiation Unsupported',cache_key=key)
                if not d.get('a_tag') or not d.get('b_tag'):return self.reply(p,m,481,'Dialog Tags Required',cache_key=key)
                if any(t['method']=='INVITE' and t['call']==call and not t['final'] for t in self.transactions.values()):return self.reply(p,m,491,'Request Pending',cache_key=key)
            d[k]=n
        if method=='MESSAGE':self.archive_begin(p,m,method,caller,user(m.get('to')),key)
        return self.forward(p,dest,m,method,target,key,reinvite=(method=='INVITE'))
    def forward(self,p,dest,m,method,target,key,branch_override=None,reinvite=False,wire_seq=None):
        call=m.get('call-id');d=self.dialogs.get(call);hop=int(m.get('max-forwards','70'))
        if hop<=0:return self.reply(p,m,483,'Too Many Hops',cache_key=key)
        if len(self.transactions)>=4096 and method!='ACK':return self.reply(p,m,503,'Service Unavailable',cache_key=key)
        # Next hop is a registered peer or an explicitly configured static endpoint.
        addr=self.routes[dest.transport];scheme='sips' if dest.transport=='TLS' else 'sip';transport='tcp' if dest.transport=='TLS' else dest.transport.lower()
        b=branch_override or 'z9hG4bK'+secrets.token_hex(12)
        if d and method=='INVITE' and not reinvite:d['invite_branch']=b
        # Incoming retransmissions use original downstream transaction and cached response.
        for t in self.transactions.values():
            if t['key']==key and not t.get('suppressed'):
                if t.get('response'):return self.send(p,t['response'])
                return self.send(dest,t['packet'])
        hs=[('via',f'SIP/2.0/{dest.transport} {addr};branch={b};rport'),('max-forwards',str(hop-1))]
        if method=='INVITE' and not reinvite:
            hs.append(('record-route',f'<{scheme}:{addr};transport={transport};lr>'))
            if p.transport!=dest.transport:
                hs.append(('record-route',f'<sip:{self.routes[p.transport]};transport={p.transport.lower()};lr>'))
        hs.extend((k,v) for k,v in m.headers if k not in ('max-forwards','proxy-authorization','authorization','route','cseq'))
        if wire_seq is None:
            wire_seq=int(m.get('cseq').split()[0])+(d.get('trunk_seq_offset',0) if d and p.key==d['a'].key and dest.key==d['b'].key else 0)
        hs.append(('cseq',f'{wire_seq} {method}'))
        relay=self.media_relays.get(call)
        body=relay.description(m.body,'b') if relay and method=='INVITE' and not reinvite else m.body
        if relay and method=='ACK' and body:
            # Initial INVITE already carried the offer. ACK cannot renegotiate
            # a recording relay or disclose unrewritten media keys.
            body=b'';hs=[(k,v) for k,v in hs if k not in ('content-type','content-encoding','content-disposition')]
        packet=Message(f'{method} {target} SIP/2.0',hs,body).wire()
        if method!='ACK':self.transactions[(b,method)]={'source':p,'dest':dest,'request':m,'key':key,'packet':packet,'call':call,'method':method,'until':self.clock()+180,'final':False,'reinvite':reinvite,'next_send':self.clock()+.5,'interval':.5}
        if not self.send(dest,packet) and method!='ACK':
            self.transactions.pop((b,method),None)
            if method=='INVITE' and not reinvite:self.drop_dialog(call)
            self.reply(p,m,503,'Service Unavailable',cache_key=key)
        if method=='ACK' and d and d['state']=='failed':self.drop_dialog(call,True)
    def acknowledge_failed_leg(self,t,m):
        forwarded=parse(t['packet']);seq=forwarded.get('cseq').split()[0]
        hs=[(k,v) for k,v in forwarded.headers if k in ('via','from','call-id','max-forwards','route')]
        hs.extend([('to',m.get('to')),('cseq',seq+' ACK')])
        packet=Message('ACK '+forwarded.start.split()[1]+' SIP/2.0',hs).wire()
        self.send(t['dest'],packet);return packet
    def retry_pool(self,t,m,d,code):
        if not d or not d.get('pool') or d.get('early') or d.get('cancelled') or code not in (480,486,503):return False
        group=self.pools.groups.get(d['pool'])
        if not group or not group['enabled'] or not group['failover']:return False
        candidates=d['candidates']
        while candidates:
            name=candidates.pop(0)
            if name not in group['members'] or not self.available(name,d['caller'],t['source'].transport):continue
            if len(self.transactions)>=4096:return False
            dest=self.destination(name,d['caller'],t['source'].transport)
            relay=self.media_relays.get(t['call'])
            if relay:
                if name in self.trunks and not self.media_relay_trunks:continue
                if relay.secure and dest.peer.transport!='TLS':continue
                try:
                    transport,ips=self.relay_destination(name,ipaddress.ip_address(relay.host).version,getattr(relay,'ice',False))
                except (ValueError,TypeError):continue
                try:
                    if getattr(relay,'ice',False):relay.rotate_destination(ips)
                    else:relay.rotate_destination(ips,destination_transport=transport)
                except Exception:return False
            t['ack']=self.acknowledge_failed_leg(t,m);t['suppressed']=True;t['final']=True;t['until']=self.clock()+64
            d.update(callee=name,b=dest.peer,b_uri=dest.contact,b_tag='',early=False,trunk_seq_offset=0)
            self.pools.selected(d['pool'],name)
            self.archive_action('change',self.archive_dialogs.get(t['call']),route=name)
            self.history.append({'call_id':t['call'],'method':'FAILOVER','status':code,'time':time.time(),'member':name});self.history=self.history[-500:]
            self.forward(t['source'],dest.peer,t['request'],'INVITE',dest.contact,t['key']);return True
        return False
    def retry_trunk_auth(self,t,m,d,code):
        config=self.trunks.get(d['callee'],{})
        if (not config.get('register_user') or not config.get('enabled') or t['source'].key!=d['a'].key
                or t.get('cancelled') or d.get('cancelled') or (d.get('early') and not t.get('reinvite'))
                or t.get('auth_attempt',0)>=2 or len(self.transactions)>=4096):return False
        # Do not retry after cancellation or initial provisional ringing, or
        # send credentials to peers other than the explicitly configured endpoint.
        field='www-authenticate' if code==401 else 'proxy-authenticate'
        values=m.values(field)
        if len(values)!=1 or len(values[0])>2048 or not values[0].lower().startswith('digest '):return False
        old=parse(t['packet']);target=old.start.split()[1]
        if t['dest'].address!=(config['host'],config['port']):return False
        try:
            challenge=parse_digest_challenge(values[0])
            if any(any(ch in str(challenge.get(k,'')) for ch in '\r\n"\\') for k in ('realm','nonce','opaque')):raise ValueError('invalid challenge')
            auth=digest_authorization(config['register_user'],config['register_secret'],'INVITE',target,challenge)
            seq=int(old.get('cseq').split()[0])+1
            if seq>=2**31:raise ValueError('CSeq overflow')
        except (ValueError,KeyError,TypeError):return False
        new_branch='z9hG4bK'+secrets.token_hex(12)
        headers=list(old.headers);headers[0]=('via',f'SIP/2.0/{t["dest"].transport} {self.routes[t["dest"].transport]};branch={new_branch};rport')
        headers=[(k,v) for k,v in headers if k not in ('cseq','authorization','proxy-authorization')]
        headers.extend([('cseq',f'{seq} INVITE'),('authorization' if code==401 else 'proxy-authorization',auth)])
        packet=Message(old.start,headers,old.body).wire();now=self.clock()
        # Keep the failed branch for retransmitted non-2xx ACKs, but only the
        # new transaction is eligible for subsequent local CANCEL/ACK.
        new=dict(t,packet=packet,until=min(t.get('auth_deadline',now+180),now+180),final=False,suppressed=False,ack=None,response=None,code=None,next_send=now+.5,interval=.5,auth_attempt=t.get('auth_attempt',0)+1,auth_deadline=t.get('auth_deadline',now+180))
        if not self.send(t['dest'],packet):return False
        self.transactions[(new_branch,'INVITE')]=new
        d['trunk_seq_offset']=seq-int(t['request'].get('cseq').split()[0])
        if not t.get('reinvite'):d['invite_branch']=new_branch
        return True
    def response(self,p,m):
        if self.voice_gateway and self.voice_gateway.response(self,p,m):return
        if self.sms_inbound and self.sms_inbound.response(self,p,m):return
        for name,reg in self.registrations.items():
            route,sender=self.trunk_link(name)
            if route and sender and reg.response(p,m,self.clock(),route,sender):return
        if self.probe_response(p,m):return
        seq=m.get('cseq').split();parts=m.start.split();b=branch(m)
        if len(seq)!=2 or len(parts)<2 or not parts[1].isdigit():return
        t=self.transactions.get((b,seq[1]));code=int(parts[1])
        if not t or not 100<=code<=699 or p.key!=t['dest'].key or m.get('call-id')!=t['call'] or m.get('cseq')!=parse(t['packet']).get('cseq'):return
        if t.get('suppressed'):
            if code>=300 and t.get('ack'):self.send(p,t['ack'])
            return
        if tag(m.get('from'))!=tag(t['request'].get('from')):return
        d=self.dialogs.get(t['call']);method=t['method']
        if t.get('reinvite') and tag(m.get('to'))!=tag(t['request'].get('to')):return
        if t['final']:
            # Never regress a completed transaction on a delayed provisional response.
            if code==t.get('code') and t.get('response'):self.send(t['source'],t['response'])
            return
        if d and method=='INVITE' and d.get('callee') in self.trunks and p.key==d['b'].key and code in (401,407):
            # A registered peer may challenge the outbound leg independently of
            # REGISTER. Never expose the local extension's credentials or the
            # upstream challenge. Translate CSeq on the two legs of the dialog.
            t.setdefault('auth_deadline',t['until']);t['ack']=self.acknowledge_failed_leg(t,m);t['suppressed']=True;t['final']=True;t['until']=self.clock()+64
            if self.retry_trunk_auth(t,m,d,code):return
            self.reply(t['source'],t['request'],502,'Trunk Authentication Not Supported',cache_key=t['key'])
            if not t.get('reinvite'):self.drop_dialog(t['call'],True)
            return
        if d and method=='INVITE' and not t.get('reinvite'):
            if code>100 and code<200:d['early']=True
            if code>=300 and self.retry_pool(t,m,d,code):return
            if code>100 and tag(m.get('to')):d['b_tag']=tag(m.get('to'))
        headers=list(m.headers);headers.pop(next(i for i,(k,v) in enumerate(headers) if k=='via'))
        headers=[(k,t['request'].get('cseq') if k=='cseq' else v) for k,v in headers if k not in ('authentication-info','proxy-authentication-info')]
        body=m.body;relay=self.media_relays.get(t['call'])
        if relay and method=='INVITE' and (code==100 or code>=300) and body:
            body=b'';headers=[(k,v) for k,v in headers if k not in ('content-type','content-encoding','content-disposition')]
        if relay and method=='INVITE' and not t.get('reinvite') and 100<code<300:
            # Do not leak a direct SDP endpoint or secure-media credentials when
            # the selected recording relay cannot accept the answer. A proxy
            # must preserve a downstream 2xx and let the UAC ACK/BYE it.
            try:
                if relay.stats.get('recording_failure') or not relay.recording_healthy():
                    relay.block_recording_failure();raise ValueError('recording unavailable')
                if relay.stats.get('ice_failure'):raise ValueError('ICE nomination failed')
                if relay.stats.get('transport_failure') or relay.stats.get('unsupported_answer'):raise ValueError('media relay already blocked')
                if body:
                    if m.get('content-type').split(';')[0].strip().lower()!='application/sdp':raise ValueError('SDP required')
                    body=relay.answer(body,p.address[0])
                elif code>=200 and relay.b is None:raise ValueError('missing answer')
            except Exception:
                relay.stats['unsupported_answer']=True
                with relay.lock:relay.b=None
                self.archive_action('change',self.archive_dialogs.get(t['call']),media_warning='recording_write_failed' if relay.stats.get('recording_failure') else 'ice_nomination_failed' if relay.stats.get('ice_failure') else 'media_transport_failed' if relay.stats.get('transport_failure') else 'answer_unsupported',media_mode='relay_media_blocked')
                headers=[(k,v) for k,v in headers if k not in ('content-type','content-encoding','content-disposition')]
                body=b''
                if code>=200:
                    body=relay.rejected_answer()
                    headers.append(('content-type','application/sdp'))
            else:
                if body:
                    self.archive_action('change',self.archive_dialogs.get(t['call']),media_mode=('fixed_trunk' if d and (d.get('origin_trunk') or d['callee'] in self.trunks) else 'lan')+('_g711_ice_srtp_relay' if getattr(relay,'ice',False) and relay.secure else '_g711_ice_relay' if getattr(relay,'ice',False) else '_g711_srtp_relay' if relay.secure else '_g711_relay'))
        packet=Message(m.start,headers,body).wire();t['response']=packet;self.send(t['source'],packet)
        self.archive_response(t['key'],code)
        if code>=200 and not t['final']:
            t['final']=True;t['code']=code;t['until']=self.clock()+64
            if d and method=='INVITE' and not t.get('reinvite'):
                d['state']='connected' if code<300 else 'failed';d['until']=self.clock()+(86400 if code<300 else 64)
                if code<300:self.billing_event(t['call'],'connected')
                else:
                    self.billing_event(t['call'],'未接通')
                    relay=self.media_relays.pop(t['call'],None)
                    if relay:relay.close()
                if code<300 and m.get('contact'):
                    try:d['b_uri']=uri(m.get('contact'))
                    except ValueError:pass
            if d and method=='INVITE' and t.get('reinvite') and 200<=code<300:
                side='a' if t['source'].key==d['a'].key else 'b';other='b' if side=='a' else 'a'
                for field, msg in ((side+'_uri',t['request']),(other+'_uri',m)):
                    if msg.get('contact') and not (field=='a_uri' and d.get('origin_trunk')):
                        try:d[field]=uri(msg.get('contact'))
                        except ValueError:pass
            if d and method=='BYE' and (code<300 or code==481):self.drop_dialog(t['call'],code<300)
            if method in ('INVITE','BYE','MESSAGE'):
                self.history.append({'call_id':t['call'],'method':method,'status':code,'time':time.time()});self.history=self.history[-500:]

class _UDP(socketserver.UDPServer):
    allow_reuse_address=False
    max_packet_size=65535
    def service_actions(self):
        with self.core.lock:self.core.cleanup()
class _TCP(socketserver.ThreadingTCPServer):
    daemon_threads=True;block_on_close=False;allow_reuse_address=__import__('os').name!='nt'
    def __init__(self,*args,context=None,**kw):self.context=context;self.slots=threading.BoundedSemaphore(32);self.connections=set();self.connection_lock=threading.Lock();super().__init__(*args,**kw)
    def server_bind(self):
        if __import__('os').name=='nt' and hasattr(socket,'SO_EXCLUSIVEADDRUSE'):
            self.socket.setsockopt(socket.SOL_SOCKET,socket.SO_EXCLUSIVEADDRUSE,1)
        super().server_bind()
    def service_actions(self):
        with self.core.lock:self.core.cleanup()
    def process_request(self,request,address):
        if not self.core.permitted(address[0]) or not self.slots.acquire(False):return self.shutdown_request(request)
        super().process_request(request,address)
    def process_request_thread(self,request,address):
        try:super().process_request_thread(request,address)
        finally:self.slots.release()
class _Datagram(socketserver.BaseRequestHandler):
    def handle(self):
        data,sock=self.request;p=Peer('UDP',self.client_address,lambda b:sock.sendto(b,self.client_address));self.server.core.receive(p,data)
class _Stream(socketserver.BaseRequestHandler):
    def handle(self):
        conn=self.request;conn.settimeout(3);peer=None;server=self.server
        with server.connection_lock:server.connections.add(conn)
        try:
            if server.context:
                raw=conn;conn=server.context.wrap_socket(raw,server_side=True)
                with server.connection_lock:server.connections.discard(raw);server.connections.add(conn)
            send_lock=threading.Lock()
            def send(b):
                with send_lock:conn.sendall(b)
            peer=Peer('TLS' if server.context else 'TCP',self.client_address,send,secrets.token_hex(12));buf=b''
            while not server.stopping.is_set():
                try:data=conn.recv(8192)
                except socket.timeout:continue
                if not data:break
                buf+=data
                while buf.startswith(b'\r\n'):buf=buf[2:]
                while b'\r\n\r\n' in buf:
                    head,_,rest=buf.partition(b'\r\n\r\n');lengths=re.findall(br'(?im)^(?:content-length|l)\s*:\s*(\d+)\s*\r?$',head)
                    if len(lengths)!=1:raise ValueError('stream Content-Length required')
                    size=int(lengths[0]);total=len(head)+4+size
                    if total>MAX_PACKET:raise ValueError('stream too large')
                    if len(rest)<size:break
                    server.core.receive(peer,buf[:total]);buf=buf[total:]
                if len(buf)>MAX_PACKET:break
        except (OSError,ValueError):pass
        finally:
            if peer:server.core.disconnected(peer)
            with server.connection_lock:server.connections.discard(conn);server.connections.discard(self.request)
            conn.close()

class SipServer:
    def __init__(self,core,host='127.0.0.1',port=5060,transports=('UDP','TCP'),tls_port=5061,certificate='',private_key='',advertise=''):
        address=signal_ip(host,bind=True);host=str(address)
        self.family=socket.AF_INET6 if address.version==6 else socket.AF_INET
        self.core=core;self.host=host;self.port=int(port);self.transports=tuple(dict.fromkeys(transports));self.tls_port=int(tls_port);self.certificate=certificate;self.private_key=private_key;self.advertise=advertise or host;self.servers=[];self.threads=[];self.maintenance_stop=threading.Event();self.maintenance_thread=None;self.trunk_streams=[]
        if not self.transports or not set(self.transports)<= {'UDP','TCP','TLS'}:raise ValueError('传输协议无效')
        if any(v['enabled'] and v.get('transport','UDP') not in self.transports for v in self.core.trunks.values()):raise ValueError('中继需要启用对应的服务端传输协议')
        if ':' in self.advertise:
            if signal_ip(self.advertise).version!=address.version:raise ValueError('SIP advertised address family mismatch')
        elif not re.fullmatch(r'[A-Za-z0-9.-]+',self.advertise) or self.advertise=='0.0.0.0':raise ValueError('请配置实际可达的服务端地址')
        else:
            try: advertised=ipaddress.ip_address(self.advertise)
            except ValueError: advertised=None
            if advertised and advertised.version!=address.version:raise ValueError('SIP advertised address family mismatch')
        if any(v['enabled'] and ipaddress.ip_address(v['host']).version!=address.version for v in self.core.trunks.values()):raise ValueError('Fixed trunk signaling address family must match listener')
    def start(self):
        if self.servers:raise RuntimeError('服务已启动')
        try:
            for mode in self.transports:
                ctx=None
                if mode=='TLS':
                    ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER);ctx.minimum_version=ssl.TLSVersion.TLSv1_2;ctx.load_cert_chain(self.certificate,self.private_key)
                port=self.tls_port if mode=='TLS' else self.port
                base=_UDP if mode=='UDP' else _TCP
                cls=type('Family'+base.__name__,(base,),{'address_family':self.family})
                s=cls((self.host,port),_Datagram,bind_and_activate=False) if mode=='UDP' else cls((self.host,port),_Stream,context=ctx,bind_and_activate=False)
                try:
                    if self.family==socket.AF_INET6:s.socket.setsockopt(socket.IPPROTO_IPV6,socket.IPV6_V6ONLY,1)
                    s.server_bind();s.server_activate()
                except BaseException:s.server_close();raise
                s.core=self.core;s.stopping=threading.Event();self.servers.append(s);self.core.routes[mode]=hostport(self.advertise,s.server_address[1])
                if mode=='UDP':self.core.trunk_sender=s.socket.sendto
            for s in self.servers:
                t=threading.Thread(target=s.serve_forever,kwargs={'poll_interval':.1},daemon=True);t.start();self.threads.append(t)
            self.maintenance_stop.clear()
            from .trunk_stream import TrunkStream
            for v in self.core.trunks.values():
                if v["enabled"] and v.get("transport","UDP")!="UDP":
                    worker=TrunkStream(self.core,v);self.trunk_streams.append(worker);worker.start()
            def maintain():
                while not self.maintenance_stop.is_set():
                    self.core.probe_tick()
                    self.maintenance_stop.wait(.25)
            self.maintenance_thread=threading.Thread(target=maintain,daemon=True);self.maintenance_thread.start()
        except Exception:
            self.stop();raise
        return {mode:s.server_address[1] for mode,s in zip(self.transports,self.servers)}
    def stop(self):
        self.maintenance_stop.set()
        if self.maintenance_thread:self.maintenance_thread.join(2);self.maintenance_thread=None
        # Keep transports alive for bounded best-effort authenticated deregistration.
        with self.core.lock:
            if self.core.voice_gateway:self.core.voice_gateway.stop(self.core)
            regs=list(self.core.registrations.items())
            for name,reg in regs:
                route,sender=self.core.trunk_link(name)
                if route and sender:reg.unregister(self.core.clock(),route,sender)
        deadline=time.monotonic()+1.5
        while time.monotonic()<deadline:
            with self.core.lock:
                if not any(reg.pending for _,reg in regs):break
                for name,reg in regs:
                    route,sender=self.core.trunk_link(name)
                    if route and sender:reg.tick(self.core.clock(),route,sender)
            time.sleep(.025)
        for worker in self.trunk_streams:worker.close()
        self.trunk_streams.clear()
        for i,s in enumerate(self.servers):
            s.stopping.set()
            if i<len(self.threads):s.shutdown()
            if hasattr(s,'connections'):
                with s.connection_lock:
                    for c in list(s.connections):
                        try:c.shutdown(socket.SHUT_RDWR)
                        except OSError:pass
            s.server_close()
        for t in self.threads:t.join(2)
        self.servers.clear();self.threads.clear()
        with self.core.lock:
            for call in list(self.core.billing_calls):self.core.billing_event(call,'服务停止待核对',False)
            for call in list(self.core.archive_dialogs):self.core.archive_end(call,False,'server_stopped')
            for _,ident in self.core.archive_requests.values():self.core.archive_action('finish',ident,'server_stopped',False)
            if self.core.sms_inbound:self.core.sms_inbound.expire(self.core,stop=True)
            self.core.archive_requests.clear()
            self.core.bindings.clear();self.core.dialogs.clear();self.core.transactions.clear();self.core.cache.clear();self.core.nonces.clear();self.core.trunk_sender=None;self.core.stream_peers.clear();self.core.routes.clear();self.core.probes.clear();self.core.health.clear()
            from .trunk_registration import Registration
            self.core.registrations={n:Registration(v) for n,v in self.core.trunks.items() if v.get('register_user') and v['enabled']}
