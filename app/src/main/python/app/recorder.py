"""Real Windows capture-device recorder for call media.

Both capture endpoints must be exposed by Windows as real recording inputs.
One call creates one archive folder containing a complete encrypted stereo
recording (left=downlink, right=uplink), both encrypted source tracks, metadata,
and an event log. A COM AT port is never treated as a PCM stream.
"""
from __future__ import annotations
import queue, threading, wave, re, os, secrets, struct, io, json, time, array, hashlib, hmac
from datetime import datetime
from pathlib import Path
from .archive_metadata import write_info, write as write_metadata, append_log
from cryptography.hazmat.primitives.ciphers.aead import AESGCM


def supports_loopback(backend):
    """Stock python-sounddevice WasapiSettings does not expose loopback."""
    try:
        backend.WasapiSettings(loopback=True)
        return True
    except (TypeError, AttributeError, RuntimeError):
        return False


def list_input_devices(backend=None):
    """Return actual capture endpoints reported by PortAudio/sounddevice.

    WASAPI loopback capture endpoints are included when PortAudio exposes them;
    callers must not assume a SIM7600 COM Audio port is a PCM device.
    """
    if backend is None:
        import sounddevice as backend
    result=[]
    devices=backend.query_devices()
    hostapis=backend.query_hostapis() if hasattr(backend,'query_hostapis') else []
    for index, dev in enumerate(devices):
        if int(dev.get('max_input_channels', 0)) > 0:
            result.append({'index':index,'name':str(dev.get('name','')), 'channels':int(dev['max_input_channels']), 'default_samplerate':int(dev.get('default_samplerate',48000)), 'loopback':False})
        # WASAPI loopback is a capture stream opened against an output endpoint.
        # Keep the endpoint index explicit so the UI can persist it without guessing.
        api_name=''
        try: api_name=str(hostapis[int(dev.get('hostapi',-1))].get('name',''))
        except Exception: pass
        if 'WASAPI' in api_name.upper() and int(dev.get('max_output_channels',0))>0 and supports_loopback(backend):
            result.append({'index':f'loopback:{index}','name':str(dev.get('name',''))+' · WASAPI Loopback', 'channels':int(dev['max_output_channels']), 'default_samplerate':int(dev.get('default_samplerate',48000)), 'loopback':True, 'source_index':index})
    return result


def list_output_devices(backend=None):
    """Return actual Windows/PortAudio playback endpoints."""
    if backend is None:
        import sounddevice as backend
    result=[]
    for index, dev in enumerate(backend.query_devices()):
        if int(dev.get('max_output_channels', 0)) > 0:
            result.append({'index':index,'name':str(dev.get('name','')), 'channels':int(dev['max_output_channels']), 'default_samplerate':int(dev.get('default_samplerate',48000))})
    return result


# V3 authenticates audio parameters and an explicit end-of-stream record.
# V4 also authenticates the per-call, per-track context.
# Reserve the last nonce for the footer, and keep V2 read compatibility.
MAX_PCM = 64 * 1024 * 1024 - 16

def track_binding(call_id, token, name):
    """Derive a distinct authenticated context for each call session and track."""
    if not isinstance(token,str) or len(token)!=64 or any(c not in "0123456789abcdef" for c in token):
        raise ValueError("Invalid recording binding token")
    return hashlib.sha256(b"NexusLink-recording-v4\x00"+bytes.fromhex(token)+str(call_id).encode("utf-8")+b"\x00"+name.encode("utf-8")).digest()

def _record_header(prefix, rate, channels, binding=b''):
    if not 1 <= rate <= 384000 or not 1 <= channels <= 32:
        raise ValueError('录音参数无效')
    if binding and len(binding)!=32:raise ValueError('Invalid recording binding')
    return (b'NLREC4' if binding else b'NLREC3')+prefix+struct.pack('>IHH',rate,channels,2)+binding

def _record_aad(header,name,counter,footer=False):
    return header+name.encode('utf-8')+b'\x00'+counter.to_bytes(4,'big')+(b'F' if footer else b'D')

