"""Android adapter. Existing Linefacet SIP client is unchanged; Android PCM via Java."""
import json, queue, threading, time
from client import Phone, History

class Stream:
    def __init__(self, capture, factory, **kw):
        self.capture, self.factory = capture, factory
        self.callback, self.rate, self.frames = kw['callback'], kw['samplerate'], kw['blocksize']
        self.done = threading.Event(); self.thread = None; self.device = None; self.error = None
    def start(self):
        self.device = self.factory(self.capture, self.rate, self.frames * 2)
        self.device.start()
        self.thread = threading.Thread(target=self.run, daemon=True); self.thread.start()
    def run(self):
        try:
            while not self.done.is_set():
                if self.capture:
                    data = self.device.read(self.frames * 2)
                    pcm = bytes((v & 255 for v in data))
                    if not pcm:
                        if not self.done.is_set(): self.error = "麦克风读取失败"
                        break
                    self.callback(pcm.ljust(self.frames * 2, b'\0'), self.frames, None, None)
                else:
                    pcm = bytearray(self.frames * 2)
                    self.callback(pcm, self.frames, None, None)
                    self.device.write(bytes(pcm))
        except Exception as exc:
            if not self.done.is_set(): self.error = str(exc); self.done.set()
    def stop(self):
        self.done.set()
        if self.device: self.device.stop()
        if self.thread: self.thread.join(2)
    def close(self):
        self.stop()
        if self.device: self.device.close(); self.device = None

class AndroidBackend:
    def __init__(self, factory): self.factory = factory
    def RawInputStream(self, **kw): return Stream(True, self.factory, **kw)
    def RawOutputStream(self, **kw): return Stream(False, self.factory, **kw)

