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
from app.sip import SipClient, RtpMediaSession, CallCancelled, HoldUncertain, RETRY_CODES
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
    def get(self,ident):
        with self.lock:
            t=self.text.get(ident);return json.loads(t[1]) if t else None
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
                file_meta={k:d[k] for k in ('id','name','kind','mime','size','duration','preview','state','width','height','voice','sha256') if k in d}
                text='[语音]' if file_meta.get('voice') else '[文件] '+str(file_meta.get('name') or file_meta.get('kind') or '文件')
                if not kw.get('time') and isinstance(d.get('time'),int) and 1500000000<d['time']<4000000000:
                    kw['time']=dt.datetime.fromtimestamp(d['time']).astimezone().isoformat(timespec='seconds')   # when it was sent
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
    def response(self,ident,code): self.update(ident,state=Phone.sent_detail(code),end=now())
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
        super().__init__(daemon=True);self.history=history;self.events=events;self.backend=backend;self.commands=queue.Queue();self.client=None;self.media=None;self.state='offline';self.call=None;self.recording=None;self.started_at=None;self.config={};self.stop_requested=threading.Event();self.cancel_requested=threading.Event();self.action_lock=threading.Lock();self.last_quality=0;self.last_media_error=None;self.want_mute=False;self.want_record=None;self.network_changed=False;self.last_keepalive=0;self.probing=True;self.unanswered=False;self.location_refused=None;self.early=None;self.ringing_at=None;self.rules={};history.refuse_text=lambda sender,body:blocking.text(self.rules,sender,body);history.warn=lambda s:self.log(s,'error');self.video=None;self.videolink=None;self.incoming_video=False;self.camera_ok=False;self.video_live=False;self.upgrade=None;self.call_target='';self.current_conference=None;self.signed_out='';self.seen_messages=[];self.video_asked=False;self.group_gaps={};self.group_refresh=set();self.purge_files=[];self.video_waiting=False;self.number_kinds={};self.live_in={};self.live_error=None;self.reset_probe()
        from app.datasync import Syncer;self.sync=Syncer(self,str(history.root))   # settings, contacts, calls, messages of this extension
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
        if name=='video_cancel':
            # the phone thread is waiting for the answer to our video request: withdraw it (CANCEL)
            if self.client:self.client.cancel_requested.set()
            return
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
            self.signed_out='';self.client.seen_messages=self.seen_messages;self.client.login_id=cfg.get('login_id','');self.client.group_sink=self._group_in;self.client.location_sink=self._location_in;self.client.status_sink=self._status_in;self.client.register_sink=self.sync.on_register;self.client.settings_sink=self.sync.settings_notice;self.client.sync_sink=self.sync.sync_notice
            self.client.communication_archive=self.history;self.client.trace=self.trace;self.client.device=cfg.get('device','');self.client.network=cfg.get('network','');self.client.location=cfg.get('location','')
            self.client.video_port_cb=self._add_video_port   # lets the engine accept a mid-call add-video re-INVITE
            result=self.client.register(120);self.upgrade=None;self.probing=True;self.unanswered=False;self.reset_probe();self.status('ready',f"已注册 · {cfg['user']} · {cfg['transport']} · SIP {result['status']}");self.log('REGISTER 成功');self.group_sync_due=True;self.outbox_due=True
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
        c=self.client;self.client=None;self.sync.signed_out()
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
        if self.video is not None and not self.video.send_on:return None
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
            self.video.send_on=bool(d.get('video_send'))   # our camera only while we send our picture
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
        # answered with voice, a video call still shows us the caller's picture (we do not show ours)
        vp=self._open_video_port() if self.incoming_video else None
        try:
            p,res=self.reserve();d=self.client.answer_incoming(p,video_port=vp,send_video=bool(video));self.open_media(d,p,res)
            if vp and not d.get('video'):self._drop_video()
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
                # not connected: kept here and sent by itself after login (same Call-ID from now on)
                self.queue_text(target,job['text']);ok=True;raise
            code=self.client.send_message(target,job['text']);ok=self.accepted(code);self.log(f'MESSAGE SIP {code}')
        except Exception as e:
            self.log(f'短信发送失败：{e}','warn')
            if isinstance(e,OSError) and self.client:self.client.refresh_due_at=0
        if not ok:job['failed'].append(target)
        self.emit('message_result',{'request':job['request'],'done':job['total']-len(job['left']),'total':job['total'],'finished':not job['left'],'failed':list(job['failed'])});self.emit('refresh')
        if job['left']:self.commands.put(('send_next',(job,)))
    def message(self,target,text,request_id=None):
        try:
            try:self.require_registered()
            except Exception:
                self.queue_text(target,text)
                if request_id:self.emit('message_result',{'request':request_id,'ok':True,'detail':self.QUEUED})
                self.emit('refresh');return
            code=self.client.send_message(target,text)
            ok=self.accepted(code);detail=self.sent_detail(code)
            self.log('MESSAGE '+detail)
            if request_id:self.emit('message_result',{'request':request_id,'ok':ok,'detail':detail})
        except Exception as exc:
            if isinstance(exc,OSError) and self.client:self.client.refresh_due_at=0
            if request_id:self.emit('message_result',{'request':request_id,'ok':False,'detail':'发送失败，状态待核对：'+str(exc)})
            raise
        finally:self.emit('refresh')
    # ------------------------------------------------------------------ groups (server doc 群组短信, V26.12.311200+)
    def group_rows(self):
        from app.groups import GROUP_ID
        rows=self.history.every('group')
        old=[r['id'] for r in rows if not GROUP_ID.fullmatch(str(r.get('gid') or ''))]
        if old:
            # groups of the old client-side protocol (26.12.270071) are not used any more
            self.history.delete(old);rows=[r for r in rows if r['id'] not in old]
        return rows
    def groups_caps(self):
        """What the server allows (text length, recall minutes, who may create), or None without groups."""
        # groups are for SIP extensions only: an account on an outside number gets no group entry at all
        if not re.fullmatch(r'[0-9]{1,7}',str(self.config.get('user','') or '')):return None
        return getattr(self.client,'groups_caps',None) if self.client and self.client.registered else None
    def _group(self,gid):
        return next((r for r in self.history.every('group') if r.get('gid')==gid),None)
    def _save_info(self,info):
        """Newer server information replaces the stored one (a smaller rev is older)."""
        from app.groups import newer, is_member
        gid=str(info.get('id') or '');row=self._group(gid)
        if not gid:return row
        if row and not newer(row.get('info'),info):return row
        me=info.get('me') if isinstance(info.get('me'),dict) else None
        fields=dict(gid=gid,info=info,name=info.get('name',''),member=is_member(info),dissolved=info.get('state')=='dissolved',quiet=bool(me and me.get('quiet')))
        if row:self.history.update(row['id'],**fields)
        else:self.history.put('group',last_seq=0,**fields)
        self.emit('refresh');return self._group(gid)
    def _last_seq(self,gid):
        row=self._group(gid);return int(row.get('last_seq') or 0) if row else 0
    def _set_last(self,gid,seq):
        row=self._group(gid)
        if row and int(seq or 0)>int(row.get('last_seq') or 0):self.history.update(row['id'],last_seq=int(seq))
    def _group_row(self,gid,seq):
        return next((r for r in self.history.every('message') if r.get('group')==gid and int(r.get('seq') or 0)==int(seq)),None) if seq else None
    @staticmethod
    def _iso(t):
        try:
            t=int(t or 0)
            return dt.datetime.fromtimestamp(t).astimezone().isoformat(timespec='seconds') if 1500000000<t<4000000000 else None
        except (TypeError,ValueError,OverflowError,OSError):return None
    def _archive_group_msg(self,d,mine,*,state='已受理',old=False,row=None):
        from app import groups
        me=self.config.get('user','');gid=d['group'];g=self._group(gid);info=(g or {}).get('info') or {}
        kind=d['kind'];file=d.get('file') if kind=='file' and isinstance(d.get('file'),dict) else None;caption=''
        if d.get('recalled'):text='[已撤回]';file=None
        elif kind=='text':text=str(d.get('text') or '')
        elif kind=='file':
            k=(file or {}).get('kind','')
            text='[语音]' if (file or {}).get('voice') else {'image':'[图片]','video':'[视频]','audio':'[音频]'}.get(k,'[文件] '+str((file or {}).get('name') or '文件'))
            caption=str(d.get('text') or '')
        else:text=groups.event_text(d,lambda n:groups.member_name(info,n) or n)
        mention=not mine and groups.mentions_me(d,me)
        quiet=bool(d.get('quiet')) or bool(g and g.get('quiet'))
        fields=dict(call_id=str(d.get('id') or ''),account=me,source=str(d.get('from') or ''),source_name=str(d.get('name') or ''),target='group:'+gid,
                    direction='呼出' if mine else '呼入',text=text,caption=caption,content_type=groups.TYPE,state=state,group=gid,
                    group_name=str(d.get('group_name') or info.get('name') or '群组'),seq=int(d.get('seq') or 0),mentions=list(d.get('mentions') or []),
                    all=bool(d.get('all')),mention=mention,muted=bool(mine or old or (quiet and not mention)),event=kind=='event',
                    reply=d.get('reply') if isinstance(d.get('reply'),dict) else None,recalled=bool(d.get('recalled')),file=file)
        t=self._iso(d.get('time'))
        if t:fields['time']=t
        if row:self.history.update(row,**fields);return row
        return self.history.put('message',**fields)
    # ---- settings / contacts sync (app/datasync.py): the app hands its own over ----
    def settings_local(self,items,account=''):self.sync.settings_local(json.loads(items) if isinstance(items,str) else items,account)
    def contacts_local(self,records,account=''):self.sync.contacts_local(json.loads(records) if isinstance(records,str) else records,account)
    def sync_ack(self,seq):self.sync.ack(int(seq))

    # ---- message status (docs/server/未读已读与离线消息.md) ----
    @staticmethod
    def _who(x):
        x=str(x or '');x=x[4:] if x.startswith('sip:') else x
        return x.split('@')[0]
    # ---- 未读、已读与离线消息 (docs/server/未读已读与离线消息.md) ----
    def _status_in(self,d):
        """A status notice from the server. read: our message was read (from = us), or we read it on another device
        (to = us: marked read here too, never reported again). expired / unsupported / cancelled: not sent."""
        me=self._who(self.config.get('user','') if self.config else '');want=set(d['ids']);hit=False
        if not want:return
        for r in self.history.every('message',5000):
            out=r.get('direction')=='呼出'
            if d['state']=='read':
                if out and self._who(d['from'])==me and r.get('mid') in want and not r.get('read'):
                    self.history.update(r['id'],read=True,sstate='read',queued=False);hit=True
                elif not out and self._who(d['to'])==me and r.get('rid') in want and not r.get('read'):
                    self.history.update(r['id'],read=True,reported=True);hit=True;self.read_elsewhere=getattr(self,'read_elsewhere',0)+1
            elif out and r.get('mid') in want and d['state'] in self.NOT_SENT and not r.get('read'):
                self.history.update(r['id'],sstate=d['state'],queued=False,state=self.NOT_SENT[d['state']]);hit=True
        if hit:self.emit('refresh')
    NOT_SENT={'expired':'发送失败：对方分机已删除','unsupported':'发送失败：对方的客户端不能接收','cancelled':'已在另一台设备上取消发送'}

    def mark_read(self,peer):
        """This conversation is on screen (app in front, screen unlocked): its messages are read. The server is told
        (op read, at most 500 ids a time); what it did not take is told again after the next login."""
        p=self._who(peer);hit=False
        for r in self.history.every('message',5000):
            if r.get('direction')=='呼入' and r.get('rid') and not r.get('read') and self._who(r.get('source'))==p:
                self.history.update(r['id'],read=True);hit=True
        self.report_reads()
        if hit:self.emit('refresh')
    def report_reads(self):
        c=self.client
        if not c or not c.registered or not getattr(c,'status_ok',False):return
        rows=[r for r in self.history.every('message',5000) if r.get('direction')=='呼入' and r.get('rid') and r.get('read') and not r.get('reported')]
        for i in range(0,len(rows),500):
            part=rows[i:i+500]
            try:status,answer=c.send_status({'op':'read','ids':[r['rid'] for r in part]})
            except Exception as e:self.log(f'已读未能上报，登录后再报：{e}','warn');return
            if status!=200 or answer.get('ok') is False:self.log(f'已读未能上报（SIP {status}），登录后再报','warn');return
            for r in part:self.history.update(r['id'],reported=True)

    def send_outbox(self,now_all=False):
        """Messages the server never answered: sent again with the same Call-ID and body (the server only answers with
        the current state if it had them), right after login, then every minute, also after a restart."""
        c=self.client
        if not c or not c.registered:return
        t=time.time();sent=False
        for r in reversed(self.history.every('message',5000)):
            if r.get('direction')!='呼出' or not r.get('queued') or not r.get('call_id'):continue
            if not now_all and (r.get('retry_at') or 0)>t:continue
            self.history.update(r['id'],retry_at=t+60);sent=True
            try:
                f=r.get('file')
                if f and f.get('id'):c.send_file(r.get('target'),f['id'],f,voice=bool(f.get('voice')),archive_id=r['id'],call_id=r['call_id'])
                elif not f:c.send_message(r.get('target'),r.get('text',''),archive_id=r['id'],call_id=r['call_id'])
            except Exception as e:self.log(f'消息重发失败，稍后再试：{e}','warn')
        if sent:self.emit('refresh')
    def _upkeep_messages(self):
        """From poll(): queued messages and unreported reads, in a thread of their own (a send can take seconds)."""
        if getattr(self,'_upkeep_busy',False):return
        due=getattr(self,'outbox_due',True)
        if not due and time.monotonic()-getattr(self,'outbox_checked',0)<20:return
        self.outbox_due=False;self.outbox_checked=time.monotonic();self._upkeep_busy=True
        def run():
            try:
                self.send_outbox(now_all=due)
                if due:self.report_reads()
            except Exception as e:self.log(f'消息补发失败：{e}','warn')
            finally:self._upkeep_busy=False
        threading.Thread(target=run,daemon=True).start()
    QUEUED='暂时连不上服务端，恢复后自动发送'
    @staticmethod
    def accepted(code):
        """Sent, or kept here to be sent again (no answer from the server)."""
        return 200<=code<300 or code==0 or code in RETRY_CODES
    def queue_text(self,target,text):
        """Not connected: keep the message with its Call-ID; send_outbox sends it after login."""
        import secrets as _s
        from app.sip import message_id
        cid=_s.token_hex(16);me=self.config.get('user','') if self.config else ''
        self.history.put('message',call_id=cid,account=me,source=me,target=target,direction='呼出',text=text,content_type='text/plain; charset=utf-8',state=self.QUEUED,queued=True,retry_at=0,mid=message_id(cid,me))
    @staticmethod
    def sent_detail(code):
        """The state text of a sent message after the server's answer. 200–299: sent (the server keeps offline
        messages and delivers them later); the client never says the other side is offline."""
        if 200<=code<300:return f'SIP {code} 已受理'
        if code==0 or code in RETRY_CODES:return Phone.QUEUED
        return {410:'发送失败：已取消或对方分机已删除',415:'发送失败：对方的客户端不能接收',480:'发送失败：对方分机不存在或已停用'}.get(code,f'SIP {code} 未受理')
    # ---- live location sharing (docs/server/实时位置共享.md) ----
    def live_location(self,peer,op,lat=0.0,lon=0.0,acc=0.0,session=''):
        """Our position to one extension: start, then update every few seconds, then stop."""
        if not self.client or not self.client.registered:raise RuntimeError('未连接服务器')
        if op not in ('start','update','stop'):raise ValueError('op')
        data={'v':1,'op':op,'session':str(session)[:64],'time':int(time.time())}
        if op!='stop':data.update(lat=round(float(lat),6),lon=round(float(lon),6),acc=round(float(acc or 0),1))
        status=self.client.send_live_location(str(peer),data)
        if status in (405,415,501):
            self.live_error={'peer':str(peer),'id':(self.live_error or {}).get('id',0)+1,'text':'服务端暂不支持实时位置共享，请联系服务端开启'}
        elif status in (404,480):
            self.live_error={'peer':str(peer),'id':(self.live_error or {}).get('id',0)+1,'text':'对方当前不在线，位置暂时发不过去'}
        elif status and status>=300 and op!='stop':
            self.live_error={'peer':str(peer),'id':(self.live_error or {}).get('id',0)+1,'text':f'位置发送失败（{status}）'}
        self.emit('refresh')
    def _location_in(self,sender,d):
        if d['op']=='stop':self.live_in.pop(str(sender),None)
        else:self.live_in[str(sender)]=dict(d,at=time.time())
        self.emit('refresh')
    def live_rows(self):
        """Who shares their position with us now; silent for 60 s = stopped."""
        now=time.time()
        for k in [k for k,v in self.live_in.items() if now-v['at']>60]:self.live_in.pop(k,None)
        return {k:{'lat':v['lat'],'lon':v['lon'],'acc':v['acc'],'session':v['session'],'age':round(now-v['at'],1)} for k,v in self.live_in.items()}
    def _group_in(self,d,old=False):
        """A message of a group: from a member, from another of our devices (from = us), or from history."""
        me=self.config.get('user','');gid=d['group']
        if isinstance(d.get('info'),dict):self._save_info(d['info'])
        elif not self._group(gid):
            self._save_info({'id':gid,'name':d.get('group_name',''),'rev':-1,'me':{}});self.group_refresh.add(gid)
        ev=d.get('event') if d['kind']=='event' else None
        if ev and ev.get('type')=='recalled':self._recall_local(gid,ev.get('seq'))
        if self._group_row(gid,d['seq']):return   # already here (group + seq)
        last=self._last_seq(gid)
        if last and d['seq']>last+1 and not old:
            self.group_gaps.setdefault(gid,(time.monotonic()+3,last))   # a missing seq: fetch it if it does not come
        self._archive_group_msg(d,str(d.get('from'))==me,old=old)
        self._set_last(gid,d['seq']);self.emit('refresh')
    def _recall_local(self,gid,seq):
        row=self._group_row(gid,seq)
        if not row:return
        f=row.get('file') or {}
        if f.get('id'):self.purge_files.append(f['id']);del self.purge_files[:-200]   # the app drops its copy
        self.history.update(row['id'],text='[已撤回]',caption='',file=None,reply=None,recalled=True);self.emit('refresh')
    def number_check(self,number,request_id=None):
        """Is this number one of the server's extensions? (server doc 群组短信 §1: op=number over SIP; needs no
        file service and works with groups off). The answer goes into number_kinds: True / False, or None when
        the server could not tell (the app then falls back to the file service's /v1/numbers)."""
        from app import groups
        n=str(number or '').strip()
        if not re.fullmatch(r'[0-9A-Za-z+*#._-]{1,64}',n):return
        kind=None
        try:
            if self.client and self.client.registered:
                status,body=self.client.group_request(groups.request('number',number=n))
                ok,data,err=groups.answer(status,body)
                if ok and isinstance(data.get('extension'),bool):kind=data['extension']
        except Exception as e:self.log(f'号码类型查询失败：{e}','warn')
        self.number_kinds[n]=kind
        if len(self.number_kinds)>500:self.number_kinds.pop(next(iter(self.number_kinds)))
        self.emit('refresh')
    def group_op(self,op,params=None,request_id=None):
        """One group action. Returns the answer; raises RuntimeError with a readable reason."""
        from app import groups
        if not self.client or not self.client.registered:raise RuntimeError('请先注册')
        if not self.groups_caps():raise RuntimeError('服务端没有开启群组功能')
        if isinstance(params,str):params=json.loads(params or '{}')
        params=dict(params or {})
        status,body=self.client.group_request(groups.request(op,**params))
        ok,data,err=groups.answer(status,body)
        if isinstance(data.get('group'),dict):self._save_info(data['group'])
        if not ok:
            gid=params.get('group')
            row=self._group(gid) if gid else None
            if row and status==410:self.history.update(row['id'],dissolved=True,member=False)
            if row and err=='Not A Member':self.history.update(row['id'],member=False)
            if status==415:self.client.groups_caps=None
            self.emit('refresh');raise RuntimeError(groups.error_text(err))
        self.emit('refresh')
        return data
    def group(self,op,params='{}',request_id=None):
        """An action from the app (rename, notice, add, remove, leave, transfer, admin, mute, settings, nick,
        quiet, dissolve, info); errors are shown to the user."""
        if op not in {'info','rename','notice','add','remove','leave','transfer','admin','mute','settings','nick','quiet','dissolve'}:raise ValueError('未知的群组操作')
        self.group_op(op,params)
    def group_create(self,name,members,request_id=None):
        data=self.group_op('create',{'name':str(name or '').strip(),'members':[str(m) for m in members]})
        g=data.get('group') or {}
        if g.get('id'):self.emit('group_created',g['id'])
    def group_send(self,gid,text='',mentions=(),everyone=False,reply=0,file_id='',meta=None,voice=False,request_id=None,tag=''):
        """A message to a group. Shown here at once; the server's seq and time are filled in from its answer
        (this device does not get it back). No answer: sent again with the same client_id (no duplicate)."""
        from app import groups
        me=self.config.get('user','');text=str(text or '')
        caps=self.groups_caps() or {}
        if text and caps.get('text') and len(text)>int(caps['text']):raise RuntimeError(f"消息太长，最多 {caps['text']} 字")
        params={'group':gid,'client_id':groups.client_id()}
        if text:params['text']=text
        mentions=[str(m) for m in mentions or [] if str(m)!='all']
        if mentions:params['mentions']=mentions
        if everyone:params['all']=True
        if reply:params['reply']=int(reply)
        file=None
        if file_id:
            try:info=json.loads(meta) if isinstance(meta,str) and meta else (meta or {})
            except ValueError:info={}
            file={k:info[k] for k in ('id','name','kind','mime','size','duration','width','height') if isinstance(info,dict) and k in info};file['id']=file_id
            if voice:file['voice']=True;params['voice']=True
            params['file']=file_id
        quoted=None
        if reply:
            r=self._group_row(gid,reply)
            if r:quoted={'seq':int(reply),'from':r.get('source',''),'name':r.get('source_name',''),'text':r.get('text','')}
        d={'group':gid,'seq':0,'time':int(time.time()),'from':me,'kind':'file' if file else 'text','text':text,'file':file,'mentions':mentions,'all':bool(everyone),'reply':quoted}
        shown=self._by_tag(tag)
        aid=self._archive_group_msg(d,True,state='等待应答',row=shown['id'] if shown else None);self.emit('refresh')
        try:
            try:data=self.group_op('send',params)
            except (OSError,TimeoutError):data=self.group_op('send',params)
        except Exception as e:
            self.history.update(aid,state='未送达：'+str(e));self.emit('refresh')
            if request_id:self.emit('message_result',{'request':request_id,'ok':False,'finished':True,'failed':[str(e)],'detail':str(e)})
            raise
        fields=dict(state='已受理',seq=int(data.get('seq') or 0),call_id=str(data.get('id') or ''))
        t=self._iso(data.get('time'))
        if t:fields['time']=t
        self.history.update(aid,**fields);self._set_last(gid,fields['seq']);self.emit('refresh')
        if request_id:self.emit('message_result',{'request':request_id,'ok':True,'finished':True,'failed':[],'detail':'已发送'})
    def group_file(self,gid,file_id,meta=None,voice=False,text='',request_id=None,tag=''):
        self.group_send(gid,text,file_id=file_id,meta=meta,voice=bool(voice),request_id=request_id,tag=tag)
    def group_recall(self,gid,seq,request_id=None):
        self.group_op('recall',{'group':gid,'seq':int(seq)});self._recall_local(gid,seq)
    def group_read(self,gid,seq,request_id=None):
        try:self.group_op('read',{'group':gid,'seq':int(seq)})
        except Exception as e:self.log(f'群组已读未同步：{e}','warn')
    def group_reads(self,gid,seq,request_id=None):
        data=self.group_op('reads',{'group':gid,'seq':int(seq)})
        self.emit('group_reads',{'group':gid,'seq':int(seq),'read':data.get('read') or [],'unread':data.get('unread') or []})
    def group_forget(self,gid,request_id=None):
        """Remove a group we are no longer in (its messages are deleted like a conversation)."""
        row=self._group(gid)
        if row and not row.get('member'):self.history.delete([row['id']]);self.emit('refresh')
    def _catch_up(self,gid,after):
        """Messages missed while this device was off (server doc 群组短信 §5), oldest first, 200 at a time."""
        for _ in range(50):
            data=self.group_op('history',{'group':gid,'after':int(after),'limit':200})
            msgs=[m for m in (data.get('messages') or []) if isinstance(m,dict)]
            from app.groups import parse_incoming
            for m in msgs:
                m.setdefault('group',gid)
                d=parse_incoming(json.dumps(m,ensure_ascii=False))
                if d:self._group_in(d,old=True);after=max(int(after),d['seq'])
            if not data.get('more') or not msgs:break
    def group_sync(self,request_id=None):
        """After signing in: every group, and whatever this device has not got yet."""
        if not self.groups_caps():return
        after=None
        for _ in range(100):
            data=self.group_op('list',{'after':after} if after else {})
            gs=[g for g in (data.get('groups') or []) if isinstance(g,dict) and g.get('id')]
            for info in gs:
                self._save_info(info);me=info.get('me') if isinstance(info.get('me'),dict) else None
                if not me:continue
                last=self._last_seq(info['id']);first=int(me.get('first') or 1)
                if int(info.get('seq') or 0)>last:self._catch_up(info['id'],max(last,first-1))
            if not data.get('more') or not gs:break
            after=gs[-1]['id']
    def _group_upkeep(self):
        """A seq missing for 3 seconds is fetched; groups first seen from a message get their information."""
        now=time.monotonic()
        for gid,(deadline,after) in list(self.group_gaps.items()):
            if now>=deadline:
                del self.group_gaps[gid]
                try:self._catch_up(gid,after)
                except Exception as e:self.log(f'群组消息补齐失败：{e}','warn')
        while self.group_refresh:
            gid=self.group_refresh.pop()
            try:self.group_op('info',{'group':gid})
            except Exception as e:self.log(f'群组资料读取失败：{e}','warn')
    def _by_tag(self,tag):
        return next((r for r in self.history.every('message') if tag and r.get('tag')==tag),None)
    def file_begin(self,target,tag,meta='{}',request_id=None):
        """The attachment appears in the conversation as soon as it is chosen, "正在上传" (server doc 文件短信 §4)."""
        try:info=json.loads(meta) if isinstance(meta,str) else dict(meta or {})
        except ValueError:info={}
        me=self.config.get('user','');file={k:info[k] for k in ('name','kind','size','voice','duration') if k in info};file['tag']=tag
        target=str(target)
        if target.startswith('group:'):
            self.history.put('message',account=me,source=me,target=target,direction='呼出',text='[文件] '+str(file.get('name') or ''),content_type='application/vnd.linefacet.group+json',state='正在上传',group=target[6:],file=file,tag=tag,muted=True,seq=0)
        else:
            self.history.put('message',account=me,source=me,target=target,direction='呼出',text='[文件] '+str(file.get('name') or ''),content_type='application/vnd.linefacet.file+json',state='正在上传',file=file,tag=tag)
        self.emit('refresh')
    def file_begin_again(self,tag,request_id=None):
        row=self._by_tag(tag)
        if row:self.history.update(row['id'],state='正在上传');self.emit('refresh')
    def file_failed(self,tag,reason='',request_id=None):
        row=self._by_tag(tag)
        if row:self.history.update(row['id'],state='上传失败：'+str(reason or '未知原因'));self.emit('refresh')
    def file(self,target,file_id,meta=None,request_id=None,tag='',voice=False):
        """Send a file message referencing an already-uploaded file id (Java handled the HTTP upload).
        `meta` is display info (name/kind/size) for the sent bubble; `tag` is the bubble shown while uploading."""
        row=self._by_tag(tag)
        try:
            self.require_registered();code=self.client.send_file(target,file_id,meta,voice=bool(voice),archive_id=row['id'] if row else None)
            ok=self.accepted(code);detail=self.sent_detail(code)
            self.log('FILE '+detail)
            if request_id:self.emit('message_result',{'request':request_id,'ok':ok,'detail':detail})
        except Exception as exc:
            if isinstance(exc,OSError) and self.client:self.client.refresh_due_at=0
            if row:self.history.update(row['id'],state='发送失败：'+str(exc))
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
    def _sync_video(self,d):
        """Follow the other side opening or closing its camera (or removing video) while the call runs."""
        if not d:return
        recv=bool(d.get('video') and d.get('remote_video_send'))
        if self.video is not None and self.video_live:
            if not d.get('video'):
                self._drop_video();self.emit('detail','视频已结束，继续语音通话');self.emit('refresh');return
            self.video.send_on=bool(d.get('video_send'))
            if recv and not getattr(self,'_was_recv',False):
                try:self.video.request_keyframe()
                except Exception:pass
                self.emit('detail','对方打开了视频');self.emit('refresh')
            elif not recv and getattr(self,'_was_recv',False):
                self.emit('detail','对方关闭了视频，对方仍能看到你' if d.get('video_send') else '对方关闭了视频');self.emit('refresh')
        self._was_recv=recv
    def add_video(self,request_id=None):
        """Open our camera (re-INVITE): a voice call becomes a video call, or, while we only see the other side,
        we start showing ourselves. The other side is asked to open its camera too. A failure keeps the call as it was."""
        if self.state!='active' or not self.client or not getattr(self.client,'dialog',None):
            self.log('当前无法开启视频：没有已接通的通话','warn');return
        d0=self.client.dialog
        if self.video and d0.get('video_send'):return
        if not self.video_ready():self.emit('detail','当前通话不支持视频（需分机互打）');return
        receiving=bool(self.video and d0.get('video'))
        vp=self.video.port if receiving else self._open_video_port()
        if not vp:self.emit('detail','视频端口分配失败');return
        from app.sip import VideoGlare, VideoCancelled
        d=self.client.dialog;self.video_front=True
        def waiting():
            self.video_waiting=True;self.emit('detail','等待对方同意打开视频…');self.emit('refresh')
        try:
            for attempt in (0,1):
                try:
                    ok=self.client.add_video(vp,waiting=waiting);break
                except VideoGlare:
                    if attempt:raise
                    time.sleep(1.5)   # the other side asked at the same moment: once more
            if ok and d.get('video'):
                if receiving and self.video_live:self.video.send_on=True
                else:self._begin_video(d)
                self._was_recv=bool(d.get('remote_video_send'))
                self.emit('detail','视频已开启' if d.get('remote_video_send') else '对方没有打开视频：对方能看到你，你看不到对方')
            else:
                self._drop_video()
                # no 180 came: the other side was never asked (old app, or it cannot do video now)
                if self.video_waiting:self.emit('detail','对方未同意打开视频，继续语音通话')
                else:
                    # answered at once without asking anyone: an old app on the other side, or the server answers
                    # mid-call video requests itself instead of passing them on (server doc 分机视频通话 §4)
                    self.log('视频请求没有收到 180：对方或服务端直接回复了不带视频的 200','warn')
                    self.emit('detail','对方没有收到视频请求（对方或服务端直接回复了语音应答），继续语音通话')
        except VideoCancelled:
            if not receiving:self._drop_video()
            self.emit('detail','已取消视频请求')
        except Exception as e:
            if not receiving:self._drop_video()
            t=str(e);self.log(f'开启视频失败：{t}','warn')
            m=re.search(r'对端未接受视频：(\d{3})',t);code=m.group(1) if m else ''
            self.emit('detail','对方当前的网络设置不支持视频，继续语音通话' if 'video unsupported' in t else '对方未同意打开视频，继续语音通话' if code and self.video_waiting else f'视频请求被拒绝（SIP {code}），继续语音通话' if code else '开启视频失败')
        finally:
            self.video_waiting=False;self.emit('refresh')
    def video_answer(self,accept,request_id=None):
        """The user's answer to the peer's video request."""
        c=self.client;self.video_asked=False
        if not c or not self.media or not c.video_request_pending():return
        # declined (or no camera permission): our camera stays closed, but the other side's picture still comes
        yes=bool(accept and self.camera_ok)
        vp=self._open_video_port() if self.video is None and self.video_ready() else None
        self.video_front=True
        try:
            if vp and c.answer_video_request(yes,vp):
                self._begin_video(c.dialog);self._was_recv=bool(c.dialog.get('remote_video_send'))
                self.emit('detail','视频已开启' if yes else ('已拒绝打开你的视频：对方看不到你，你能看到对方' if accept is False or not accept else '没有摄像头权限：对方看不到你，你能看到对方'));self.emit('refresh');return
        except Exception as e:self.log(f'开启视频失败：{e}','warn')
        self._drop_video()
        if c.video_request_pending():c.answer_video_request(False)
        self.emit('detail','已拒绝视频' if not accept else '没有摄像头权限，已保持语音');self.emit('refresh')
    def camera(self,on,request_id=None):
        """Told by the app whether the camera permission is granted, so the engine may accept an incoming add-video."""
        self.camera_ok=bool(on)
    def drop_video(self,request_id=None):
        """Downgrade the current video call back to audio (re-INVITE). Local video is always torn down."""
        if self.state!='active' or not self.client or not getattr(self.client,'dialog',None):return
        if not self.video:return
        d=self.client.dialog
        try:self.client.drop_video()
        except Exception as e:self.log(f'关闭视频失败：{e}','warn')
        finally:
            if d.get('video') and self.video:
                # the other side still shows its picture: we keep seeing it, it no longer sees us
                self.video.send_on=False;self.emit('detail','你的视频已关闭，对方看不到你')
            else:self._drop_video();self.emit('detail','已切回语音')
            self.emit('refresh')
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
        self.other_checked=time.monotonic()-25   # ask soon whether another device is still in a call
        if not c or not c.signed_out or self.call:return
        text=c.signed_out;self.signed_out=text;self.client=None;c.registration_wanted=False
        try:c.close()
        except Exception:pass
        self.status('offline',text);self.log(text,'warn');self.emit('error',text)
    def poll(self):
        c=self.client
        if not c:return
        # "another device of this extension is in a call": ask the server again every 30 s (and right after our
        # own call), so the banner goes as soon as that call is over instead of at the next renewal
        if c.other_call is None:self.other_checked=None
        elif not self.call and c.registered:
            if getattr(self,'other_checked',None) is None:self.other_checked=time.monotonic()   # first seen: ask in 30 s
            elif time.monotonic()-self.other_checked>=30:self.other_checked=time.monotonic();c.refresh_due_at=0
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
        if not c.registered:self.outbox_due=True;return   # back online: queued messages go at once
        self._upkeep_messages();self.sync.tick()
        if getattr(self,'group_sync_due',False) and not self.call:
            self.group_sync_due=False
            try:self.group_sync()
            except Exception as e:self.log(f'群组同步失败：{e}','warn')
        if self.group_gaps or self.group_refresh:self._group_upkeep()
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
            # The peer asks for video: the call screen shows accept / decline; no answer in time = declined.
            if self.video_asked and d and not d.get('video_offer'):
                self.video_asked=False;self.emit('detail','对方取消了视频请求');self.emit('refresh')
            if d and d.get('video_offer'):
                if not self.video_asked:self.video_asked=True;self.emit('detail','对方请求视频通话');self.emit('video_request');self.emit('refresh')
                if time.monotonic()>=d['video_offer']['deadline']:
                    c.answer_video_request(False);self.video_asked=False;self.emit('detail','视频请求已超时');self.emit('refresh')
            # The peer added video mid-call and the engine accepted it (reserving our port): start streaming.
            if d and d.get('video') and self.video is not None and not self.video_live:
                self._begin_video(d);self.emit('detail','对方开启了视频');self.emit('refresh')
            self._sync_video(d)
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