def _record_chunk(out,key,header,name,counter,pcm):
    if counter >= 0xffffffff or not pcm or len(pcm)>MAX_PCM:
        raise ValueError('录音分块大小或数量超限')
    nonce=header[6:14]+counter.to_bytes(4,'big')
    data=AESGCM(key).encrypt(nonce,pcm,_record_aad(header,name,counter))
    out.write(struct.pack('>I',len(data)));out.write(data)

def _record_end(out,key,header,name,counter):
    nonce=header[6:14]+counter.to_bytes(4,'big')
    tag=AESGCM(key).encrypt(nonce,b'',_record_aad(header,name,counter,True))
    out.write(struct.pack('>I',0));out.write(tag)


class _Track:
    """Capture PCM and persist authenticated encrypted chunks directly to disk."""
    def __init__(self, backend, device, path, key, samplerate=48000, channels=1, on_pcm=None, external_pcm=False, binding=b''):
        self.backend=backend; self.loopback=isinstance(device,str) and device.startswith('loopback:')
        self.device=None if external_pcm else (int(device.split(':',1)[1]) if self.loopback else int(device)); self.source_name=Path(path).name
        self.final_path=Path(path).with_suffix(Path(path).suffix+".nlrec")
        self.path=self.final_path.with_name(self.final_path.name+'.part'); self.key=bytes(key)
        if len(self.key) != 32: raise ValueError("录音加密密钥必须为 32 字节")
        self.samplerate=int(samplerate); self.channels=int(channels); self.on_pcm=on_pcm
        self.q=queue.Queue(maxsize=256); self.stop=threading.Event(); self.dropped=0; self.counter=0; self.write_error=None; self.closed=False
        self.path.parent.mkdir(parents=True,exist_ok=True)
        self.out=self.path.open('xb'); self.prefix=secrets.token_bytes(8)
        self.header=_record_header(self.prefix,self.samplerate,self.channels,binding); self.out.write(self.header)
        self.writer=threading.Thread(target=self._write,daemon=True); self.writer.start()
        self.stream=None
        if external_pcm:return
        def callback(indata, frames, timing, status):
            self.push(indata)
        try:
            kwargs={'device':self.device,'samplerate':self.samplerate,'channels':self.channels,
                'dtype':'int16','blocksize':960,'callback':callback}
            if self.loopback:
                if not supports_loopback(backend): raise RuntimeError('当前 PortAudio 后端不支持 WASAPI Loopback，请选择真实录制端点')
                kwargs['extra_settings']=backend.WasapiSettings(loopback=True)
            self.stream=backend.RawInputStream(**kwargs)
            self.stream.start()
        except Exception:
            if self.stream:
                try:self.stream.close()
                except Exception:pass
            self.stop.set(); self.writer.join(timeout=2); self.out.close()
            try:self.path.unlink()
            except OSError:pass
            raise
    def push(self, pcm):
        if self.stop.is_set():return
        raw=bytes(pcm)
        if not raw or len(raw)%(self.channels*2):
            self.dropped+=1;return
        try:self.q.put_nowait(raw)
        except queue.Full:self.dropped+=1
        if self.on_pcm:
            try:self.on_pcm(raw)
            except Exception:self.dropped+=1
    def _write(self):
        try:
            while not self.stop.is_set() or not self.q.empty():
                try:data=self.q.get(timeout=.1)
                except queue.Empty:continue
                _record_chunk(self.out,self.key,self.header,self.source_name,self.counter,data); self.counter+=1
        except Exception as exc:
            self.write_error=exc; self.stop.set()
    def close(self):
        if self.closed:
            return {'dropped_blocks': self.dropped, 'encrypted_blocks': self.counter}
        self.closed=True
        stream_error=None
        try:
            if self.stream:self.stream.stop()
        except Exception as exc:
            stream_error=exc
        try:
            if self.stream:self.stream.close()
        except Exception as exc:
            stream_error=stream_error or exc
        self.stop.set(); self.writer.join(timeout=30)
        if self.writer.is_alive():
            self.out.close()
            raise RuntimeError("录音加密写入线程未能正常结束")
        if self.write_error or stream_error:
            self.out.close()
            try:self.path.unlink()
            except OSError:pass
            raise RuntimeError('录音采集/加密写入失败：'+str(self.write_error or stream_error))
        try:
            _record_end(self.out,self.key,self.header,self.source_name,self.counter)
            self.out.flush(); os.fsync(self.out.fileno())
        finally: self.out.close()
        os.replace(self.path, self.final_path)
        return {'dropped_blocks': self.dropped, 'encrypted_blocks': self.counter}


