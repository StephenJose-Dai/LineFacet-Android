"""Independent Linefacet softphone. GPL-3.0; protocol modules from Linefacet 080935."""
import datetime as dt
import json
import os
import queue
import random
import re
import sqlite3
import threading
import time
import uuid
import wave
from pathlib import Path
from app.sip import SipClient, RtpMediaSession, CallCancelled, HoldUncertain
from app.sip_early_playback import EarlyPlayback


def now(): return dt.datetime.now().astimezone().isoformat(timespec='seconds')

class History:
    def __init__(self, root):
        self.root=Path(root); self.root.mkdir(parents=True,exist_ok=True)
        self.db=sqlite3.connect(self.root/'history.sqlite3',check_same_thread=False)
        self.lock=threading.RLock()
        with self.lock,self.db:
            self.db.execute('CREATE TABLE IF NOT EXISTS records(id TEXT PRIMARY KEY, kind TEXT, data TEXT)')
            for row in self.rows('call'):
                if not row.get('end'): self.update(row['id'],end=now(),state='上次程序异常退出（状态待核对）')
    def put(self,kind,**data):
        ident=uuid.uuid4().hex;data.update(id=ident,time=now())
        with self.lock,self.db: self.db.execute('INSERT INTO records VALUES(?,?,?)',(ident,kind,json.dumps(data,ensure_ascii=False)))
        return ident
    def update(self,ident,**data):
        if not ident:return
        with self.lock,self.db:
            row=self.db.execute('SELECT data FROM records WHERE id=?',(ident,)).fetchone()
            if row:
                obj=json.loads(row[0]);obj.update(data);self.db.execute('UPDATE records SET data=? WHERE id=?',(json.dumps(obj,ensure_ascii=False),ident))
    def rows(self,kind):
        with self.lock: return [json.loads(r[0]) for r in self.db.execute('SELECT data FROM records WHERE kind=? ORDER BY rowid DESC LIMIT 1000',(kind,))]
    # Interface required by the original SIP MESSAGE engine.
    def begin(self,method,call_id,account,source,destination,**kw):
        return self.put('message',call_id=call_id,account=account,source=source,target=destination,direction=kw.get('direction',''),text=kw.get('body',b'').decode('utf-8',errors='replace'),state='等待应答')
    def response(self,ident,code): self.update(ident,state=f'SIP {code} '+('已受理（非送达证明）' if 200<=code<300 else '未受理'),end=now())
    def finish(self,ident,reason,confirmed=False): self.update(ident,state=f'{reason}（状态待核对）' if not confirmed else reason,end=now())

class Recording:
    """Separate actual uplink/downlink PCM timelines, not a mixed recording."""
    def __init__(self,root,ident):
        self.path=Path(root)/'recordings'/ident;self.path.mkdir(parents=True,exist_ok=True)
        self.lock=threading.Lock();self.files={};self.closed=False
        try:
            for direction in ('uplink','downlink'):
                w=wave.open(str(self.path/(direction+'.wav')),'wb');self.files[direction]=w;w.setnchannels(1);w.setsampwidth(2);w.setframerate(8000)
        except BaseException:self.close();raise
    def feed(self,direction,pcm):
        with self.lock:
            if not self.closed:self.files[direction].writeframesraw(pcm)
    def close(self):
        with self.lock:
            self.closed=True
            for w in self.files.values():w.close()
            self.files.clear()