class Bridge:
    def __init__(self, root, factory=None, vault=None, log=None):
        android = factory is None
        if android:
            from java import jclass
            from vault import JavaVault
            factory = jclass('club.daishenghui.linefacet.PcmDevice')
            vault, log = JavaVault(), jclass('club.daishenghui.linefacet.AppLog').engine
        self.log = log or (lambda level, text: None)
        self.history = History(root, vault); self.events = queue.Queue()
        self.phone = Phone(self.history, self.events, AndroidBackend(factory)); self.phone.start()
        if android:
            # H.264 video: the Java<->Python frame hand-off (MediaCodec encode/decode live in the UI).
            try:
                from java import jclass
                self.phone.videolink = jclass('club.daishenghui.linefacet.VideoLink')
            except Exception as e:
                self.log('warn', '视频不可用：%s' % e)
        self.state = {'state':'offline','detail':'未注册','peer':'','timer':0,'calls':[], 'messages':[],'quality':{}}
        self.refresh = True; self.last_refresh = 0
        # Seed from persisted records so startup never re-alerts old SMS.
        self.known_incoming = {r['id'] for r in self.history.every('message') if r.get('direction')=='呼入'}
        self.state['incoming_events'] = []
    def submit(self, command, arguments='[]'):
        args = json.loads(arguments)
        if command not in {'connect','disconnect','dial','answer','hangup','message','messages','dtmf','mute','hold','volume','speaker','record','autorecord','reconnect','check','device','block','report','file','file_begin','file_begin_again','file_failed','add_video','drop_video','video_answer','video_cancel','camera','number_check','group','group_create','group_send','group_file','group_recall','group_read','group_reads','group_sync','group_forget','live_location','mark_read','settings_local','contacts_local','sync_ack','conference','rejoin','conference_add','conference_mute','conference_remove','conference_end'}: raise ValueError('未知操作')
        self.phone.submit(command,*args)
    # Called directly, not through the phone thread, so lists also work during a call.
    def records(self,kind):return json.dumps(self._mine(self.history.every(kind)),ensure_ascii=False)
    def _mine(self,rows):
        """Only the records of the extension signed in (another extension's are kept but not shown)."""
        user=(self.phone.config or {}).get('user','')
        return rows if not user else [r for r in rows if r.get('account') in (None,'',user)]
    def delete(self,idents,recording_only):
        n=self.history.delete(json.loads(idents),bool(recording_only),keep=self.phone.call);self.refresh=True;return n
    def snapshot(self):
        while True:
            try: kind,args=self.events.get_nowait()
            except queue.Empty:break
            if kind=='state': self.state.update(state=args[0],detail=args[1]); self.refresh=True
            elif kind in ('peer','timer','detail','quality','message_result','needs_udp','outcome','group_created','group_reads'): self.state[kind]=args[0]
            elif kind=='refresh':self.refresh=True
            elif kind=='log':self.log(*args)
            elif kind=='error':
                self.state['detail']=str(args[0]);self.state['error']={'id':self.state.get('error',{}).get('id',0)+1,'text':str(args[0])}
        client=self.phone.client;self.state['retrying']=bool(client and client.registration_wanted and not client.registered)
        if self.refresh or time.monotonic()-self.last_refresh>5:
            self.state['calls']=self._mine(self.history.rows('call'))[:100]
            # by the time each was sent (a late delivery carries X-LineFacet-Time), newest first
            messages=sorted(self._mine(self.history.rows('message')),key=_when,reverse=True)
            self.state['messages']=messages[:100]
            current={r['id'] for r in messages if r.get('direction')=='呼入'}
            new=[r for r in reversed(messages) if r.get('direction')=='呼入' and r['id'] not in self.known_incoming and not r.get('synced')]   # earlier messages from the server: no alert
            if new:self.state['incoming_events']=(self.state['incoming_events']+new)[-100:]
            self.known_incoming|=current # older rows can reappear after deletions; never announce them again
            self.refresh=False; self.last_refresh=time.monotonic(); self._big_rev=getattr(self,'_big_rev',0)+1
        if self.state['state']=='active' and self.phone.media:
            self.state['held']=bool(self.phone.client.dialog.get('local_held',False)) if self.phone.client and self.phone.client.dialog else False
            self.state['muted']=self.phone.media.mic_muted
            recording=self.phone.recording;self.state['recording']=bool(recording and recording.active)
            for stream in (self.phone.media.input_stream,self.phone.media.output_stream):
                if stream and getattr(stream,'error',None): self.state['detail']='音频设备错误：'+stream.error
        else:
            setup=self.state['state']=='dialing';recording=self.phone.recording
            self.state['timer']=0;self.state['held']=False;self.state['muted']=setup and self.phone.want_mute;self.state['recording']=bool(setup and (self.phone.want_record or recording and recording.active))
        self.state['ringback']=self.phone.ringback
        # Video (LAN extension-to-extension only): whether it can be offered, whether it is running now,
        # which camera is in use, and whether a ringing call offered video.
        try:self.state['video_allowed']=self.phone.video_ready()
        except Exception:self.state['video_allowed']=False
        vs=self.phone.video;self.state['video']=bool(vs and not vs.stop.is_set())
        # each side decides about its own camera: we send ours / the other side sends its picture
        dd=getattr(self.phone.client,'dialog',None) if self.phone.client else None
        self.state['video_send']=bool(dd and dd.get('video') and dd.get('video_send'))
        self.state['video_recv']=bool(dd and dd.get('video') and dd.get('remote_video_send'))
        self.state['video_offered']=bool(self.phone.incoming_video)
        try:self.state['file_service']=self.phone.file_service() or ''
        except Exception:self.state['file_service']=''
        # settings and contacts from the other devices of this extension, for the app to apply (by seq)
        self.state['sync_out']=list(self.phone.sync.out)
        if vs and vs.error:self.state['video_error']=vs.error
        # Server-mixed conference: what the server offers, the current/ringing conference, and a version refusal.
        self.state['conference_caps']=client.conference_caps if client and client.registered else None
        try:conf=self.phone.conference_info()
        except Exception:conf=None
        self.state['conference']=json.loads(json.dumps(conf)) if conf else None
        self.state['upgrade']=self.phone.upgrade
        self.state['groups']=self.phone.group_rows()
        self.state['number_kinds']=dict(self.phone.number_kinds)   # op=number answers: extension or outside
        self.state['live_in']=self.phone.live_rows()   # who shares their live position with us
        self.state['live_error']=self.phone.live_error
        self.state['groups_caps']=self.phone.groups_caps()   # None: no group buttons at all
        self.state['purge_files']=list(self.phone.purge_files)   # recalled attachments: drop the local copies
        # the peer asks to turn the call into a video call: the call screen shows accept / decline
        self.state['video_waiting']=bool(self.phone.video_waiting)   # our request: waiting for the other side
        self.state['video_request']=bool(self.phone.client and self.phone.media and self.phone.client.video_request_pending())
        # other devices of this extension (server doc 多设备登录): one in a call (banner, no dialling except
        # emergency numbers), or this device signed out by the server
        other=self.phone.other_call()
        self.state['other_call']=None if other is None else (other or '其他设备')
        self.state['signed_out']=self.phone.signed_out
        self.state['read_elsewhere']=getattr(self.phone,'read_elsewhere',0)   # read on another device: clear the notice
        # the two big lists (calls, messages) are serialised only when they changed, not every 350 ms
        big={k:self.state[k] for k in ('calls','messages','incoming_events') if k in self.state}
        key=getattr(self,'_big_rev',0)   # the lists change only in the refresh above
        if key!=getattr(self,'_big_key',None):
            self._big_key=key;self._big_json={k:json.dumps(v,ensure_ascii=False,default=str) for k,v in big.items()}
        small=json.dumps({k:v for k,v in self.state.items() if k not in big},ensure_ascii=False,default=str)
        parts=[f'{json.dumps(k)}:{v}' for k,v in self._big_json.items()]
        return small[:-1]+(',' if len(small)>2 and parts else '')+','.join(parts)+'}'
    def shutdown(self):
        self.phone.submit('shutdown');self.phone.join(12)
        if not self.phone.is_alive():self.history.db.close()

def _when(row):
    import datetime as _dt
    try:return _dt.datetime.fromisoformat(row.get('time','')).timestamp()
    except (TypeError,ValueError):return 0