class _EncryptedPcmWriter:
    """Write a single encrypted PCM stream; no plaintext audio file is created."""
    def __init__(self, path, key, samplerate, channels, name, binding=b''):
        self.final_path=Path(path); self.part_path=self.final_path.with_name(self.final_path.name+'.part')
        self.key=bytes(key); self.samplerate=int(samplerate); self.channels=int(channels); self.name=name
        if len(self.key)!=32: raise ValueError('录音加密密钥必须为 32 字节')
        self.part_path.parent.mkdir(parents=True,exist_ok=True)
        self.out=self.part_path.open('xb'); self.prefix=secrets.token_bytes(8); self.counter=0
        self.header=_record_header(self.prefix,self.samplerate,self.channels,binding); self.out.write(self.header)
        self.error=None; self.closed=False
    def write(self, pcm):
        if self.closed: raise RuntimeError('录音写入器已关闭')
        pcm=bytes(pcm)
        if len(pcm)%(self.channels*2): raise ValueError('PCM 音频帧不完整')
        _record_chunk(self.out,self.key,self.header,self.name,self.counter,pcm); self.counter+=1
    def close(self):
        if self.closed:return
        try:
            _record_end(self.out,self.key,self.header,self.name,self.counter)
            self.out.flush(); os.fsync(self.out.fileno())
        finally: self.out.close()
        os.replace(self.part_path,self.final_path); self.closed=True


class _StereoCallMixer:
    """Pair mono uplink/downlink capture blocks into one stereo call recording.

    Left channel is downlink (remote party); right channel is uplink (local mic).
    Individual source tracks remain available as separate encrypted archives.
    """
    def __init__(self, path, key, samplerate, block_frames=960, binding=b''):
        self.writer=_EncryptedPcmWriter(path,key,samplerate,2,Path(path).name[:-6],binding=binding)
        self.queues={'downlink':queue.Queue(256),'uplink':queue.Queue(256)}
        self.stop_event=threading.Event(); self.errors=[]; self.dropped={'downlink':0,'uplink':0}
        self.block_frames=block_frames
        self.thread=threading.Thread(target=self._run,name='NexusLinkCallMixer',daemon=True); self.thread.start()
    def push(self, track, pcm):
        try:self.queues[track].put_nowait(bytes(pcm))
        except queue.Full:self.dropped[track]+=1
    @staticmethod
    def _interleave(left, right):
        la=array.array('h'); ra=array.array('h')
        la.frombytes(left); ra.frombytes(right)
        count=max(len(la),len(ra))
        if len(la)<count:la.extend([0]*(count-len(la)))
        if len(ra)<count:ra.extend([0]*(count-len(ra)))
        out=array.array('h')
        for a,b in zip(la,ra):out.append(a);out.append(b)
        return out.tobytes()
    def _run(self):
        pending={'downlink':None,'uplink':None}
        try:
            while not self.stop_event.is_set() or any(not q.empty() for q in self.queues.values()) or any(v is not None for v in pending.values()):
                for name,q in self.queues.items():
                    if pending[name] is None:
                        try:pending[name]=q.get(timeout=.02)
                        except queue.Empty:pass
                if pending['downlink'] is None and pending['uplink'] is None:continue
                # If one endpoint is temporarily late, wait briefly before inserting silence.
                if (pending['downlink'] is None or pending['uplink'] is None) and not self.stop_event.is_set():
                    time.sleep(.005)
                    for name,q in self.queues.items():
                        if pending[name] is None:
                            try:pending[name]=q.get_nowait()
                            except queue.Empty:pass
                    if pending['downlink'] is None or pending['uplink'] is None:
                        if not self.stop_event.is_set():continue
                left=pending['downlink'] or b''; right=pending['uplink'] or b''
                self.writer.write(self._interleave(left,right))
                pending={'downlink':None,'uplink':None}
        except Exception as exc:self.errors.append(str(exc))
    def close(self):
        self.stop_event.set(); self.thread.join(timeout=30)
        if self.thread.is_alive():raise RuntimeError('完整通话录音合成线程未能结束')
        if self.errors:
            # Close the failed encrypted partial file without publishing it.
            self.writer.out.close();self.writer.closed=True
            raise RuntimeError('完整通话录音合成失败：'+'; '.join(self.errors))
        self.writer.close()
        return {'encrypted_blocks':self.writer.counter,'dropped_blocks':dict(self.dropped),'channels':2}


