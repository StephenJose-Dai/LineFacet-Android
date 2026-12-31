"""Independent Linefacet softphone. GPL-3.0; protocol modules from Linefacet 080935."""
import datetime as dt
import json
import os
import queue
import random
import re
import shutil
import sqlite3
import struct
import threading
import time
import uuid
from array import array
from pathlib import Path
import blocking
from vault import RecordingWriter, recover
from app.sip import SipClient, RtpMediaSession, CallCancelled, HoldUncertain
from app.sip_early_playback import EarlyPlayback
from app.video_h264 import VideoSession
from app.conference import UpgradeRequired, extensions, target as conference_target, action as conference_body


def now(): return dt.datetime.now().astimezone().isoformat(timespec='seconds')

def short_number(peer):return re.sub(r'(?i)^sips?:','',peer or '').split('@')[0]
class History:
    """Calls and messages. On disk each record is encrypted under its own id; the readable text is only kept in memory."""
    def __init__(self, root, vault):
        self.root=Path(root); self.root.mkdir(parents=True,exist_ok=True);self.vault=vault;self.unreadable=0;self.unsaved=False;self.warn=lambda s:None
        self.db=sqlite3.connect(self.root/'history.sqlite3',check_same_thread=False)
        self.lock=threading.RLock();self.refuse_text=lambda sender,body:'';self.text={}
        with self.lock:
            self.db.execute('PRAGMA secure_delete=ON')
            with self.db:self.db.execute('CREATE TABLE IF NOT EXISTS records(id TEXT PRIMARY KEY, kind TEXT, data TEXT)')
            self._load()
        for row in self.every('call'):
            if row.get('end'):continue
            if row.get('recording'):
                try:Recording.recover(row['recording'],self.vault)
                except Exception:pass
            self.update(row['id'],end=now(),state='上次程序异常退出（状态待核对）')
    def _load(self):
        """Also encrypts what versions before 26.12.270032 stored as plain text."""
        plain=0
        with self.db:
            for ident,kind,data in self.db.execute('SELECT id,kind,data FROM records ORDER BY rowid').fetchall():
                if data.startswith('{'):
                    self.text[ident]=(kind,data);sealed=self._seal(ident,data)
                    if sealed:self.db.execute('UPDATE records SET data=? WHERE id=?',(sealed,ident));plain+=1
                else:
                    try:self.text[ident]=(kind,self.vault.open('record:'+ident,data))
                    except Exception:self.unreadable+=1
        if plain:self.db.execute('VACUUM') # leaves no copy in unused pages
    def _seal(self,ident,text):
        """None when the key is not available: the record then stays in memory only, never as plain text, and the call goes on."""
        try:return self.vault.seal('record:'+ident,text)
        except Exception as e:
            if not self.unsaved:self.unsaved=True;self.warn(f'记录无法加密保存：{e}')
    def put(self,kind,**data):
        ident=uuid.uuid4().hex;data['id']=ident
        if not data.get('time'):data['time']=now()   # a late message keeps the time it was sent (X-LineFacet-Time)
        text=json.dumps(data,ensure_ascii=False)
        with self.lock,self.db:
            self.text[ident]=(kind,text);sealed=self._seal(ident,text)
            if sealed:self.db.execute('INSERT INTO records VALUES(?,?,?)',(ident,kind,sealed))
        return ident
    def update(self,ident,**data):
        with self.lock,self.db:
            if ident not in self.text:return
            kind,text=self.text[ident];obj=json.loads(text);obj.update(data);text=json.dumps(obj,ensure_ascii=False);self.text[ident]=(kind,text)
            sealed=self._seal(ident,text)
            if sealed:self.db.execute('UPDATE records SET data=? WHERE id=?',(sealed,ident))
    def every(self,kind,limit=None):
        """Newest first."""
        with self.lock:
            out=[]
            for k,text in reversed(self.text.values()):
                if k==kind:
                    out.append(json.loads(text))
                    if len(out)==limit:break
            return out
    def rows(self,kind):return self.every(kind,1000)
    def delete(self,idents,recording_only=False,keep=None):
        """Removes records of this phone, or only their recordings. keep: the call in progress. Returns the number removed."""
        removed=0;root=(self.root/'recordings').resolve()
        with self.lock,self.db:
            for ident in idents:
                if ident not in self.text or ident==keep:continue
                path=json.loads(self.text[ident][1]).get('recording')
                if path and Path(path).resolve().parent==root:shutil.rmtree(path,ignore_errors=True)
                if recording_only:
                    if path:self.update(ident,recording='')
                else:self._forget(ident)
                removed+=1
        return removed
    def _forget(self,ident):del self.text[ident];self.db.execute('DELETE FROM records WHERE id=?',(ident,))
    # Interface required by the original SIP MESSAGE engine.
    def begin(self,method,call_id,account,source,destination,**kw):
        text=kw.get('body',b'').decode('utf-8',errors='replace');direction=kw.get('direction','')
        ctype=(kw.get('content_type') or '')
        # File messages (application/vnd.linefacet.file+json): keep the parsed file info so the UI can
        # render a file bubble, and show friendly text instead of raw JSON.
        file_meta=None
        if 'vnd.linefacet.file+json' in ctype.lower():
            try:
                import json as _json;d=_json.loads(text)
                file_meta={k:d[k] for k in ('id','name','kind','mime','size','duration','preview','state','width','height') if k in d}
                text='[文件] '+str(file_meta.get('name') or file_meta.get('kind') or '文件')
            except Exception:file_meta=None
        why=self.refuse_text(source,text) if direction=='呼入' else ''
        if why:return self.put_blocked('blocked_message',why,source=source,target=destination,direction=direction,account=account,text=text)
        extra={'voicemails':kw['voicemails']} if kw.get('voicemails') else {}
        if kw.get('time'):extra['time']=kw['time']
        if file_meta is not None:extra['file']=file_meta
        return self.put('message',call_id=call_id,account=account,source=source,target=destination,direction=direction,text=text,content_type=ctype,state='等待应答',**extra)
    def put_blocked(self,kind,why,**data):
        """Kept apart from normal records, so nothing rings or notifies. Only the newest are kept."""
        ident=self.put(kind,reason=why,state='已拦截',**data)
        with self.lock,self.db:
            for old in [i for i,(k,_) in self.text.items() if k==kind][:-BLOCKED_KEPT]:self._forget(old)
        return ident
    def response(self,ident,code): self.update(ident,state=f'SIP {code} '+('已受理' if 200<=code<300 else '未受理'),end=now())
    def finish(self,ident,reason,confirmed=False): self.update(ident,state=f'{reason}（状态待核对）' if not confirmed else reason,end=now())

