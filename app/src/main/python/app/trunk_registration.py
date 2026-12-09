"""REGISTER transaction for a fixed IPv4 UDP trunk using the actual proxy socket.
Registration is optional; outbound INVITE authentication is handled by the proxy.
"""
import re,secrets
from .sip import parse_digest_challenge,digest_authorization

class Registration:
    def __init__(self,config):
        self.config=config;self.call_id='register-'+secrets.token_hex(16)+'@nexuslink';self.tag=secrets.token_hex(12);self.seq=0
        self.pending=None;self.until=0;self.next=0;self.status='unknown';self.code=None
        self.expiry=config['register_expires'];self.stopping=False;self.transport=config.get('transport','UDP');self.peer_key=None
    def ready(self,now):return now<self.until
    def send(self,now,route,sender,auth=None,attempt=0,expires=None,adjusted=False):
        expires=self.expiry if expires is None else expires
        from .sip_server import Message
        c=self.config;self.seq+=1;branch='z9hG4bKregister'+secrets.token_hex(12)
        uri='sip:'+c['register_domain'];account=f"sip:{c['register_user']}@{c['register_domain']}";contact=f"{'sips' if self.transport=='TLS' else 'sip'}:{c['register_user']}@{route}"
        headers=[('via',f'SIP/2.0/{self.transport} {route};branch={branch};rport'),('from',f'<{account}>;tag={self.tag}'),('to',f'<{account}>'),('call-id',self.call_id),('cseq',f'{self.seq} REGISTER'),('contact',f'<{contact}>'),('expires',str(expires)),('max-forwards','70')]
        if auth:headers.append(auth)
        wire=Message(f'REGISTER {uri} SIP/2.0',headers).wire();address=(c['host'],c['port'])
        self.pending={'branch':branch,'seq':self.seq,'wire':wire,'until':now+8,'retry':now+.5,'interval':.5,'attempt':attempt,'contact':contact,'expires':expires,'adjusted':adjusted}
        try:sender(wire,address)
        except OSError:self.pending=None;self.next=now+15;self.status='down';self.until=0
    def tick(self,now,route,sender):
        if self.pending:
            p=self.pending
            if now>=p['until']:
                self.pending=None;self.status='down';self.next=now+15;self.until=0
            elif self.transport=='UDP' and now>=p['retry']:
                try:sender(p['wire'],(self.config['host'],self.config['port']))
                except OSError:self.pending=None;self.status='down';self.next=now+15;self.until=0;return
                p['interval']=min(4,p['interval']*2);p['retry']=now+p['interval']
            return
        if not self.stopping and now>=self.next:self.send(now,route,sender)
    def unregister(self,now,route,sender):
        if self.stopping:return
        active=self.ready(now)
        self.stopping=True;self.until=0;self.next=float('inf');self.pending=None
        if active:
            self.status='unregistering';self.send(now,route,sender,expires=0)
        else:self.status='down'
    def response(self,peer,msg,now,route,sender):
        from .sip_server import branch,tag
        if msg.get('call-id')!=self.call_id:return False
        p=self.pending;c=self.config
        if not p or now>=p['until'] or peer.transport!=self.transport or peer.address!=(c['host'],c['port']) or (self.peer_key is not None and peer.key!=self.peer_key) or branch(msg)!=p['branch'] or msg.get('cseq')!=f"{p['seq']} REGISTER" or tag(msg.get('from'))!=self.tag:return True
        try:code=int(msg.start.split()[1])
        except (ValueError,IndexError):return True
        if not 200<=code<=699:return True
        self.code=code;self.pending=None
        if code in (401,407) and p['attempt']<2:
            header='www-authenticate' if code==401 else 'proxy-authenticate'
            try:
                challenge=parse_digest_challenge(msg.get(header))
                # UDP permits passive capture: require explicit operator consent and trusted network.
                if any(any(ch in str(challenge.get(k,'')) for ch in '\r\n"\\') for k in ('realm','nonce','opaque')):raise ValueError('invalid challenge')
                auth=digest_authorization(c['register_user'],c['register_secret'],'REGISTER','sip:'+c['register_domain'],challenge)
                self.send(now,route,sender,('authorization' if code==401 else 'proxy-authorization',auth),p['attempt']+1,expires=p['expires'],adjusted=p['adjusted']);return True
            except (ValueError,KeyError):pass
        elif code==423 and p['expires'] and not p['adjusted']:
            try:
                minimum=int(msg.get('min-expires'))
                if not p['expires']<minimum<=3600:raise ValueError('invalid minimum')
                self.expiry=minimum
                self.send(now,route,sender,expires=minimum,adjusted=True);return True
            except (ValueError,TypeError):pass
        elif 200<=code<300:
            if p['expires']==0:
                self.status='unregistered';self.until=0;self.next=float('inf');return True
            try:
                expiry=int(msg.get('expires',str(p['expires'])))
                contacts=msg.values('contact')
                if contacts:
                    from .sip_server import uri as sip_uri
                    own=next((v for v in contacts if sip_uri(v)==p['contact']),None)
                    if own is None:raise ValueError('wrong contact')
                    match=re.search(r';expires=(\d+)',own,re.I)
                    if match:expiry=int(match[1])
                expiry=min(expiry,p['expires'])
                if expiry<=0:raise ValueError('expired')
                self.until=now+expiry;self.next=now+max(1,expiry*.75);self.status='up';return True
            except (ValueError,TypeError):pass
        self.status='down';self.until=0;self.next=now+30;return True