class CallRecorder:
    """One call -> one archive folder, with a complete mixed recording and two source tracks."""
    def __init__(self, root, backend=None, key=None):
        self.root=Path(root); self.backend=backend; self.key=key; self.lock=threading.RLock(); self.active={}
    def _backend(self):
        if self.backend is None:
            import sounddevice
            self.backend=sounddevice
        return self.backend
    @staticmethod
    def _safe(value, fallback='unknown'):
        value=re.sub(r'[^A-Za-z0-9_.-]','_',str(value or ''))
        return value[:48] or fallback
    def start(self, line, call, downlink_device, uplink_device, samplerate=48000, external_pcm=False):
        with self.lock:
            if self.key is None: raise RuntimeError('未配置录音加密密钥，拒绝保存明文录音')
            call_id=str(call.get('id') or secrets.token_hex(8))
            if line in self.active and self.active[line]['id']==call_id:return self.active[line]['directory']
            if line in self.active:self.stop(line)
            started=datetime.now().astimezone(); stamp=started.strftime('%Y%m%d-%H%M%S')
            day=started.strftime('%Y-%m-%d')
            folder=self.root/day/f'{stamp}_{secrets.token_hex(12)}'
            folder.mkdir(parents=True,exist_ok=False)
            backend=None if external_pcm else self._backend(); tracks={}; mixer=None
            metadata={
                'call_id':call_id,'line':str(line),'number':str(call.get('number') or call.get('remote_number') or call.get('to') or ''),
                'direction':str(call.get('direction') or 'outgoing'),**({k:call.get(k) for k in ('quota_query','quota_task_id','sim','quota_manual','quota_uplink_mode')} if call.get('quota_query') else {}),'started_at':started.isoformat(),
                'ended_at':None,'duration_seconds':None,'samplerate':int(samplerate),'sample_width_bits':16,
                'recordings':{'complete':'recording.nlrec','downlink':'downlink.wav.nlrec','uplink':'uplink.wav.nlrec'},
                'complete_recording_channels':{'left':'downlink_remote_party','right':'uplink_transmitted_pcm' if external_pcm else 'uplink_local_microphone'},
                'encryption':'AES-256-GCM','track_binding':secrets.token_hex(32),'status':'recording','source':str(call.get('media_source') or ('RTP PCM' if line=='SIP' else 'USB Audio PCM')) if external_pcm else 'capture endpoints'
            }
            try:
                write_info(folder,metadata,self.key)
                write_metadata(folder,'call.log',f"{started.isoformat()} RECORDING_STARTED call_id={call_id} line={line}\n".encode(),self.key)
                bind=lambda name:track_binding(call_id,metadata['track_binding'],name)
                mixer=_StereoCallMixer(folder/'recording.nlrec',self.key,samplerate,binding=bind('recording'))
                tracks['downlink']=_Track(backend,downlink_device,folder/'downlink.wav',self.key,samplerate,on_pcm=lambda b:mixer.push('downlink',b),external_pcm=external_pcm,binding=bind('downlink.wav'))
                tracks['uplink']=_Track(backend,uplink_device,folder/'uplink.wav',self.key,samplerate,on_pcm=lambda b:mixer.push('uplink',b),external_pcm=external_pcm,binding=bind('uplink.wav'))
            except Exception:
                for track in tracks.values():
                    try:track.close()
                    except Exception:pass
                if mixer:
                    try:mixer.close()
                    except Exception:pass
                import shutil;shutil.rmtree(folder,ignore_errors=True);raise
            self.active[line]={'id':call_id,'directory':folder,'tracks':tracks,'mixer':mixer,'metadata':metadata,'started':started}
            return folder
    def start_pcm(self,line,call,samplerate=8000):
        return self.start(line,call,None,None,samplerate,external_pcm=True)

    def healthy(self,line,call_id):
        """Check the exact recording session and all three live writers."""
        with self.lock:
            session=self.active.get(line)
            if not session or session['id']!=call_id:return False
            tracks=session['tracks'];mixer=session['mixer']
            return (set(tracks)=={'uplink','downlink'} and
                    all(not t.write_error and not t.stop.is_set() and t.writer.is_alive() for t in tracks.values()) and
                    not mixer.errors and not mixer.stop_event.is_set() and mixer.thread.is_alive())

    def push_pcm(self,line,call_id,track,pcm,*,pad_other=False):
        with self.lock:
            session=self.active.get(line)
            if session and session['id']==call_id:
                # Early media: silence belongs only to the stereo timeline, not the source track.
                if pad_other and track=='downlink' and pcm and len(pcm)%2==0:
                    session['mixer'].push('uplink',bytes(len(pcm)))
                session['tracks'][track].push(pcm)

    def log_audio_event(self,line,event):
        with self.lock:
            session=self.active.get(line)
            if session:
                append_log(session['directory'],datetime.now().astimezone().isoformat()+' AUDIO '+json.dumps(event,ensure_ascii=False)+'\n',self.key)

    def detach(self,line,call_id=None):
        with self.lock:
            session=self.active.get(line)
            if not session or (call_id is not None and session['id']!=call_id):return None
            return self.active.pop(line)

    def finalize(self,session):
        errors=[]; stats={}
        for name,track in session['tracks'].items():
            try:stats[name]=track.close()
            except Exception as exc:errors.append(str(exc))
        try:stats['complete']=session['mixer'].close()
        except Exception as exc:errors.append(str(exc))
        ended=datetime.now().astimezone(); duration=max(0.0,(ended-session['started']).total_seconds())
        meta=session['metadata'];meta.update({'ended_at':ended.isoformat(),'duration_seconds':round(duration,3),'status':'complete' if not errors else 'incomplete','stats':stats,'errors':errors})
        folder=session['directory']
        write_info(folder,meta,self.key)
        append_log(folder,f"{ended.isoformat()} RECORDING_STOPPED duration_seconds={duration:.3f} status={meta['status']}\n"+''.join(f"{ended.isoformat()} ERROR {error}\n" for error in errors),self.key)
        if errors:raise RuntimeError('; '.join(errors))
        session['stats']=stats
        return folder,stats
    def stop(self,line):
        session=self.detach(line)
        if not session:return None
        folder,stats=self.finalize(session);self.last_stats=stats
        return folder
    def stop_all(self):
        for line in list(self.active):
            try:self.stop(line)
            except Exception:pass