BLOCKED_KEPT=500

class Recording:
    """Complete call recording: call.wav mixes both sides; uplink.wav and downlink.wav keep each side.
    All are written encrypted, as NAME.wav.nlrec. Their names say nothing about the call.

    All files share one wall-clock timeline. Gaps (hold, packet loss) become silence, so the
    two sides stay aligned. A paused recording resumes in the same file without the pause.
    """
    RATE=8000
    NAMES=('uplink','downlink','call')
    LAG=RATE*2//5      # a side this far behind the clock is filled with silence
    RESUME=RATE//10    # a side silent this long is realigned to the clock when it resumes
    AHEAD=RATE//2      # a side this far ahead (burst after a stall) drops audio
    def __init__(self,root,ident,vault,clock=time.monotonic):
        self.path=Path(root)/'recordings'/ident;self.path.mkdir(parents=True,exist_ok=True)
        self.lock=threading.Lock();self.files={};self.closed=False;self.clock=clock
        self.base=None;self.paused_at=None;self.has_audio=False
        self.length={'uplink':0,'downlink':0};self.fed={'uplink':0,'downlink':0};self.pending={'uplink':bytearray(),'downlink':bytearray()}
        try:
            for name in self.NAMES:self.files[name]=RecordingWriter(self.path/(name+'.wav'),vault,self.RATE)
        except BaseException:self.close();raise
    def file(self,track):return self.path/f'{track}.wav.nlrec'
    @property
    def active(self):return not self.closed and self.paused_at is None
    def feed(self,direction,pcm):
        with self.lock:
            if self.closed or self.paused_at is not None or not pcm:return
            if self.base is None:self.base=self.clock()-len(pcm)/2/self.RATE
            at=self._now();self.has_audio=True
            resumed=at-self.fed[direction]>self.RESUME;self.fed[direction]=at
            if resumed or at-self.length[direction]-len(pcm)//2>self.LAG:self._fill(direction,at-len(pcm)//2)
            if self.length[direction]-at>self.AHEAD:return
            self._append(direction,pcm)
            other='downlink' if direction=='uplink' else 'uplink'
            if at-self.length[other]>self.LAG:self._fill(other,at-self.LAG//2)
            self._mix()
    def pause(self,paused):
        with self.lock:
            if self.closed or paused==(self.paused_at is not None):return
            if paused:self._align();self.paused_at=self.clock()
            else:
                if self.base is not None:self.base+=self.clock()-self.paused_at
                self.paused_at=None
    def _now(self):return int((self.clock()-self.base)*self.RATE)
    def _append(self,direction,pcm):
        self.files[direction].write(pcm);self.pending[direction]+=pcm;self.length[direction]+=len(pcm)//2
    def _fill(self,direction,until):
        missing=until-self.length[direction]
        while missing>0:
            n=min(missing,self.RATE*10);self._append(direction,bytes(n*2));missing-=n
            self._mix()
    def _mix(self):
        up,down=self.pending['uplink'],self.pending['downlink'];n=min(len(up),len(down))
        if not n:return
        a,b=bytes(up[:n]),bytes(down[:n]);del up[:n],down[:n]
        if not any(a):out=b
        elif not any(b):out=a
        else:out=array('h',[max(-32768,min(32767,x+y)) for x,y in zip(array('h',a),array('h',b))]).tobytes()
        self.files['call'].write(out)
    def _align(self):
        end=max(self.length.values())
        for direction in self.length:self._fill(direction,end)
        self._mix()
    def close(self):
        """Finish the files. Returns False, leaving nothing on disk, when no audio was captured."""
        with self.lock:
            if self.closed:return self.has_audio
            try:
                if len(self.files)==3:self._align()
            finally:
                self.closed=True
                for w in self.files.values():
                    try:w.close()
                    except Exception:pass
                self.files.clear()
                if not self.has_audio:shutil.rmtree(self.path,ignore_errors=True)
            return self.has_audio
    @staticmethod
    def recover(path,vault):
        """After the process was killed during a call. WAV files come from versions before 26.12.270032."""
        for f in Path(path).glob('*.nlrec.part'):recover(f,vault)
        for f in Path(path).glob('*.wav'):
            size=f.stat().st_size
            if size<=44:continue
            with open(f,'r+b') as h:
                head=h.read(44)
                if head[:4]!=b'RIFF' or head[36:40]!=b'data':continue
                data=(size-44)&~1
                h.seek(4);h.write(struct.pack('<I',36+data));h.seek(40);h.write(struct.pack('<I',data))

CALL_FAILURES={401:'分机认证失败',403:'服务器不允许这次呼叫',404:'号码不存在',407:'分机认证失败',408:'对方无应答',480:'对方未注册、不在线或暂时无法接听',484:'号码不完整',486:'对方正忙',488:'服务器不接受这次通话的语音设置',503:'服务器或线路暂时不可用',600:'对方正忙',603:'对方已拒接',604:'号码不存在'}
def needs_udp(e,transport):
    """The server connects calls to mobile lines only for phones signed in over UDP."""
    return transport!='UDP' and 'INVITE 失败：488' in str(e) and '｜' not in str(e)
def outcome(e,rang):
    """Which announcement the caller hears (say_*.nlrec). rang: the other side was already ringing."""
    if isinstance(e,TimeoutError):return 'noanswer' if rang else 'line'
    m=re.search(r'INVITE 失败：(\d{3})',str(e));code=int(m[1]) if m else 0
    if '此分机正在' in str(e):return 'line'   # our extension is busy on another device, not the callee
    if code in (408,480,487):return 'noanswer' if rang else 'offline'
    return {486:'busy',600:'busy',603:'declined',404:'invalid',410:'invalid',484:'invalid',604:'invalid',403:'denied'}.get(code,'line')
def call_failure(e):
    m=re.search(r'INVITE 失败：(\d{3})',str(e))
    special=re.search(r'｜(.+)$',str(e))   # conference failures carry their own text (Extensions Only, Conference Full…)
    why=special[1].strip() if special else (CALL_FAILURES.get(int(m[1])) if m else None)
    return f'{why}（SIP {m[1]}）' if why and m else (why or str(e))
EMERGENCY={'110','112','119','120','122','12395','95110','911','999','000','08','118','995','996','997','998'}
def emergency(target):
    return re.sub(r'\D','',re.sub(r'(?i)^sips?:','',target or '').split('@')[0]) in EMERGENCY
def elsewhere_text(kind,device):
    from app.conference import elsewhere_text as text
    return text(kind,device)
def register_first(e):
    """403 Register First: the server took this phone offline (e.g. the minimum version was raised)."""
    return 'INVITE 失败：403' in str(e) and 'register first' in str(e).lower()

PROBE_EVERY=10      # seconds between checks that the server is still there
PROBE_WAIT=3        # unanswered for this long: the registration has to be proven again
RINGBACK_GAP=6      # the network's own ringback counts as present this long after its last sound (450 Hz: 1 s on, 4 s off)
REGISTER_EVERY=45   # also notices a server that restarted quickly and forgot this phone

class Phone(threading.Thread):
    def __init__(self,history,events,backend=None):
        super().__init__(daemon=True);self.history=history;self.events=events;self.backend=backend;self.commands=queue.Queue();self.client=None;self.media=None;self.state='offline';self.call=None;self.recording=None;self.started_at=None;self.config={};self.stop_requested=threading.Event();self.cancel_requested=threading.Event();self.action_lock=threading.Lock();self.last_quality=0;self.last_media_error=None;self.want_mute=False;self.want_record=None;self.network_changed=False;self.last_keepalive=0;self.probing=True;self.unanswered=False;self.location_refused=None;self.early=None;self.ringing_at=None;self.rules={};history.refuse_text=lambda sender,body:blocking.text(self.rules,sender,body);history.warn=lambda s:self.log(s,'error');self.video=None;self.videolink=None;self.incoming_video=False;self.camera_ok=False;self.video_live=False;self.upgrade=None;self.call_target='';self.current_conference=None;self.signed_out='';self.seen_messages=[];self.reset_probe()
    def emit(self,kind,*args): self.events.put((kind,args))
    def log(self,s,level='info'):self.emit('log',level,str(s))
    def trace(self,arrow,data):
        """For the debug level. Only the first line of a SIP message: never credentials, message texts or audio."""
        line=bytes(data[:300]).split(b'\r\n')[0].decode('utf-8','replace').strip()
        if line:self.log(f'{arrow} {line}','debug')
    def status(self,state,detail=''):
        if state!=self.state:self.log(f'状态 {self.state} → {state}'+(f'：{detail}' if detail else ''))
        self.state=state;self.emit('state',state,detail)
    def submit(self,name,*args):
        if name=='dial':
            with self.action_lock:self.cancel_requested.clear()
        if name in ('hangup','shutdown'):
            with self.action_lock:
                self.cancel_requested.set()
                if self.client and self.client.dialing:self.client.request_cancel()
            if name=='shutdown':self.stop_requested.set()
        # While a call is being set up this thread is busy, so choices made now are kept for the answer.
        if name=='mute':self.want_mute=bool(args[0])
        if name=='record' and self.call and self.state!='active':
            self.want_record=bool(args[0]);recording=self.recording
            if recording:recording.pause(not self.want_record)
            return
        self.commands.put((name,args))
    def run(self):
        while True:
            try:
                name,args=self.commands.get(timeout=.045)
                if name=='shutdown':
                    self.disconnect();return
                if self.stop_requested.is_set():continue
                getattr(self,name)(*args)
            except queue.Empty:pass
            except Exception as e:self.log(f'操作 {name} 失败：{e}','error');self.emit('error',str(e))
            if not self.stop_requested.is_set():
                try:self.poll()
                except Exception as e:
                    self.log(f'信令异常：{e}','error')
                    if self.call:self.finish('信令中断，远端状态待核对')
                    if self.client:
                        self.client.close();self.client.dialog=None;self.client.retry_at=time.monotonic()+2
                    self.status('offline','连接中断；已成功注册过的账户将重试')
    def connect(self,cfg):
        if self.call:raise RuntimeError('请先结束通话')
        self.disconnect();self.config=cfg.copy();self.rules=cfg.get('block') or self.rules;self.status('registering','正在注册')
        try:
            self.client=SipClient(cfg['host'],cfg['port'],cfg['user'],cfg['password'],domain=cfg['domain'],transport=cfg['transport'],tls_ca=cfg.get('ca') or None,payloads=(0,8),timeout=5,media_advertise_host=cfg.get('media_host',''),media_advertise_port=cfg.get('media_port',0),secure_media=cfg.get('secure',False))
            self.signed_out='';self.client.seen_messages=self.seen_messages;self.client.login_id=cfg.get('login_id','')
            self.client.communication_archive=self.history;self.client.trace=self.trace;self.client.device=cfg.get('device','');self.client.network=cfg.get('network','');self.client.location=cfg.get('location','')
            self.client.video_port_cb=self._add_video_port   # lets the engine accept a mid-call add-video re-INVITE
            result=self.client.register(120);self.upgrade=None;self.probing=True;self.unanswered=False;self.reset_probe();self.status('ready',f"已注册 · {cfg['user']} · {cfg['transport']} · SIP {result['status']}");self.log('REGISTER 成功')
        except UpgradeRequired as e:
            self.version_too_low(e);return
        except OSError as e:
            # Network not ready or server unreachable (e.g. right after boot): keep trying. A refused account is not retried.
            c=self.client
            if not c:self.status('offline','注册失败');raise
            c.close();c.registration_wanted=True;c.retry_at=time.monotonic()+2;c.retry_delay=2
            self.status('offline','连接失败，正在自动重试');self.log(f'注册失败，将自动重试：{e}','warn')
            raise RuntimeError('暂时连不上服务器，正在自动重试') from e
        except Exception:
            if self.client:self.signed_out=self.client.signed_out;self.client.close();self.client=None
            self.status('offline',self.signed_out or '注册失败');raise
    def version_too_low(self,e):
        """Below the server's minimum version: show the update prompt, keep the saved account, stop re-login."""
        self.upgrade=dict(e.info)
        if self.client:self.client.close();self.client.registration_wanted=False;self.client.registered=False
        self.status('offline','版本太低，请更新后再试')
        self.log(f"服务器要求最低版本 {e.info.get('minimum') or '?'}，本机 {e.info.get('current') or '未上报'}；已停止自动登录",'warn')
    def device(self,text):
        """Device details the user agreed to report; empty text stops reporting. Takes effect with an immediate registration."""
        if self.config:self.config['device']=text
        if self.client:self.client.device=text;self.client.refresh_due_at=0
    def report(self,network,location,now=True):
        """Addresses and position for the server, sent with every registration; now: register at once."""
        if self.config:self.config.update(network=network,location=location)
        if self.client:
            self.client.network=network;self.client.location=location
            if not now:return
            if self.call:self.send_location()
            elif self.client.registered:self.client.refresh_due_at=0
    def send_location(self):
        """No registration is possible during a call. A server that does not know this message is asked only once per call."""
        if self.state!='active' or self.location_refused==self.call:return
        try:status=self.client.send_location()
        except Exception as e:self.log(f'通话中位置未送达：{e}','warn');return
        if status is not None and status>=300:self.location_refused=self.call;self.log(f'服务端不支持通话中更新位置（SIP {status}）','warn')
    def block(self,rules):self.rules=rules
    def reset_probe(self):self.probe_sent=None;self.probe_tries=0;self.next_probe=time.monotonic()+PROBE_EVERY;self.next_register=time.monotonic()+(REGISTER_EVERY if self.probing else 15)
    def check(self):
        """Find out now whether the server can still be reached, e.g. when the app is opened."""
        if not self.probing:self.next_register=0
        elif self.probe_sent is None:self.next_probe=0
    def watch_server(self,c):
        """Idle only. Without this a stopped UDP server stays unnoticed until the registration expires."""
        t=time.monotonic()
        if self.probe_sent is None:
            if t>=self.next_register:c.refresh_due_at=0
            elif self.probing and t>=self.next_probe:self.probe_sent=t;self.probe_tries=1;c.send_probe()
        elif c.last_heard>=self.probe_sent:self.probe_sent=None;self.next_probe=t+PROBE_EVERY
        elif t-self.probe_sent>=PROBE_WAIT:
            self.probe_sent=None;self.unanswered=True;c.refresh_due_at=0;self.status('registering','服务器没有回应，正在重新确认')
        elif t-self.probe_sent>=self.probe_tries:self.probe_tries+=1;c.send_probe()
    def reconnect(self):
        """The network changed: the old socket and registered address are stale, so register again now."""
        c=self.client
        if not c or not c.registration_wanted:return
        if self.call:self.network_changed=True;return
        self.network_changed=False;c.close();c.retry_at=0;c.retry_delay=2
        self.status('registering','网络已变化，正在重新连接');self.log('网络已变化，重新注册')
    def disconnect(self):
        if self.call:
            try:self.hangup()
            except Exception as e:self.log(str(e),'warn');self.finish('断开连接，远端状态待核对')
        c=self.client;self.client=None
        if c:
            try:
                if c.registered:c.unregister()
            except Exception as e:self.log('注销未确认：'+str(e),'warn')
            finally:c.close()
        self.config={};self.status('offline','未注册')
    def require_ready(self):
        if not self.client or not self.client.registered or self.call or self.state!='ready':raise RuntimeError('请先注册并结束当前呼叫')
    def require_registered(self):
        """Messages also go out during a call (server doc 多设备登录 §6)."""
        if not self.client or not self.client.registered:raise RuntimeError('请先注册')
    def other_call(self):
        """Name of the device of this extension that is in a call ('' = unknown), or None."""
        return getattr(self.client,'other_call',None) if self.client and self.client.registered else None
    def reserve(self):
        p=int(self.config.get('rtp',0))
        if p:return p,self.client.reserve_media(p)
        for _ in range(40):
            p=random.randrange(20000,50000,2)
            try:return p,self.client.reserve_media(p)
            except OSError:continue
        raise RuntimeError('没有可用的 RTP/RTCP 端口对')
    def begin_call(self,direction,target,cid=''):
        self.want_mute=False;self.want_record=None;self.call_target=target
        self.call=self.history.put('call',direction=direction,target=target,account=self.config['user'],server=self.config['host'],call_id=cid,state='呼叫中',duration=0)
        self.emit('refresh');self.emit('peer',target);self.started_at=None
        if self.config.get('record'):
            try:self.start_recording()
            except Exception as e:self.log(f'录音创建失败：{e}','error');self.recording=None
    def start_recording(self):
        self.recording=Recording(self.history.root,self.call,self.history.vault);self.history.update(self.call,recording=str(self.recording.path))
    def record(self,on):
        """Start, pause or resume recording of the current call; one file per call."""
        if self.state!='active' or not self.media:raise RuntimeError('接通后才能录音')
        if on and not self.recording:
            self.start_recording();self.media.pcm_sink=self.recording.feed
        elif self.recording:self.recording.pause(not on)
        self.log('录音已开始' if on else '录音已停止')
    def autorecord(self,on):
        """Applies from the next call; no new registration needed."""
        if self.config:self.config['record']=bool(on)
    def open_media(self,d,p,res):
        m=d['media'];c=self.config
        self.media=RtpMediaSession(m['host'],m['port'],c.get('input'),c.get('output'),sound_backend=self.backend,local_port=p,payload_type=m['payload_type'],allowed_payloads=m['negotiated_payloads'],rtcp_port=m.get('rtcp_port'),rtcp_host=m.get('rtcp_host'),secure_keys=(m['local_key'],m['remote_key']) if self.client.secure_media else None,reservation=res,echo_reduction=c.get('echo',False))
        if self.recording:self.media.pcm_sink=self.recording.feed
        self.media.set_microphone_mute(self.want_mute);self.media.start();self.last_media_error=None;self.started_at=time.monotonic();self.history.update(self.call,call_id=d['call_id'],state='已接通',connected=now());self.status('active',f"已接通 · {'PCMU' if m['payload_type']==0 else 'PCMA'} · RTP {p}");self.emit('refresh')
        if self.want_record and not (self.recording and self.recording.active):
            try:self.record(True)
            except Exception as e:self.log(f'录音创建失败：{e}','error');self.emit('detail','录音启动失败')
    @property
    def ringback(self):
        """True while the other side rings and the network sends no audible tone, so the phone has to play one."""
        at,early=self.ringing_at,self.early
        if self.state!='dialing' or at is None or time.monotonic()<at or self.cancel_requested.is_set():return False
        heard=early.heard_at if early else None
        return heard is None or time.monotonic()-heard>RINGBACK_GAP
    def video_ready(self):
        """True when the account can negotiate H.264 video (the server decides per call whether it is an
        extension-to-extension call and may answer m=video 0). ICE/STUN/TURN video is not supported."""
        c=self.client
        try:return bool(c and c.registered and c._video_allowed())
        except Exception:return False
    def _vsrc(self):
        """One encoded H.264 access unit from MediaCodec (Annex B) with its presentation time, or None."""
        if not self.videolink:return None
        au=self.videolink.encodedFrame()
        return (bytes(au),self.videolink.encodedPts()) if au else None
    def _open_video_port(self):
        """Reserve the video RTP/RTCP socket pair before INVITE/answer so the port goes into the SDP. Returns the port, or None."""
        if not self.video_ready():return None
        try:self.video=VideoSession();return self.video.port
        except Exception as e:self.log(f'视频端口分配失败：{e}','warn');self.video=None;return None
    def _add_video_port(self):
        """Provide a video port so the engine can accept a mid-call add-video re-INVITE — only when the camera is
        available (permission granted) and we have no video yet."""
        if not self.camera_ok or self.video is not None or not self.video_ready():return None
        self.video_front=True;return self._open_video_port()
    def _begin_video(self,d):
        """After the dialog is confirmed, stream H.264 to the peer's video address. The camera encoder and
        decoder run in the UI (fed through VideoLink); here we only move RTP, SRTP and RTCP keyframe asks."""
        v=d.get('video') if isinstance(d,dict) else None
        if not v or v.get('disabled') or self.video is None or self.videolink is None:self._drop_video();return
        try:
            lk=d.get('video_local_key')
            secure=(lk,v['remote_key']) if v.get('secure') and lk and v.get('remote_key') else None
            self.video.start(v,source=self._vsrc,sink=self.videolink.decode,keyframe_request=self.videolink.forceKeyframe,secure=secure)
            self.video.request_keyframe()   # spec §5: ask the peer for a keyframe right after connecting
            self.video_live=True;self.log('视频通话已建立')
        except Exception as e:
            self.log(f'视频启动失败，转为语音：{e}','warn');self._drop_video()
    def _drop_video(self):
        self.video_live=False
        vs,self.video=self.video,None
        if vs:
            try:vs.close()
            except Exception:pass
        if self.videolink:
            try:self.videolink.clear()
            except Exception:pass
    def dial(self,target,place='',video=False,conference=False):
        """place: a geo: URI, only for emergency numbers. conference: target is 1202*1203*… (or a meet-/room number)."""
        self.require_ready();target=target.strip()
        other=self.other_call()
        if other is not None and not emergency(target):
            # the extension is in a call on another device; emergency numbers are never held back here
            raise RuntimeError(f"此分机正在 {other or '其他设备'} 上通话，本机暂时不能拨打")
        if conference:
            if not re.fullmatch(r'[0-9]{2,8}(?:\*[0-9]{2,8}){0,999}|[A-Za-z0-9._-]{1,64}',target):raise ValueError('只能邀请分机')
        elif not re.fullmatch(r'(?:[A-Za-z0-9_.+*#-]{1,64}|sip:[A-Za-z0-9_.+*#-]{1,64}@[A-Za-z0-9_.:\[\]-]{1,255})',target):raise ValueError('被叫号码或 SIP URI 格式错误')
        # With conferences on, an extension call also asks for the member list, so a fixed room (e.g. 9001)
        # or a rejoin (meet-…) shows its members. Outside numbers never carry it.
        caps=self.client.conference_caps
        conference=bool(conference or (caps and re.fullmatch(r'[0-9]{2,8}|meet-[A-Za-z0-9._-]{1,59}',target)))
        self.begin_call('呼出',target);self.early=None;self.ringing_at=None;self.status('dialing','正在拨号');res=None;early=None
        self.video=None;self.video_front=True;vp=self._open_video_port() if video else None
        try:
            p,res=self.reserve()
            if self.client._video_allowed():early=EarlyPlayback(res,self.config.get('output'),self.client.payloads,backend=self.backend,pcm_sink=(lambda pcm:self.recording.feed('downlink',pcm)) if self.recording else None);self.early=early
            def provisional(code,h,b,peer):
                if code<200:self.emit('detail',f'SIP {code} '+{100:'正在处理',180:'对方振铃',183:'早期媒体'}.get(code,''))
                if self.cancel_requested.is_set():self.client.request_cancel()
                if early:early.response(code,h,b,peer)
                # Audio promised with 183 gets a moment to arrive before a tone of our own starts.
                if 180<=code<200 and self.ringing_at is None:self.ringing_at=time.monotonic()+(1.5 if early and early.thread else 0)
            if self.cancel_requested.is_set():raise CallCancelled('呼叫已取消')
            self.client.place=place
            d=self.client.invite(target,p,timeout=65,video_port=vp,provisional_callback=provisional,call_id_callback=lambda cid:self.history.update(self.call,call_id=cid),conference=conference)
            if early:early.close()
            if self.cancel_requested.is_set():self.client.hangup();raise CallCancelled('呼叫已取消')
            self.open_media(d,p,res)
            if self.video:self._begin_video(d)
        except Exception as e:
            if isinstance(e,OSError) and self.client:self.client.refresh_due_at=0
            if '｜' in str(e):self.emit('error',call_failure(e))   # conference refusals: say why (会议已结束, 人数已满…)
            if register_first(e) and self.client:
                # Taken offline by the server: register again now, which brings the update prompt if that is why.
                c=self.client;c.registered=False;c.registration_wanted=True;c.retry_at=0
            if not isinstance(e,CallCancelled) and not needs_udp(e,self.config.get('transport','UDP')):self.emit('outcome',{'id':self.call,'peer':target,'say':outcome(e,self.ringing_at is not None)})
            self.abort_call(e)
            if not isinstance(e,CallCancelled):self.log(f"呼叫失败：{e} · {self.config.get('transport','')} · 本机 {self.client.local_host if self.client else ''} · 语音地址 {self.client.seen_host or self.client.local_host if self.client else ''}",'warn')
        finally:
            if early:early.close()
            if res:res.close()
    def answer(self,video=False):
        if self.state!='ringing':raise RuntimeError('没有待接来电')
        res=None;self.video=None;self.video_front=True
        vp=self._open_video_port() if (video and self.incoming_video) else None
        try:
            p,res=self.reserve();d=self.client.answer_incoming(p,video_port=vp);self.open_media(d,p,res)
            if self.video:self._begin_video(d)
        except Exception as e:self.abort_call(e);raise
        finally:
            if res:res.close()
    def abort_call(self,e):
        udp=needs_udp(e,self.config.get('transport','UDP'));reason='已取消' if isinstance(e,CallCancelled) else '呼叫失败：'+('服务器要求使用 UDP 通话（SIP 488）' if udp else call_failure(e))
        if udp:self.emit('needs_udp',time.time())
        c=self.client
        try:
            if c and c.pending_incoming:c.reject_incoming(480,"Temporarily Unavailable")   # after 180, 486 would count as declined on every device
            if c and getattr(c,'dialog',None):c.hangup()
            elif isinstance(e,(TimeoutError,OSError)):reason+='（远端状态待核对）'
        except Exception:
            reason+='（结束信令未确认）';c.close();c.dialog=None;c.retry_at=time.monotonic()+2
        self.finish(reason)
    def hangup(self):
        if not self.call:return
        c=self.client;reason='本端挂断'
        try:
            if c.pending_incoming:c.reject_incoming(603,'Decline','rejected');reason='已拒接'
            elif getattr(c,'dialog',None):c.hangup()
            else:reason='呼叫已结束'
        except Exception as e:
            reason='挂断未确认：'+str(e);c.close();c.dialog=None;c.retry_at=time.monotonic()+2;self.log(reason,'warn')
        finally:self.finish(reason)
    def finish(self,reason):
        self._drop_video();self.incoming_video=False
        if self.media:
            try:self.media.close()
            except Exception as e:self.log('媒体关闭异常：'+str(e),'error')
            self.media=None
        if self.recording:
            try:
                if not self.recording.close():self.history.update(self.call,recording='')
            except Exception as e:self.log('录音关闭异常：'+str(e),'error')
            self.recording=None
        if self.call:self.history.update(self.call,state=reason,end=now(),duration=int(time.monotonic()-self.started_at) if self.started_at is not None else 0)
        conf=self.conference_info() or self.current_conference;self.current_conference=None
        if conf and self.call:self.history.update(self.call,conference=conf.get('id',''),conference_room=conf.get('room',''))
        if self.client:self.client.conference_roster=None
        self.call=None;self.started_at=None;self.call_target='';self.emit('refresh');self.emit('peer','');self.status('ready' if self.client and self.client.registered else 'offline',reason)
        if self.network_changed:self.commands.put(('reconnect',()))
    def messages(self,targets,text,request_id):
        """One text to several people, one after the other, so that calls and new messages are still noticed in between."""
        self.commands.put(('send_next',({'left':list(targets),'total':len(targets),'failed':[],'text':text,'request':request_id},)))
    def send_next(self,job):
        target=job['left'].pop(0);ok=False
        try:
            try:self.require_registered()
            except Exception:
                # Kept in the conversation, so that it can be sent again.
                self.history.put('message',call_id='',account=self.config.get('user',''),source=self.config.get('user',''),target=target,direction='呼出',text=job['text'],state='未发送：'+('通话中' if self.call else '未连接服务器'),end=now());raise
            code=self.client.send_message(target,job['text']);ok=200<=code<300;self.log(f'MESSAGE SIP {code}')
        except Exception as e:
            self.log(f'短信发送失败：{e}','warn')
            if isinstance(e,OSError) and self.client:self.client.refresh_due_at=0
        if not ok:job['failed'].append(target)
        self.emit('message_result',{'request':job['request'],'done':job['total']-len(job['left']),'total':job['total'],'finished':not job['left'],'failed':list(job['failed'])});self.emit('refresh')
        if job['left']:self.commands.put(('send_next',(job,)))
    def message(self,target,text,request_id=None):
        try:
            self.require_registered();code=self.client.send_message(target,text)
            ok=200<=code<300
            detail=f'SIP {code} '+('已受理' if ok else '未受理')
            self.log('MESSAGE '+detail)
            if request_id:self.emit('message_result',{'request':request_id,'ok':ok,'detail':detail})
        except Exception as exc:
            if isinstance(exc,OSError) and self.client:self.client.refresh_due_at=0
            if request_id:self.emit('message_result',{'request':request_id,'ok':False,'detail':'发送失败，状态待核对：'+str(exc)})
            raise
        finally:self.emit('refresh')
    def file(self,target,file_id,meta=None,request_id=None):
        """Send a file message referencing an already-uploaded file id (Java handled the HTTP upload).
        `meta` is optional display info (name/kind/size) for the local sent bubble only."""
        try:
            self.require_ready();code=self.client.send_file(target,file_id,meta)
            ok=200<=code<300
            detail=f'SIP {code} '+('已受理' if ok else '未受理')
            self.log('FILE '+detail)
            if request_id:self.emit('message_result',{'request':request_id,'ok':ok,'detail':detail})
        except Exception as exc:
            if isinstance(exc,OSError) and self.client:self.client.refresh_due_at=0
            if request_id:self.emit('message_result',{'request':request_id,'ok':False,'detail':'发送失败，状态待核对：'+str(exc)})
            raise
        finally:self.emit('refresh')
    def file_service(self):
        return self.client.file_service if self.client else ''
    def log_quality(self,q):
        if int(time.monotonic())%10==0:self.log('通话质量 '+json.dumps(q,ensure_ascii=False,default=str),'debug')
    def dtmf(self,digit):
        if self.state!='active':return
        r=self.client.send_dtmf(digit);self.log(f"通话按键 · SIP {r['status']}",'debug') # not which key: it may be part of a password
    def mute(self,v):
        if self.media:self.media.set_microphone_mute(v)
    def speaker(self,v):
        if self.media:self.media.set_speaker_mute(v)
    def volume(self,v):
        if self.media:self.media.set_volume(v)
    def add_video(self,request_id=None):
        """Upgrade the current voice call to video (re-INVITE). A failure keeps the call on audio."""
        if self.state!='active' or not self.client or not getattr(self.client,'dialog',None):
            self.log('当前无法开启视频：没有已接通的通话','warn');return
        if self.video:return
        if not self.video_ready():self.emit('detail','当前通话不支持视频（需分机互打）');return
        vp=self._open_video_port()
        if not vp:self.emit('detail','视频端口分配失败');return
        try:
            d=self.client.dialog;self.video_front=True
            if self.client.add_video(vp) and d.get('video'):self._begin_video(d);self.emit('detail','视频已开启')
            else:self._drop_video();self.emit('detail','对方未接受视频')
        except Exception as e:
            self._drop_video();self.log(f'开启视频失败：{e}','warn');self.emit('detail','开启视频失败')
    def camera(self,on,request_id=None):
        """Told by the app whether the camera permission is granted, so the engine may accept an incoming add-video."""
        self.camera_ok=bool(on)
    def drop_video(self,request_id=None):
        """Downgrade the current video call back to audio (re-INVITE). Local video is always torn down."""
        if self.state!='active' or not self.client or not getattr(self.client,'dialog',None):return
        if not self.video:return
        try:self.client.drop_video()
        except Exception as e:self.log(f'切回语音失败：{e}','warn')
        finally:self._drop_video();self.emit('detail','已切回语音')
    # ---- server-mixed conference (extensions only) ----
    def conference_info(self):
        """The conference of the current or ringing call: {id, owner, room, members[]} or None."""
        c=self.client
        if not c or not self.call:return None
        d=getattr(c,'dialog',None)
        if d:return d.get('conference')
        p=c.pending_incoming
        return p.get('conference') if p else None
    def conference(self,numbers,video=False):
        """Start a conference: one INVITE to 1202*1203*…; the server calls everyone and mixes."""
        c=self.client
        if not c or not c.conference_caps:raise RuntimeError('服务器未开启会议功能')
        caps=c.conference_caps;own=self.config.get('user','')
        nums=[n for n in extensions(numbers) if n!=own]
        if not nums:raise ValueError('请至少选择一个其他分机')
        if caps.get('max') and len(nums)+1>caps['max']:raise ValueError(f"会议最多 {caps['max']} 人（含自己）")
        self.dial(conference_target(nums,own),video=bool(video and caps.get('video')),conference=True)
    def rejoin(self,conference_id,video=False):
        """Back into a running conference after a dropout (only invited extensions may)."""
        self.dial(str(conference_id),video=video,conference=True)
    def conference_add(self,numbers):
        """Add people. In a conference: invite MESSAGE. In a two-party extension call: BYE, wait ~1 s, then
        INVITE peer*new — the server does not turn a two-party call into a conference by itself."""
        nums=extensions(numbers);info=self.conference_info()
        if info:return self._conference_send(info,conference_body('invite',nums),'正在邀请…')
        if self.state!='active' or not self.client or not getattr(self.client,'dialog',None):raise RuntimeError('接通后才能加人')
        try:peer=extensions([short_number(self.call_target)])[0]
        except ValueError:raise ValueError('外线通话不能转为会议')
        video=bool(self.video);c=self.client
        try:c.hangup()
        except Exception as e:self.log(f'转为会议时挂断未确认：{e}','warn')
        self.finish('已转为会议')
        time.sleep(1)
        self.conference([peer]+nums,video=video)
    def conference_mute(self,number,on):
        info=self.conference_info()
        if not info:raise RuntimeError('当前不在会议中')
        self._conference_send(info,conference_body('mute',[number],on),'')
    def conference_remove(self,number):
        info=self.conference_info()
        if not info:raise RuntimeError('当前不在会议中')
        self._conference_send(info,conference_body('remove',[number]),'')
    def conference_end(self):
        info=self.conference_info()
        if not info:raise RuntimeError('当前不在会议中')
        self._conference_send(info,conference_body('end'),'正在结束会议…')
    def _conference_send(self,info,body,note):
        status,why=self.client.conference_action(info['id'],body)
        if why:raise RuntimeError(why)   # shown to the user as an error toast
        if note:self.emit('detail',note)
        self.log(f"会议操作 {body.get('action')}：SIP {status}")
    def hold(self):
        if not self.media:raise RuntimeError('当前无通话')
        try:
            d=self.client.set_hold(not self.client.dialog.get('local_held',False));self.media.set_media_direction(d);self.emit('detail','通话保持' if self.client.dialog.get('local_held') else '通话已恢复')
        except HoldUncertain:self.media.set_media_direction('inactive');raise
    def after_call(self,c):
        """The server signed this device out (another device took over, or the administrator): stop renewing
        and say why — once the current call, if any, is over."""
        if not c or not c.signed_out or self.call:return
        text=c.signed_out;self.signed_out=text;self.client=None;c.registration_wanted=False
        try:c.close()
        except Exception:pass
        self.status('offline',text);self.log(text,'warn');self.emit('error',text)
    def poll(self):
        c=self.client
        if not c:return
        if c.registration_due():
            try:
                result=c.maintain_registration()
                # Registers but never answers probes: this server ignores them, so rely on registering instead.
                if self.unanswered:self.probing=False;self.unanswered=False
                self.reset_probe()
                if result and self.state in ('offline','registering'):self.status('ready','自动重新注册成功')
            except UpgradeRequired as e:
                self.version_too_low(e);return
            except Exception as e:
                self.unanswered=False;self.reset_probe();self.status('offline','连接不上服务器，正在自动重试');self.log(str(e),'warn')
        if c.signed_out and not self.call:self.after_call(c);return
        if not c.registered:return
        if self.call:self.current_conference=self.conference_info() or self.current_conference
        if self.call and c.transport=='UDP' and c.sock and time.monotonic()-self.last_keepalive>=25:
            # RFC 5626 keep-alive during a call; while idle, watch_server() keeps the router mapping open.
            self.last_keepalive=time.monotonic();c.sock.sendto(b'\r\n\r\n',(c.server,c.port))
        if self.media:
            if c.poll_remote_bye():
                where=c.elsewhere;c.elsewhere=None
                self.finish(elsewhere_text(*where) if where else '远端结束或 ACK 超时');self.after_call(c);return
            d=getattr(c,'dialog',None)
            if d:self.media.set_media_direction(d.get('media_direction','sendrecv'))
            # The peer added video mid-call and the engine accepted it (reserving our port): start streaming.
            if d and d.get('video') and self.video is not None and not self.video_live:
                self._begin_video(d);self.emit('detail','对方开启了视频');self.emit('refresh')
            if self.media.last_error and self.media.last_error!=self.last_media_error:self.last_media_error=self.media.last_error;self.log('媒体：'+self.last_media_error,'warn')
            if time.monotonic()-self.last_quality>=1:
                self.last_quality=time.monotonic();q=self.media.quality_snapshot();self.emit('quality',q);self.log_quality(q);self.emit('timer',int(time.monotonic()-self.started_at))
        else:
            if not self.call:self.watch_server(c)
            event=c.poll_incoming()
            if event:
                kind=event['event']
                why=blocking.call(self.rules,event['caller']) if kind=='incoming' else ''
                if why:
                    c.reject_incoming(603,'Decline','blacklist');self.history.put_blocked('blocked_call',why,direction='呼入',target=event['caller'],account=self.config['user'],duration=0)
                    self.emit('refresh');self.log(f"已拦截来电 {short_number(event['caller'])}：{why}")
                elif kind=='incoming':self.incoming_video=bool(event.get('video'));self.begin_call('呼入',event['caller'],c.pending_incoming['request'].get('call-id'));self.status('ringing','有新来电')
                elif kind=='cancelled' and event.get('elsewhere'):
                    # answered or declined on another device of this extension: not a missed call
                    self.finish(elsewhere_text(*event['elsewhere']))
                elif kind in ('cancelled','timeout'):self.finish('对方取消' if kind=='cancelled' else '未接来电')
        self.after_call(c)
        # MESSAGE can also arrive inside another SIP transaction.