class Phone(threading.Thread):
    def __init__(self,history,events,backend=None):
        super().__init__(daemon=True);self.history=history;self.events=events;self.backend=backend;self.commands=queue.Queue();self.client=None;self.media=None;self.state='offline';self.call=None;self.recording=None;self.started_at=None;self.config={};self.stop_requested=threading.Event();self.cancel_requested=threading.Event();self.action_lock=threading.Lock();self.last_quality=0;self.last_media_error=None
    def emit(self,kind,*args): self.events.put((kind,args))
    def log(self,s):self.emit('log',str(s))
    def status(self,state,detail=''):
        self.state=state;self.emit('state',state,detail)
    def submit(self,name,*args):
        if name=='dial':
            with self.action_lock:self.cancel_requested.clear()
        if name in ('hangup','shutdown'):
            with self.action_lock:
                self.cancel_requested.set()
                if self.client and self.client.dialing:self.client.request_cancel()
            if name=='shutdown':self.stop_requested.set()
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
            except Exception as e:self.log(f'操作失败：{e}');self.emit('error',str(e))
            if not self.stop_requested.is_set():
                try:self.poll()
                except Exception as e:
                    self.log(f'信令异常：{e}')
                    if self.call:self.finish('信令中断，远端状态待核对')
                    if self.client:
                        self.client.close();self.client.dialog=None;self.client.retry_at=time.monotonic()+2
                    self.status('offline','连接中断；已成功注册过的账户将重试')
    def connect(self,cfg):
        if self.call:raise RuntimeError('请先结束通话')
        self.disconnect();self.config=cfg.copy();self.status('registering','正在注册')
        try:
            self.client=SipClient(cfg['host'],cfg['port'],cfg['user'],cfg['password'],domain=cfg['domain'],transport=cfg['transport'],tls_ca=cfg.get('ca') or None,payloads=(0,8),timeout=5,media_advertise_host=cfg.get('media_host',''),media_advertise_port=cfg.get('media_port',0),secure_media=cfg.get('secure',False))
            self.client.communication_archive=self.history
            result=self.client.register();self.status('ready',f"已注册 · {cfg['user']} · {cfg['transport']} · SIP {result['status']}");self.log('REGISTER 成功')
        except Exception:
            if self.client:self.client.close();self.client=None
            self.status('offline','注册失败');raise
    def disconnect(self):
        if self.call:
            try:self.hangup()
            except Exception as e:self.log(str(e));self.finish('断开连接，远端状态待核对')
        c=self.client;self.client=None
        if c:
            try:
                if c.registered:c.unregister()
            except Exception as e:self.log('注销未确认：'+str(e))
            finally:c.close()
        self.config={};self.status('offline','未注册')
    def require_ready(self):
        if not self.client or not self.client.registered or self.call or self.state!='ready':raise RuntimeError('请先注册并结束当前呼叫')
    def reserve(self):
        p=int(self.config.get('rtp',0))
        if p:return p,self.client.reserve_media(p)
        for _ in range(40):
            p=random.randrange(20000,50000,2)
            try:return p,self.client.reserve_media(p)
            except OSError:continue
        raise RuntimeError('没有可用的 RTP/RTCP 端口对')
    def begin_call(self,direction,target,cid=''):
        self.call=self.history.put('call',direction=direction,target=target,account=self.config['user'],server=self.config['host'],call_id=cid,state='呼叫中',duration=0)
        self.emit('refresh');self.emit('peer',target);self.started_at=None
        if self.config.get('record'):
            try:self.recording=Recording(self.history.root,self.call);self.history.update(self.call,recording=str(self.recording.path))
            except Exception as e:self.log(f'录音创建失败：{e}');self.recording=None
    def open_media(self,d,p,res):
        m=d['media'];c=self.config
        self.media=RtpMediaSession(m['host'],m['port'],c.get('input'),c.get('output'),sound_backend=self.backend,local_port=p,payload_type=m['payload_type'],allowed_payloads=m['negotiated_payloads'],rtcp_port=m.get('rtcp_port'),rtcp_host=m.get('rtcp_host'),secure_keys=(m['local_key'],m['remote_key']) if self.client.secure_media else None,reservation=res,echo_reduction=c.get('echo',False))
        if self.recording:self.media.pcm_sink=self.recording.feed
        self.media.start();self.last_media_error=None;self.started_at=time.monotonic();self.history.update(self.call,call_id=d['call_id'],state='已接通',connected=now());self.status('active',f"已接通 · {'PCMU' if m['payload_type']==0 else 'PCMA'} · RTP {p}");self.emit('refresh')
    def dial(self,target):
        self.require_ready();target=target.strip()
        if not re.fullmatch(r'(?:[A-Za-z0-9_.+*#-]{1,64}|sip:[A-Za-z0-9_.+*#-]{1,64}@[A-Za-z0-9_.:\[\]-]{1,255})',target):raise ValueError('被叫号码或 SIP URI 格式错误')
        self.begin_call('呼出',target);self.status('dialing','正在拨号');res=None;early=None
        try:
            p,res=self.reserve()
            if self.client._video_allowed():early=EarlyPlayback(res,self.config.get('output'),self.client.payloads,backend=self.backend,pcm_sink=(lambda pcm:self.recording.feed('downlink',pcm)) if self.recording else None)
            def provisional(code,h,b,peer):
                if code<200:self.emit('detail',f'SIP {code} '+{100:'正在处理',180:'对方振铃',183:'早期媒体'}.get(code,''))
                if self.cancel_requested.is_set():self.client.request_cancel()
                if early:early.response(code,h,b,peer)
            if self.cancel_requested.is_set():raise CallCancelled('呼叫已取消')
            d=self.client.invite(target,p,timeout=65,provisional_callback=provisional,call_id_callback=lambda cid:self.history.update(self.call,call_id=cid))
            if early:early.close()
            if self.cancel_requested.is_set():self.client.hangup();raise CallCancelled('呼叫已取消')
            self.open_media(d,p,res)
        except Exception as e:
            self.abort_call(e)
            if not isinstance(e,CallCancelled):raise
        finally:
            if early:early.close()
            if res:res.close()
    def answer(self):
        if self.state!='ringing':raise RuntimeError('没有待接来电')
        res=None
        try:
            p,res=self.reserve();d=self.client.answer_incoming(p);self.open_media(d,p,res)
        except Exception as e:self.abort_call(e);raise
        finally:
            if res:res.close()
    def abort_call(self,e):
        reason='已取消' if isinstance(e,CallCancelled) else '失败：'+str(e)
        c=self.client
        try:
            if c and c.pending_incoming:c.reject_incoming()
            if c and getattr(c,'dialog',None):c.hangup()
            elif isinstance(e,(TimeoutError,OSError)):reason+='（远端状态待核对）'
        except Exception:
            reason+='（结束信令未确认）';c.close();c.dialog=None;c.retry_at=time.monotonic()+2
        self.finish(reason)
    def hangup(self):
        if not self.call:return
        c=self.client;reason='本端挂断'
        try:
            if c.pending_incoming:c.reject_incoming();reason='已拒接'
            elif getattr(c,'dialog',None):c.hangup()
            else:reason='呼叫已结束'
        except Exception as e:
            reason='挂断未确认：'+str(e);c.close();c.dialog=None;c.retry_at=time.monotonic()+2;self.log(reason)
        finally:self.finish(reason)
    def finish(self,reason):
        if self.media:
            try:self.media.close()
            except Exception as e:self.log('媒体关闭异常：'+str(e))
            self.media=None
        if self.recording:
            try:self.recording.close()
            except Exception as e:self.log('录音关闭异常：'+str(e))
            self.recording=None
        if self.call:self.history.update(self.call,state=reason,end=now(),duration=int(time.monotonic()-self.started_at) if self.started_at is not None else 0)
        self.call=None;self.started_at=None;self.emit('refresh');self.emit('peer','');self.status('ready' if self.client and self.client.registered else 'offline',reason)
    def message(self,target,text,request_id=None):
        try:
            self.require_ready();code=self.client.send_message(target,text)
            ok=200<=code<300
            detail=f'SIP {code} '+('已受理（非送达证明）' if ok else '未受理')
            self.log('MESSAGE '+detail)
            if request_id:self.emit('message_result',{'request':request_id,'ok':ok,'detail':detail})
        except Exception as exc:
            if request_id:self.emit('message_result',{'request':request_id,'ok':False,'detail':'发送失败，状态待核对：'+str(exc)})
            raise
        finally:self.emit('refresh')
    def dtmf(self,digit):
        if self.state!='active':return
        r=self.client.send_dtmf(digit);self.log(f"按键 {digit} · SIP {r['status']}")
    def mute(self,v):
        if self.media:self.media.set_microphone_mute(v)
    def speaker(self,v):
        if self.media:self.media.set_speaker_mute(v)
    def volume(self,v):
        if self.media:self.media.set_volume(v)
    def hold(self):
        if not self.media:raise RuntimeError('当前无通话')
        try:
            d=self.client.set_hold(not self.client.dialog.get('local_held',False));self.media.set_media_direction(d);self.emit('detail','通话保持' if self.client.dialog.get('local_held') else '通话已恢复')
        except HoldUncertain:self.media.set_media_direction('inactive');raise
    def poll(self):
        c=self.client
        if not c:return
        if c.registration_due():
            try:
                result=c.maintain_registration()
                if result and self.state=='offline':self.status('ready','自动重新注册成功')
            except Exception as e:self.status('offline','自动注册失败，将重试');self.log(str(e))
        if not c.registered:return
        if self.media:
            if c.poll_remote_bye():self.finish('远端结束或 ACK 超时');return
            d=getattr(c,'dialog',None)
            if d:self.media.set_media_direction(d.get('media_direction','sendrecv'))
            if self.media.last_error and self.media.last_error!=self.last_media_error:self.last_media_error=self.media.last_error;self.log('媒体：'+self.last_media_error)
            if time.monotonic()-self.last_quality>=1:
                self.last_quality=time.monotonic();self.emit('quality',self.media.quality_snapshot());self.emit('timer',int(time.monotonic()-self.started_at))
        else:
            event=c.poll_incoming()
            if event:
                kind=event['event']
                if kind=='incoming':self.begin_call('呼入',event['caller'],c.pending_incoming['request'].get('call-id'));self.status('ringing','有新来电')
                elif kind in ('cancelled','timeout'):self.finish('对方取消' if kind=='cancelled' else '未接来电')
        # MESSAGE can also arrive inside another SIP transaction.