def decrypt_recording(path, key):
    """Authenticate/decrypt a V2/V3/V4 chunk stream into an in-memory WAV."""
    reader=EncryptedRecordingReader(path,key)
    out=io.BytesIO()
    try:
        with wave.open(out,'wb') as wav:
            wav.setnchannels(reader.channels); wav.setsampwidth(reader.width); wav.setframerate(reader.samplerate)
            for chunk in reader.chunks(): wav.writeframesraw(chunk)
    finally: reader.close()
    return out.getvalue()



def probe_input_device(index, samplerate=48000, channels=1, backend=None):
    """Ask PortAudio/Windows whether a concrete capture endpoint can open at this format."""
    if backend is None:
        import sounddevice as backend
    loopback=isinstance(index,str) and index.startswith('loopback:')
    device_index=int(index.split(':',1)[1]) if loopback else int(index)
    kwargs={'device':device_index,'channels':int(channels),'dtype':'int16','samplerate':int(samplerate)}
    if loopback:
        if not supports_loopback(backend): raise RuntimeError('当前 PortAudio 后端不支持 WASAPI Loopback，请选择真实录制端点')
        kwargs['extra_settings']=backend.WasapiSettings(loopback=True)
    backend.check_input_settings(**kwargs)
    devices=backend.query_devices()
    dev=devices[device_index]
    available=int(dev.get('max_output_channels' if loopback else 'max_input_channels',0))
    if available < int(channels): raise RuntimeError('Loopback/输入端点通道数不足')
    opened=False; frames_seen=0
    if hasattr(backend,'RawInputStream'):
        import threading
        ready=threading.Event()
        def cb(indata,frames,timing,status):
            nonlocal frames_seen
            frames_seen += int(frames); ready.set()
        kwargs={'device':device_index,'samplerate':int(samplerate),'channels':int(channels),'dtype':'int16','blocksize':256,'callback':cb}
        if loopback: kwargs['extra_settings']=backend.WasapiSettings(loopback=True)
        stream=backend.RawInputStream(**kwargs)
        try:
            stream.start(); ready.wait(.8); opened=True
        finally:
            try: stream.stop()
            finally: stream.close()
        if not opened or frames_seen<=0: raise RuntimeError('输入端点未能提供音频帧；请检查设备占用、权限和驱动')
    return {'index':index,'name':str(dev.get('name',''))+(' · WASAPI Loopback' if loopback else ''),'samplerate':int(samplerate),'channels':int(channels),'supported':True,'loopback':loopback,'stream_opened':opened,'frames_seen':frames_seen}


def probe_output_device(index, samplerate=48000, channels=1, backend=None):
    """Verify that a concrete playback endpoint opens at the requested format."""
    if backend is None:
        import sounddevice as backend
    backend.check_output_settings(device=int(index), channels=int(channels), dtype='int16', samplerate=int(samplerate))
    devices=backend.query_devices(); dev=devices[int(index)]
    if int(dev.get('max_output_channels',0)) < int(channels): raise RuntimeError('输出端点通道数不足')
    opened=False
    if hasattr(backend,'RawOutputStream'):
        import threading
        ready=threading.Event()
        def cb(outdata,frames,timing,status): outdata[:]=b'\x00'*len(outdata); ready.set()
        stream=backend.RawOutputStream(device=int(index),samplerate=int(samplerate),channels=int(channels),dtype='int16',blocksize=256,callback=cb)
        try: stream.start(); ready.wait(.8); opened=True
        finally:
            try: stream.stop()
            finally: stream.close()
        if not opened: raise RuntimeError('输出端点无法启动；请检查设备占用、权限和驱动')
    return {'index':int(index),'name':str(dev.get('name','')),'samplerate':int(samplerate),'channels':int(channels),'supported':True,'stream_opened':opened}


class EncryptedRecordingReader:
    """Incremental V2/V3/V4 reader; V3/V4 require an authenticated footer."""
    def __init__(self, path, key, *, expected_binding=None):
        self.path=Path(path); self.key=bytes(key)
        if len(self.key)!=32: raise ValueError('录音密钥必须为 32 字节')
        self.file=self.path.open('rb')
        header=self.file.read(22)
        if len(header)!=22 or header[:6] not in (b'NLREC2',b'NLREC3',b'NLREC4'):
            self.file.close(); raise ValueError('录音文件格式无效或版本不受支持')
        self.version=header[:6]; self.binding=self.file.read(32) if self.version==b'NLREC4' else b''
        if (self.version==b'NLREC4' and len(self.binding)!=32) or (expected_binding is not None and not hmac.compare_digest(self.binding,expected_binding)):
            self.file.close();raise ValueError('Recording track identity mismatch')
        self.header=header+self.binding; self.prefix=header[6:14]; self.samplerate,self.channels,self.width=struct.unpack('>IHH',header[14:22])
        if not 1<=self.samplerate<=384000 or not 1<=self.channels<=32 or self.width!=2:
            self.file.close(); raise ValueError('录音参数无效')
        self.name=self.path.name[:-6] if self.path.name.endswith('.nlrec') else self.path.name
        self.counter=0; self.closed=False
    def chunks(self):
        if self.closed: raise RuntimeError('录音读取器已关闭')
        try:
            while True:
                raw=self.file.read(4)
                if not raw:
                    if self.version in (b'NLREC3',b'NLREC4'): raise ValueError('录音缺少完整性结束标记')
                    break
                if len(raw)!=4: raise ValueError('录音分块头损坏')
                size=struct.unpack('>I',raw)[0]
                if self.version in (b'NLREC3',b'NLREC4') and size==0:
                    tag=self.file.read(16)
                    try:
                        AESGCM(self.key).decrypt(self.prefix+self.counter.to_bytes(4,'big'),tag,_record_aad(self.header,self.name,self.counter,True))
                    except Exception as exc: raise ValueError('录音结束标记校验失败') from exc
                    if self.file.read(1): raise ValueError('录音结束标记后存在多余数据')
                    break
                if size<16 or size>64*1024*1024 or self.counter>=0xffffffff: raise ValueError('录音分块长度无效')
                encrypted=self.file.read(size)
                if len(encrypted)!=size: raise ValueError('录音分块内容不完整')
                nonce=self.prefix+self.counter.to_bytes(4,'big')
                aad=_record_aad(self.header,self.name,self.counter) if self.version in (b'NLREC3',b'NLREC4') else (self.name+'|NexusLink-recording-v2|'+str(self.counter)).encode('utf-8')
                try: pcm=AESGCM(self.key).decrypt(nonce,encrypted,aad)
                except Exception as exc: raise ValueError(f'录音分块 {self.counter} 完整性验证失败：密钥错误或文件损坏') from exc
                if len(pcm)%(self.channels*2): raise ValueError('录音 PCM 帧损坏')
                self.counter+=1
                yield pcm
        finally: self.close()
    def close(self):
        if not self.closed: self.closed=True; self.file.close()


class EncryptedPlayback:
    """Stream authenticated encrypted PCM chunks to a real sounddevice output endpoint."""
    def __init__(self, path, key, device=None, backend=None, *, expected_binding=None):
        self.path=Path(path); self.key=bytes(key); self.device=device; self.backend=backend; self.expected_binding=expected_binding
        self.stop_event=threading.Event(); self.pause_event=threading.Event(); self.pause_event.set(); self.finished=threading.Event()
        self.queue=queue.Queue(maxsize=64); self.error=None; self.done=False; self.stream=None; self.thread=None; self.reader=None; self.pending=b''
    def start(self):
        if self.backend is None:
            import sounddevice
            self.backend=sounddevice
        self.reader=EncryptedRecordingReader(self.path,self.key,expected_binding=self.expected_binding)
        def callback(outdata,frames,timing,status):
            if self.stop_event.is_set():
                outdata[:]=b'\x00'*len(outdata); raise self.backend.CallbackStop
            if not self.pause_event.is_set():
                outdata[:]=b'\x00'*len(outdata); return
            need=frames*self.reader.channels*2; chunks=[]
            while len(self.pending)<need:
                try: self.pending+=self.queue.get_nowait()
                except queue.Empty: break
            data=self.pending[:need]; self.pending=self.pending[need:]
            outdata[:]=data.ljust(need,b'\x00')
            if self.done and not data:
                self.finished.set(); raise self.backend.CallbackStop
        try:
            self.stream=self.backend.RawOutputStream(device=self.device,samplerate=self.reader.samplerate,
                channels=self.reader.channels,dtype='int16',blocksize=0,callback=callback)
            self.stream.start()
        except BaseException:
            if self.stream:
                try:self.stream.close()
                except Exception:pass
            self.reader.close()
            raise
        def producer():
            try:
                for block in self.reader.chunks():
                    if self.stop_event.is_set(): break
                    while not self.stop_event.is_set():
                        try:self.queue.put(block,timeout=.1);break
                        except queue.Full:continue
            except Exception as exc:self.error=exc
            finally:self.done=True
        self.thread=threading.Thread(target=producer,name='NexusLinkEncryptedPlayback',daemon=True);self.thread.start()
        return self
    def pause(self): self.pause_event.clear()
    def resume(self): self.pause_event.set()
    def stop(self):
        self.stop_event.set(); self.pause_event.set()
        if self.thread:self.thread.join(timeout=5)
        if self.stream:
            try:self.stream.stop()
            except Exception:pass
            try:self.stream.close()
            except Exception:pass
        if self.reader:self.reader.close()
        if self.thread and self.thread.is_alive():raise RuntimeError('录音回放线程未能退出')
        if self.error:raise RuntimeError('录音回放失败：'+str(self.error))
